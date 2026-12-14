# Payment gateway design (like Razorpay or Stripe)

A complete worked design, to use as your base for other designs. It expands Design 1 in `SYSTEM_DESIGN_PRINCIPAL_PREP.md`.

It is a teaching design, **not** how Razorpay or Stripe are actually built. Numbers are assumptions you state aloud in an interview.

**Contents:** 1 Clarify · 2 Requirements · 3 Numbers · 4 API · 5 Architecture · 6 Payment flow · 7 States · 8 Data model · 9 Deep dives · 10 Scale and availability · 11 Security · 12 Operations · 13 Failures · 14 Trade-offs · 15 Refunds and disputes · 16 Merchant onboarding · 17 Recurring payments · 18 Technology and deployment · 19 Testing and release · 20 Build order · 21 AI in the system · 22 Follow-ups · 23 Two-minute summary · 24 Reuse · 25 Words A to Z

---

## 1. Clarify first

**The words**

| Word | Meaning |
|---|---|
| Customer | The person paying |
| Merchant | The shop that uses our gateway |
| Gateway (us) | Takes the payment for the merchant and later pays the merchant |
| Provider | Bank, card network, or UPI rail that actually moves money |
| Authorise / capture | Block the amount / actually take it |
| Settlement | We pay the merchant, minus our fee |

**Questions to ask**
- Which methods: cards, UPI, netbanking, wallets?
- Do we only collect money, or also settle to merchants?
- Daily volume and peak?
- India only? Where must data live?
- What must never happen? (Here: charging twice, losing money records, leaking card data.)

**Scope we choose**
- **In:** orders, payments (card, UPI, netbanking), refunds, webhooks, ledger, settlement, reconciliation.
- **Out of the first design:** international currency conversion and a full fraud engine. Onboarding, subscriptions and disputes are covered briefly in sections 15 to 17.

---

## 2. Requirements

**Functional**
1. A merchant creates an order and the customer pays it.
2. Anyone allowed can check payment status.
3. The merchant can refund fully or partly.
4. The merchant is told the result through webhooks.
5. The merchant is paid on a schedule, with a report.

**Non-functional**

| Need | Target |
|---|---|
| Correctness | Never charge twice. Never lose a money record. |
| Availability | 99.95% (about 22 minutes down in 30 days) |
| Latency | p99 under 500 ms, not counting the provider |
| Durability | No committed payment lost if a server or zone fails |
| Audit | Every state change is traceable |
| Compliance | PCI DSS, RBI rules, payment data stored in India |

**The key sentence:** "Correctness comes before availability for money, and availability comes before freshness for dashboards."

---

## 3. Numbers

Assume 10 million payments a day.

| What | Working | Result |
|---|---|---|
| Average rate | 10M / 86,400 | about 116 per second |
| Peak (10x, sale days) | | about 1,200 per second |
| Database writes at peak | 10 to 15 rows per payment | 12k to 18k rows per second |
| Storage | about 5 KB per payment | 50 GB a day, about 18 TB a year before copies |
| Events at peak | about 6 per payment | about 7,000 per second |
| Calls waiting on providers | 1,200 per second x 2 seconds | about 2,400 in flight |

**What the numbers tell you**
- 2,400 calls in flight: **never hold a database transaction open while calling a provider.** Use virtual threads or async calls, with strict timeouts.
- 12k to 18k writes a second is heavy for one database. Plan the split early (section 10).
- 7,000 small events a second is easy for Kafka. The database is the hard part.

---

## 4. API

```
POST /v1/orders                      server to server, secret key
  { "amount": 100000, "currency": "INR", "receipt": "cart-981" }
  -> 201 { "orderId": "ord_1", "status": "CREATED" }

POST /v1/payments                    header: Idempotency-Key
  { "orderId": "ord_1", "method": { "type": "card", "token": "tok_9" } }
  -> 201 { "paymentId": "pay_1", "status": "REQUIRES_ACTION",
           "nextAction": { "type": "redirect", "url": "..." } }

GET  /v1/payments/{paymentId}
POST /v1/payments/{paymentId}/capture
POST /v1/payments/{paymentId}/refunds    header: Idempotency-Key
  { "amount": 25000 }
GET  /v1/settlements?date=2027-01-05
```

Rules worth saying aloud:
- **Money is an integer in the smallest unit** (100000 paise = ₹1,000). Never `double`.
- **The amount comes from the order**, created by the merchant's server. Never trust an amount sent by a browser.
- **Creating an order is safe to retry:** `merchant_id` plus `receipt` is unique. The same receipt with the same amount and currency returns the existing order. With a different amount or currency, reject it (`422`). A new order needs a new receipt.
- The browser or app uses a public key that can only pay an existing order. The secret key stays on the merchant's server.
- `409` = same key still in progress. `422` = same key, different body. `429` = rate limit.

---

## 5. Architecture

```
 Customer (checkout page / SDK)              Merchant server
          |                                         |
          +--------------------+--------------------+
                               v
               API gateway (TLS, auth, rate limits)
                               |
                               v
                        Payment service ----> Risk rules (short time limit)
                         |            |
          one DB commit  |            |  called with NO transaction open
                         v            v
                 Payment DB        Router ---> UPI connector ---> sponsor bank / NPCI
                 + idempotency        |------> Netbanking connector ---> banks
                 + outbox             +------> [ PCI zone: card vault +
                         |                       card connector ] ---> card networks
                    outbox relay
                         v
                       Kafka
          +--------------+--------------+---------------+
          v              v              v               v
       Ledger        Webhooks     Notifications     Analytics
          |
          v
   Settlement + Reconciliation <---- bank and network files
```

Card numbers go from the checkout page **straight into the PCI zone**. The merchant and the payment service only ever see a token.

| Part | Job | Its store |
|---|---|---|
| Payment service | Orders, payments, refunds, state changes | PostgreSQL |
| Router and connectors | Pick a provider, translate its protocol | Config, health counters |
| Card vault | Store or fetch tokens | Separate, locked-down database |
| Ledger | Double-entry record of all money | Its own PostgreSQL |
| Webhook sender | Tell merchants, with retries | Delivery table |
| Settlement and reconciliation | Pay merchants, match records | Its own tables, object storage for files |

**Say this:** "I would start with payment and order logic in one well-structured service, and keep only the vault and ledger separate. I'd split further when teams or load require it."

---

## 6. Payment flow

**Card**
1. Merchant server creates the order.
2. Checkout collects the card inside the PCI zone and gets a token.
3. `POST /payments` with an idempotency key.
4. In one transaction: claim the key, insert the payment as `CREATED`.
5. Run risk rules (limits, too many attempts, blocked lists).
6. Router picks a provider. Save the attempt with our reference and **commit before calling**.
7. Call the provider, with no transaction open.
8. The bank asks for an OTP (3-D Secure): state `REQUIRES_ACTION`, return the redirect.
9. Customer completes it. The result comes back: `AUTHORIZED`.
10. Capture (automatic or by the merchant): `CAPTURED`. Write an outbox event in the same commit.
11. Ledger posts the entries. A webhook goes to the merchant.
12. Later, settlement pays the merchant.

**UPI differs in step 7 onward:** the customer approves in their UPI app (intent or QR). The result arrives **later, by callback**. If it does not arrive, we ask the status API, and the request expires after a set time. Waiting is normal, not an error.

---

## 7. States

```
CREATED -> PROCESSING -> REQUIRES_ACTION -> AUTHORIZED -> CAPTURED
              |                |                |
              v                v                v
           UNKNOWN      FAILED / EXPIRED      VOIDED

UNKNOWN -> AUTHORIZED, CAPTURED or FAILED   (status check or reconciliation)
```

- A **refund is its own object** (`CREATED -> PROCESSING -> PROCESSED / FAILED`). This allows several partial refunds.
- Change state only from the expected state:

```sql
UPDATE payment
   SET state = 'CAPTURED', version = version + 1
 WHERE id = :id AND state = 'AUTHORIZED';   -- 0 rows: someone else moved it
```

- **Late success** happens: we showed `EXPIRED`, then the bank says the money was taken. Do not ignore it. Record it and refund automatically (or follow the agreed policy).

---

## 8. Data model

```sql
CREATE TABLE idempotency_key (
  merchant_id   bigint      NOT NULL,
  idem_key      text        NOT NULL,
  request_hash  text        NOT NULL,
  status        text        NOT NULL,          -- IN_PROGRESS, DONE
  payment_id    uuid,
  response      jsonb,
  created_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (merchant_id, idem_key)
);

CREATE TABLE payment_order (
  id              uuid   PRIMARY KEY,
  merchant_id     bigint NOT NULL,              -- from the API key, never the request body
  receipt         text   NOT NULL,              -- the merchant's own reference, e.g. cart number
  amount_minor    bigint NOT NULL CHECK (amount_minor > 0),
  currency        char(3) NOT NULL,
  paid_payment_id uuid,                         -- set once
  UNIQUE (merchant_id, receipt)                 -- a retried create cannot make a second order
);

CREATE TABLE payment (
  id             uuid   PRIMARY KEY,
  order_id       uuid   NOT NULL REFERENCES payment_order(id),
  merchant_id    bigint NOT NULL,
  amount_minor   bigint NOT NULL,
  currency       char(3) NOT NULL,
  method         text   NOT NULL,
  state          text   NOT NULL,
  refunded_minor bigint NOT NULL DEFAULT 0,
  version        int    NOT NULL DEFAULT 0,
  created_at     timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE payment_attempt (
  id           uuid PRIMARY KEY,                -- our reference sent to the provider
  payment_id   uuid NOT NULL REFERENCES payment(id),
  provider     text NOT NULL,
  provider_ref text,
  state        text NOT NULL,
  UNIQUE (provider, provider_ref)
);

CREATE TABLE ledger_txn (
  id         uuid PRIMARY KEY,
  event_ref  text NOT NULL UNIQUE,              -- stops double posting
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ledger_entry (                     -- insert only
  id           bigserial PRIMARY KEY,
  txn_id       uuid   NOT NULL REFERENCES ledger_txn(id),
  account_id   bigint NOT NULL,
  amount_minor bigint NOT NULL,                 -- debit +, credit -
  currency     char(3) NOT NULL
);

CREATE TABLE outbox (
  id           bigserial PRIMARY KEY,
  aggregate_id uuid  NOT NULL,
  type         text  NOT NULL,
  payload      jsonb NOT NULL,
  published_at timestamptz
);
```

The remaining tables:

```sql
CREATE TABLE merchant (
  id bigint PRIMARY KEY, name text NOT NULL, status text NOT NULL,
  risk_level text NOT NULL, api_key_hash text NOT NULL,
  webhook_url text, webhook_secret_ref text
);
CREATE TABLE refund (
  id uuid PRIMARY KEY, payment_id uuid NOT NULL REFERENCES payment(id),
  amount_minor bigint NOT NULL CHECK (amount_minor > 0),
  state text NOT NULL, provider_ref text
);
CREATE TABLE webhook_delivery (
  id bigserial PRIMARY KEY, merchant_id bigint NOT NULL, event_id uuid NOT NULL,
  attempts int NOT NULL DEFAULT 0, next_retry_at timestamptz, status text NOT NULL,
  UNIQUE (merchant_id, event_id)
);
CREATE TABLE settlement (
  id uuid PRIMARY KEY, merchant_id bigint NOT NULL, period_end date NOT NULL,
  amount_minor bigint NOT NULL, state text NOT NULL, bank_ref text,
  UNIQUE (merchant_id, period_end)
);
CREATE TABLE settlement_item (
  payment_id uuid PRIMARY KEY REFERENCES payment(id),  -- settled only once
  settlement_id uuid NOT NULL REFERENCES settlement(id)
);
CREATE TABLE recon_exception (
  id bigserial PRIMARY KEY, source text NOT NULL, reference text NOT NULL,
  reason text NOT NULL, status text NOT NULL
);
```

Indexes: `payment(merchant_id, created_at)`, `payment(order_id)`, unpublished rows of `outbox`, non-final payments by age.

---

## 9. Deep dives (where interviews are won)

### 9.1 No double charge

Protect every hop:

| Hop | Protection |
|---|---|
| Merchant to us | `Idempotency-Key` with a unique constraint |
| Us to provider | Our attempt id is their reference; the same attempt is never sent as new |
| Kafka to ledger | Unique `event_ref` |
| Two payments, one order | `paid_payment_id` is set only once |

Idempotency steps:
1. `INSERT ... ON CONFLICT DO NOTHING`.
2. Inserted: you own it. Process.
3. Not inserted, different request hash: reject (`422`).
4. Not inserted, `DONE`: return the saved response.
5. Not inserted, `IN_PROGRESS`: return `409`.
6. A recovery job finds keys stuck in progress (server crashed), checks the provider, and finishes them.

Second success on one order:

```sql
UPDATE payment_order SET paid_payment_id = :paymentId
 WHERE id = :orderId AND paid_payment_id IS NULL;
-- 0 rows and it holds another payment's id: refund this one
```

Refunds cannot exceed the payment, even with two requests at once:

```sql
UPDATE payment SET refunded_minor = refunded_minor + :amt
 WHERE id = :id AND state = 'CAPTURED'
   AND refunded_minor + :amt <= amount_minor;
-- if that refund later fails for certain, subtract the amount again, once
```

### 9.2 Timeout means unknown, not failed

The provider did not answer. The money may or may not have moved.
1. Mark `UNKNOWN`. Tell the merchant it is pending.
2. Ask the provider's status API with our reference, with growing gaps (5 s, 30 s, 2 min, 10 min).
3. Accept their callback if it comes first. The state rule stops double processing.
4. Still unknown: reconciliation settles it from the provider's file.
5. **Never send it to a second provider while unknown.** That is how double charges happen.

### 9.3 Ledger (double entry)

Every transaction has entries that add up to zero. Old rows are never edited; a mistake is fixed with a new reversing entry.

Example: ₹1,000 sale, 2% fee (₹20), 18% GST on the fee (₹3.60). Illustrative rates.

| Step | Account | Debit | Credit |
|---|---|---|---|
| Capture | Due from bank | 1,000.00 | |
| | Owed to merchant | | 976.40 |
| | Our fee income | | 20.00 |
| | GST payable | | 3.60 |
| Bank pays us | Escrow bank account | 1,000.00 | |
| | Due from bank | | 1,000.00 |
| Pay merchant | Owed to merchant | 976.40 | |
| | Escrow bank account | | 976.40 |

₹23.60 is left in escrow (our fee plus the GST) until we move it out. A refund is a new transaction, not a change to these rows.

**Hot merchant:** do not update one balance row on every payment, because all writes would queue on it. Add up entries, keep periodic balance snapshots, or split the balance into sub-rows.

### 9.4 Events: the outbox pattern

Problem: you cannot save to the database and publish to Kafka in one atomic step.
- Write the business row and an `outbox` row in **one transaction**.
- A relay publishes outbox rows (polling with `FOR UPDATE SKIP LOCKED`, or change data capture).
- Delivery is **at least once**, so every consumer must ignore repeats.
- Use `payment_id` as the Kafka key. All events of one payment then go to one partition, which keeps the order in which they were **sent**.

**Ordering with several relays:** `SKIP LOCKED` alone does not keep the order. One relay could send "refunded" while another is still sending "captured".
- Give each relay its own set of payments (by a hash of `payment_id`, one active relay per set), or use change data capture, which reads the database log in commit order.
- If a send fails, retry it before sending any later event of the same payment.
- Refund events carry the `payment_id` as their `aggregate_id`, so they stay in line with their payment.

### 9.5 Webhooks

- Sign each one: HMAC of timestamp plus body. The merchant verifies it, and rejects old timestamps.
- Retry with backoff and jitter for up to a day, then park it for manual replay.
- Each event has an id. Merchants must handle repeats and wrong order, and can call `GET` to confirm.
- Limit concurrency per merchant, so one slow merchant does not delay everyone.
- Check merchant URLs and block internal network addresses (SSRF).

### 9.6 Routing and resilience

- Keep success rate and latency per provider, method and bank. Route to the healthiest.
- **Circuit breaker** and separate thread or connection limits per provider.
- Fail over only if the request was **never sent** or was definitely rejected as not processed.
- Retry in **one layer only**, with backoff and jitter.
- **Queues** suit refunds, payouts, webhooks and reports. The pay call itself is live, because the customer is waiting.

### 9.7 Settlement and reconciliation

**Settlement** (daily batch): for each merchant, unsettled captures minus refunds, fees and any reserve. Each payout has its own id used as the bank reference, so a re-run cannot pay twice. Each payment is settled only once.

**Reconciliation** compares three things: our ledger, the provider's file, the bank statement.

| Mismatch | Action |
|---|---|
| Provider has it, we show failed or unknown | Late success: record it, then fulfil or refund |
| We show success, provider does not have it | Hold it from settlement, investigate |
| Amounts differ | Exception queue; a person decides |
| In provider file, not in bank statement | Money not received yet: follow up |

---

## 10. Scale and availability

**Database, in order**
1. One PostgreSQL primary, standby in another zone, read replicas for reports, a connection pooler.
2. Move the ledger to its own database.
3. Partition large history tables by month, archive old months to object storage. (In PostgreSQL, unique keys on a partitioned table must include the partition column. So leave the tables that rely on a unique key unpartitioned, such as idempotency keys, order receipts and ledger `event_ref`, or keep those keys in a small separate table.)
4. Shard by `merchant_id`, using a lookup table so a very large merchant can get its own shard.

**Cache:** Redis for merchant config, routing health and rate limits. **Never** the only record of money or idempotency.

**Availability**
- Stateless services in at least two zones.
- Synchronous copy within the region, so a zone failure loses nothing.
- A disaster-recovery region **inside India**, copied asynchronously. After switching over, reconcile the last few minutes.
- Trade-off: synchronous copying across regions loses less but makes every payment slower.
- Shed load by priority: keep payments, pause reports.

---

## 11. Security and compliance

- **PCI DSS:** keep card data in a small separate zone, so less of the system is in audit scope. Never store CVV. Never log card numbers.
- **Encryption:** TLS in transit, mutual TLS between services, encryption at rest, keys in KMS or HSM.
- **Access:** API keys stored hashed and rotatable; least privilege; two-person approval for manual money adjustments.
- **RBI:** card tokenisation (no stored card numbers for merchants or aggregators), an extra authentication step such as OTP, payment data stored in India, and payment-aggregator rules on merchant checks and escrow. Read the current circulars before quoting details.
- **Audit log:** append-only, who did what and when.

---

## 12. Operations

| Watch | Why |
|---|---|
| Success rate by method, provider, bank | First sign of a bank problem |
| p99 latency, ours and the provider's separately | Know whose fault it is |
| Count and age of `UNKNOWN` payments | Money in doubt |
| Age of the oldest unpublished outbox row | Events stuck |
| Webhook delay | Merchants blind |
| Ledger zero-sum check, reconciliation mismatches | Money correctness |

Release with canaries. Database changes must work with both old and new code.

---

## 13. Failures, fixes and patterns

The step numbers are the ones on the high-level design drawing. Walk one payment through it and say what can break at each box.

### Taking the request (steps 1 to 4)

| Step | What fails | Fix | Pattern |
|---|---|---|---|
| 1 | Traffic spike, or one merchant floods us | Rate limit per merchant; shed low-priority work | Rate limiting |
| 2 | Double click or retry | Unique idempotency key; return the saved result | Idempotency key |
| 3 | Service dies after the first commit | Recovery job finishes it; the retry gets the same payment | Recovery sweeper |
| 3 | Database primary dies | Promote the standby; clients retry with the same key | Failover |
| 4 | Risk check is slow | Short timeout, then simple rules | Fallback |

### Talking to the bank (steps 5 and 6)

| Step | What fails | Fix | Pattern |
|---|---|---|---|
| 5 | Each provider has a different API | One common interface | Adapter |
| 5 | Provider slow or down | Timeout, stop calling it, use another for new payments | Circuit breaker, Strategy |
| 5 | Service dies after calling the provider | The attempt was saved first, so ask the provider about it | Record before calling |
| 6 | **Timeout** | Mark `UNKNOWN`, check status, **never try a second provider** | State machine |
| 6 | Callback lost | Poll the status API, then reconcile | Polling |
| 6 | Callback arrives twice or early | Change state only from the expected one; park early ones | Compare-and-set |
| 6 | Success arrives after expiry | Record it and refund | Compensating action |

### After the result (steps 7 to 9)

| Step | What fails | Fix | Pattern |
|---|---|---|---|
| 7 | Crash before the event reaches Kafka | The event is already in the database | Transactional outbox |
| 7 | Kafka down | Payments continue; the outbox grows; alert | Transactional outbox |
| 7 | Several relays send out of order | One active relay per set of payments | Partitioning |
| 8 | Same event arrives twice | Unique `event_ref` in the ledger | Idempotent consumer |
| 8 | Merchant webhook down | Backoff, park, replay | Retry, dead-letter queue |
| 8 | One slow merchant delays others | Cap parallel calls per merchant | Bulkhead |
| 9 | Payout job runs twice | Fixed payout id used as the bank reference | Idempotency key |
| 9 | Our records differ from the bank's | Compare ledger, provider file and bank statement | Reconciliation |

**Name these six first:** idempotency key, state machine, Strategy with Adapter, circuit breaker, outbox, idempotent consumer. The Java code also uses Observer, so the ledger can listen for payment events.

---

## 14. Trade-offs

| Choice | Instead of | Why | Cost |
|---|---|---|---|
| PostgreSQL | A key-value store | Transactions and constraints protect money | Sharding is our job |
| Outbox | Writing to DB and Kafka directly | No lost events | Small delay, repeats possible |
| State machine and compensating refunds | Two-phase commit | Banks do not offer 2PC | Temporary in-between states |
| Live API call to pay | Queue everything | Customer needs an answer now | Must handle slow providers |
| One home region for writes | Active-active writes | Simple and correct money records | Slower failover |
| Own ledger | Working out balances from payment rows | Audit and correctness | More to build and reconcile |

---

## 15. Refunds and disputes

**Refund**
1. The merchant asks for a refund with an idempotency key.
2. Reserve the amount and create the refund as `CREATED`.
3. A worker sends it to the provider (a queue is fine here): `PROCESSING`.
4. Success: `PROCESSED`, post ledger entries, send a webhook. Certain failure: `FAILED`, release the amount. Timeout: check the status before trying again.

If the merchant has already been paid, take the refund from the next settlement or from their reserve.

**Dispute (chargeback):** the customer complains to their own bank, which pulls the money back.
1. A dispute notice arrives from the network or bank.
2. Hold that amount from the merchant's next settlement.
3. Ask the merchant for proof, such as delivery records, before the deadline.
4. Send it. Won: release the money. Lost: charge the merchant, plus any fee.

States: `OPEN -> EVIDENCE_SENT -> WON / LOST`. UPI has its own dispute system.

---

## 16. Merchant onboarding

1. Sign-up, business and owner KYC, bank account check, website review.
2. A risk level sets limits, reserve and settlement delay.
3. Test keys first. Live keys only after approval.
4. A public key for checkout, a secret key for the server (shown once, stored hashed), and a webhook signing secret.
5. Test mode uses separate data and provider sandboxes.
6. Be able to limit or suspend a merchant quickly if fraud signs appear.

---

## 17. Recurring payments

- A **mandate** is the customer's permission for future debits, set up with an extra authentication step.
- A scheduler creates each charge with key = subscription id plus billing period, so a re-run cannot bill twice.
- Workers claim due rows with `FOR UPDATE SKIP LOCKED`.
- In India the customer is told before a debit, and larger amounts need approval each time. Check the current RBI and NPCI limits.
- Failed charge: retry on set days, tell the merchant, then pause the subscription.

---

## 18. Technology and deployment

| Need | Choice | Why |
|---|---|---|
| Services | Java 25 and Spring Boot | Virtual threads suit waiting on banks |
| Money data | PostgreSQL | Transactions and constraints |
| Events | Kafka | Replay and many consumers |
| Cache and limits | Redis | Fast counters |
| Runtime | Kubernetes, for example EKS | Rolling and canary releases |
| Files and archive | Object storage | Cheap, long retention |
| Keys | KMS and HSM | Needed for card security |
| Watching | Metrics, logs and traces (OpenTelemetry) | Follow one payment across services |

```
 MUMBAI REGION (live)                          HYDERABAD REGION (standby)
 zone A          zone B          zone C
 services        services        services        services (small)
 DB primary ---> DB standby (synchronous) -----> DB copy (asynchronous)
 Kafka brokers spread across the zones --------> mirrored topics
```

---

## 19. Testing and release

| Test | What it proves |
|---|---|
| Every state move | Illegal moves are impossible |
| Same key from 100 threads | Only one charge |
| Provider sandbox and contract tests | Each connector speaks the right format |
| Timeouts, duplicate and late callbacks | Money stays correct under failure |
| Ledger entries add up to zero | No money created or lost |
| Load test at twice the peak | There is headroom |
| Daily reconciliation in production | The real proof |

**Release:** feature flags, canary 1% then 10% then everyone, watch success rate, roll back automatically. **Database changes:** add the new column, write both, move reads, remove the old one.

---

## 20. Build order

| Phase | Build | Done when |
|---|---|---|
| 1 | UPI with one provider, idempotency, states, ledger | Our records match the bank file |
| 2 | Refunds, webhooks, settlement, reconciliation | Merchants are paid without manual work |
| 3 | Cards and PCI zone, second provider, routing | One provider failing does not stop payments |
| 4 | Partitioning, sharding, second region | Load test and failover drill pass |
| 5 | Subscriptions, disputes, stronger risk checks | Each has an owner and reports |

This shows an interviewer that you can plan delivery, not only draw boxes.

---

## 21. AI in the payment system

**The main rule:** AI suggests or scores, and ordinary code moves the money. A model never writes to the ledger or changes a payment state, and payments keep working if it is down.

| Where | What AI does | Type | If it fails |
|---|---|---|---|
| Risk check | Gives each payment a fraud score | Classic ML | Use rules only |
| Router | Predicts which bank is likely to succeed | Classic ML | Fixed preference order |
| Operations | Spots a sudden drop in success rate | Anomaly detection | Normal alerts |
| Reconciliation | Suggests matches for leftover mismatches | LLM plus rules, a person approves | Manual queue |
| Disputes | Drafts the evidence pack | LLM, a person sends it | Write by hand |
| Merchant support | Answers "why did this payment fail?" | LLM with read-only tools | Human support |

```
 PAY PATH (live, strict time limit)
 Payment service --> rules --> fraud model (about 50 ms) --> allow / OTP / block
                                 too slow or down: decide on rules only

 BACK OFFICE (not live)
 Kafka events --> AI workers --> suggestions --> person approves --> normal API
```

### Building the fraud score
1. Inputs: counts per card, device and merchant over time windows, kept ready in Redis (a feature store).
2. Run in **shadow mode** first: score, do not block, and compare with what really happened.
3. True fraud labels arrive late, often weeks later through chargebacks.
4. Watch how many good customers are blocked, and whether the score drifts.
5. Keep a switch that turns the model off and leaves the rules.

### What an interviewer will probe
- **Speed:** a strict time limit and a fallback. No LLM call in the pay path.
- **Privacy:** card numbers never go to a model, and data stays in India.
- **Safety:** merchant or customer text can carry hidden instructions (prompt injection). Give tools minimum permissions, and require a person for any money action.
- **Proof:** log the model version, score and reason for every decision.

**Say this:** "Rules and code decide, models score and suggest, people approve anything unusual, and the pay path works without the model."

---

## 22. Follow-up questions

1. **"Exactly once payment?"** The network cannot promise it. Use at-least-once with idempotency, plus reconciliation.
2. **"Redis lock for idempotency?"** A lock can expire while work is running. The database unique constraint is the real guard.
3. **"10x more traffic?"** Shard by merchant, scale connectors separately, check provider limits first.
4. **"Big sale tomorrow?"** Load test, raise provider limits, per-merchant rate limits, freeze risky releases.
5. **"One merchant floods us?"** Limits per merchant, separate queues and pools.
6. **"Add a new bank?"** New connector behind the same interface; no change to payment logic.
7. **"Add subscriptions?"** A scheduler creating payments, with key = subscription id plus billing period.
8. **"Debit done but order not confirmed?"** Late callback or polling; reconciliation; auto refund if it cannot be fulfilled.
9. **"Why not Cassandra for payments?"** You need multi-row transactions and unique constraints. It can suit event history.
10. **"What do you build first?"** One method, one provider, idempotency, state machine, ledger, reconciliation. Routing comes later.

---

## 23. Two-minute summary (say it aloud)

> "A merchant creates an order, and the customer pays it through a checkout where card data goes only into a PCI zone. The payment service claims an idempotency key and saves the payment before calling any provider, and it never holds a transaction open during that call. Payments move through a state machine. A timeout means unknown, so I check status and never reroute blindly. Changes go out through an outbox to Kafka, which feeds a double-entry ledger, webhooks and analytics. Settlement pays merchants in batches, and reconciliation against bank files is the final safety net. I scale by separating the ledger, partitioning history and then sharding by merchant."

In an interview, say "I would" for anything you have not run yourself.

---

## 24. Use this as your base

Same order for any design: **clarify → requirements → numbers → API → data → boxes → hard parts → failures → trade-offs**.

| Idea here | Use it again for |
|---|---|
| Idempotency key | Order placing, ticket booking, claim submission |
| State machine | Orders, claims, loans, deliveries |
| Outbox | Any "save and publish" |
| Double-entry ledger | Wallets, loyalty points, credits |
| Reconciliation | Any two systems that must agree |
| Signed webhooks | Any partner integration |
| Router with circuit breakers | Any set of third-party providers, including LLMs |

**Test yourself with the file closed**
1. Draw section 5 from memory.
2. Explain what happens on a provider timeout.
3. Write the three ledger steps for ₹500.
4. Why is there an outbox?
5. Name three places where a double charge can start, and the guard for each.

---

## 25. Words A to Z

| Word | Meaning |
|---|---|
| Acquirer | The bank that collects money on the merchant's side |
| Authorise | Block the amount on the customer's account |
| Backoff and jitter | Wait longer, and a random bit, between retries |
| Capture | Actually take the authorised amount |
| Chargeback | Money pulled back after a customer disputes |
| Circuit breaker | Stop calling a service that keeps failing |
| Double entry | Every amount is recorded as equal debits and credits |
| Escrow | A separate bank account that holds other people's money |
| Failover | Move to another provider |
| Idempotency | Doing the same request twice has the effect of once |
| Issuer | The customer's bank |
| KYC | Checking who a person or business really is |
| KMS / HSM | Services and hardware that guard encryption keys |
| LLM | Large language model: AI that reads and writes text |
| Late success | A payment we thought failed turns out to have worked |
| Mandate | Permission for future automatic debits |
| NPCI | The organisation that runs UPI in India |
| Outbox | Events saved in the same commit as the data, sent afterwards |
| PCI DSS | The security standard for handling card data |
| Prompt injection | Hidden instructions in text that try to steer an LLM |
| PSP | Payment service provider |
| Reconciliation | Matching our records against the bank's |
| Settlement | Paying the merchant |
| SSRF | Tricking a server into calling internal addresses |
| Token | A stand-in value for a card number |
| UPI | India's instant bank-to-bank payment system |
| Void | Cancel an authorisation before capture |
| Webhook | A call we make to the merchant when something happens |
| 3-D Secure | The extra card check, usually an OTP |
