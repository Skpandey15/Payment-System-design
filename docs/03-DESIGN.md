# Step 4: System design (approved 14 December 2026, updated after the threat model and the test plan)

The drawing is one page: [03-DESIGN.pdf](03-DESIGN.pdf). Its numbers 1 to 9 are used below.

## 1. In one sentence

A shop creates an order, the customer pays through our gateway, the gateway asks a bank, records the money in a ledger, tells the shop, and later pays the shop.

## 2. What runs

| Process | What it is |
|---|---|
| Gateway app | One Spring Boot application with six modules |
| Simulator | Fake banks, and the demo shop that receives webhooks |
| PostgreSQL | Source of truth, one schema per module |
| Kafka | Carries payment events |

Every port (app, simulator, PostgreSQL, Kafka) listens on `127.0.0.1` only, so nobody else on the network can reach it.

## 3. Modules

| Module | Does | Owns these tables |
|---|---|---|
| `api` | API keys, rate limit, checkout page, incoming callbacks, operator views | `merchant` |
| `payments` | Orders, payments, refunds, states, idempotency, risk rules, outbox relay | `payment_order`, `payment`, `refund`, `idempotency_key`, `outbox` |
| `provider` | Choose a bank, call it, time out, check callbacks and status | `payment_attempt` |
| `ledger` | Double entry | `ledger_txn`, `ledger_entry` |
| `webhooks` | Sign, deliver, retry | `webhook_delivery` |
| `settlement` | Reconciliation, then daily payout | `settlement`, `settlement_item`, `recon_exception` |

A module never reads another module's tables.

## 4. Main flows

### 4.1 Card: the bank answers at once

```text
Shop     -> api       create order                                  (1)
Browser  -> api       pay, with an Idempotency-Key                  (2)
payments              commit A: claim key, payment CREATED          (3)
payments              risk rules                                    (4)
payments              commit B: attempt saved, payment PROCESSING
provider -> bank      charge, no transaction open, 10 s limit       (5)
bank     -> provider  approved                                      (6)
payments              commit C: CAPTURED, order paid, outbox row,   (7)
                                key marked DONE
api      -> Browser   captured
```

A declined card ends `FAILED`. The same key returns the same answer. A new try needs a new key.

### 4.2 UPI: the answer comes later

The bank replies "pending", so the payment is `REQUIRES_ACTION`. The customer approves on the fake bank's page. The bank sends a signed callback; we check it and set `CAPTURED`. The checkout page reads the status until then. With no approval in 10 minutes we ask the bank once more, then mark it `EXPIRED` and tell the shop `payment.failed`.

A callback can arrive **before** commit C. Both updates are conditional, so only the first one wins.

### 4.3 No answer: the important one

```text
bank does not reply in 10 s  ->  payment UNKNOWN  ->  shop is told "pending"
status checks after 5 s, 30 s, 2 min, 10 min  ->  CAPTURED or FAILED
still unknown                ->  flagged; reconciliation decides
```

It is **never** sent to another bank. The waits above, like all waits and limits, are settings.

### 4.4 After a capture (8)

Relay reads the outbox, publishes to Kafka with `payment_id` as the key. The ledger posts the entries. The webhooks module tells the shop.

Fee example: 2% and 18% GST on the fee. Round the fee and the GST to whole paise, and give the shop **the remainder**, so entries always sum to zero.

### 4.5 Refund (release 2)

Refund request with a key -> one commit reserves the amount and creates the refund -> a worker asks **the same bank** that took the money -> processed, failed or unknown -> ledger reverses, shop is told. A failed refund releases the reserved amount.

### 4.6 Reconciliation, then settlement (release 3) (9)

Once a day, or on demand for a demo:

1. Fetch the bank's file and compare it with our records. Confirm the items that match.
2. For each shop: confirmed, unsettled captures minus refunds, fees and GST. Save the settlement with a fixed payout id, then ask the bank to pay.

Items that do not match are **not paid**. They wait, and go to a list for a person. So a day's sales are paid once the bank's file for that day exists.

## 5. States

```text
Payment
CREATED ----> PROCESSING ----> CAPTURED
   |              |----------> FAILED
   v              |----------> REQUIRES_ACTION --> CAPTURED, FAILED or EXPIRED
 FAILED           '----------> UNKNOWN ----------> CAPTURED, FAILED or REQUIRES_ACTION

Refund
CREATED -> PROCESSING -> PROCESSED, FAILED or UNKNOWN
```

There is no `AUTHORIZED` state, because capture is automatic.

**Late success:** the bank reports success after we said `EXPIRED` or `FAILED`. Record it as `CAPTURED` and refund it (release 2). In release 1 it is flagged for the operator.

## 6. What breaks, and the fix

### `api`

| Fails | Fix |
|---|---|
| The app stops | Shop retries with the same key after restart. One instance is an accepted limit |
| Too many requests | Limit secret-key calls per shop, and checkout calls per order and per IP address; reply `429` |
| A fake callback | Verify signature, bank, reference and amount |
| An API key leaks | Keys are stored hashed and can be replaced |

### `payments`

| Fails | Fix |
|---|---|
| Double click or retry | Unique key: replay the answer, `409` while running, `422` if the request differs |
| Crash after commit A | Recovery job marks it `FAILED`. Safe: no attempt exists, so the bank was never called |
| Crash during the bank call | Recovery job asks the bank using our reference |
| Two payments succeed for one order | `paid_payment_id` is set once; refund the extra one |
| Two refunds at once | One conditional update reserves the amount |
| A retry after the order is paid | The key is checked before the order, so the first answer comes back |
| A retry after a decline or a timeout | Every outcome finishes the key, so the first answer comes back |
| A shopper takes a key the shop uses | With a checkout token, a key belongs to one order |
| Many card attempts on one order | At most 5, then `FAILED` with reason `risk` |

With our fake bank, "no record" after the timeout means the request never arrived. With a real bank, check its rules before trusting that.

### `provider`

| Fails | Fix |
|---|---|
| Bank is slow or down | Timeout; circuit breaker opens; **new** payments go to the other bank |
| Too many calls waiting | Limit per bank; extra requests fail fast |
| A reply we do not understand | Treat as `UNKNOWN` |
| Connection refused, nothing sent | Safe to use the other bank |

### PostgreSQL and Kafka

| Fails | Fix |
|---|---|
| PostgreSQL is down | Payments are refused; nothing is left half done. No standby on a laptop |
| Kafka is down | Payments continue; events wait in the outbox |
| An event arrives twice | Consumers ignore it |
| An event cannot be processed | After a few tries, move it to a dead-letter topic and tell a person |
| Someone on the network sends a fake event | Ports are open to this machine only |
| A bug or attacker tries to wipe the ledger | The app's database user cannot delete or truncate |

### `ledger`, `webhooks`, `settlement`

| Fails | Fix |
|---|---|
| Ledger stops midway | Kafka is told "done" only after the database commit |
| A captured payment is never posted | The daily reconciliation lists it |
| Entries do not balance | Written in one transaction; tests and a scheduled check prove the sum is zero |
| Shop's server is down | Retry with growing gaps for a day, then park for replay |
| One slow shop | Limit parallel calls per shop |
| Shop gives an internal address as its webhook | Block it (the demo shop is allowed in development only) |
| Settlement runs twice | Unique shop and period; each payment settles once |
| Payout call times out | Check with the same payout id |
| Records differ from the bank | Compare before paying: hold the money and list the difference |

## 7. Differences from the production design

| Production | This app | Why |
|---|---|---|
| Separate services | Modules in one app | ADR-001 |
| Ledger in its own database | Its own schema | ADR-002 |
| Card vault in a PCI zone | Test tokens only | No card data |
| Standby and second region | One PostgreSQL | Laptop |
| Real providers | Fake banks | No real money |
| Redis | Memory | ADR-001 |
| Managed key store | Local settings, kept out of Git | Laptop |

## 8. Addition approved on 14 December

**A second fake bank (bank B).** It is not in the requirements. It lets us show routing (the Strategy pattern) and what the circuit breaker is for. It is the same simulator under a second name.

## 9. Check yourself

Close this file. Redraw the picture with its nine numbers. Then name one failure and its fix for numbers 3, 5, 6 and 7.
