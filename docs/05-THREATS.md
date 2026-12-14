# Step 8: Threat model (approved 14 December 2026)

How someone could abuse this gateway, what stops them, and which risks we accept.

## 1. Start with a puzzle (made up)

A shop is paid ₹50,000 for a sale that never happened. No key was stolen, no signature was forged, and nobody logged in to the database. **How?**

Guess first. The answer is in section 8.

## 2. What we protect

| Asset | Harm if lost |
|---|---|
| Correct money: payments, ledger, payouts | Someone is charged or paid wrongly |
| Secrets: shop keys, signing secrets, admin key | Someone can act as a shop, a bank or us |
| Personal data: UPI id, shop's bank account | Privacy harm |
| Availability | Shops cannot take payments |

## 3. Where trust changes

```text
      not trusted                          ours
B1  shopper's browser    ------------->  |
B2  shop's server        ------------->  |  gateway app
B3  bank                 <------------>  |       |
B4  shop's webhook URL   <-------------  |       '---- B6  PostgreSQL, Kafka
B5  operator             ------------->  |
```

At each arrow, ask six questions (**STRIDE**):

| Letter | Question |
|---|---|
| S, spoofing | Can someone pretend to be the caller? |
| T, tampering | Can someone change what is sent or stored? |
| R, repudiation | Can someone deny having done it? |
| I, information disclosure | Can someone read what they should not? |
| D, denial of service | Can someone stop it working? |
| E, elevation of privilege | Can someone do more than they are allowed? |

## 4. Eight gaps found, and their fixes

This is the part to read. All eight fixes were applied on 14 December; each **Problem** describes the design before the fix. Only the database fixes could be run and tested. The others are written into the design and need tests when the code is built.

### 4.1 High: we can pay a shop before checking with the bank

- **Problem:** the design pays the shop, and compares with the bank's file *afterwards*. Its own failure table says "hold the money". Money already sent cannot be held.
- **Fix:** compare first. Pay only items that match the bank's file; the rest wait and are listed. Payout moves to the next day.
- **Changed:** design section 4.6, LLD, and the database: an item cannot be settled until the bank confirms it.

### 4.2 High: whoever reaches Kafka can invent a payment

- **Problem:** `ledger`, `settlement` and `webhooks` believe every event. On a laptop, Kafka has no password, and a published port can be open to everyone on the same Wi-Fi.
- **Fix:** publish Kafka, PostgreSQL, the app and the simulator on `127.0.0.1` only. A real product adds Kafka login and write permissions.
- **Changed:** design section 2. Built in S0: `compose.yaml`, the app settings and `scripts/check-ports.sh`.

### 4.3 High: a retry after success gets an error

- **Problem:** `pay()` checks "is this order already paid?" *before* it looks at the idempotency key. If the first reply is lost, the retry gets `409` instead of the first response. No double charge, but the shop may think the payment failed.
- **Fix:** check the caller, then the key (replay if seen), then the order. All inside commit A.
- **Changed:** LLD section 6.

This one is a plain bug, not an attack. Tracing the attack path showed it.

### 4.4 Medium: shoppers can use up the shop's idempotency keys

- **Problem:** keys are unique per shop. A shopper with a checkout token for their own order can claim any key in that shop. If the shop's keys are guessable (`order-982-1`), the real payment later fails with `422`. Nothing is read or moved.
- **Fix:** for checkout-token calls, make the key unique per **order**. Add a `scope` column to the primary key.
- **Changed:** database V1, LLD, API contract.

### 4.5 Medium: one shopper can block a whole shop

- **Problem:** the rate limit is per shop, so one shopper's flood uses it up and every other shopper gets `429`.
- **Fix:** limit checkout calls per order and per IP address; limit secret-key calls per shop. Also allow at most 5 payment attempts per order, which slows card testing.
- **Changed:** design, LLD, API contract.

### 4.6 Medium: the ledger can be emptied despite its triggers

- **Problem:** the triggers refuse `UPDATE` and `DELETE`, but PostgreSQL does not run them for `TRUNCATE`. A table's owner can also switch them off.
- **Fix:** migrations run as the owner; the app logs in as a second database user which, on the ledger tables, may only read and add rows.
- **Changed:** database migrations and README.

### 4.7 Medium: one bank can approve another bank's payment

- **Problem:** a callback to `/v1/callbacks/b` is checked with bank B's secret, but nothing says the attempt must belong to bank B.
- **Fix:** reject it if the attempt's bank is not the bank in the path.
- **Changed:** design, LLD section 8, API contract.

### 4.8 Medium: nothing stops a real card number coming in

- **Problem:** the requirement says no card numbers anywhere, but `token` accepts any text.
- **Fix:** accept only `tok_` followed by letters and underscores. No digits, so a card number cannot hide behind the prefix.
- **Changed:** API contract.

## 5. Already covered by the design

| Attack | STRIDE | What stops it |
|---|---|---|
| Shopper changes the amount | T | The amount comes from the order; the pay request has none |
| Double click or retry charges twice | T | Idempotency key, unique in the database |
| Fake or changed bank callback | S, T | Signature, then amount and reference checks |
| Old callback sent again | S | Timestamp check; the state moves only once |
| Shop reads another shop's data | I, E | Every lookup is by the caller's shop; others get `404` |
| Refund of more than was paid | T | Conditional update and a check constraint |
| One event posted twice | T | Unique `event_ref` |
| Shop paid twice | T | Unique shop and day; a settled item cannot change |
| Webhook URL points inside our network | I, E | `UrlGuard` |
| Someone fakes our webhook to a shop | S | Signed with that shop's secret; the shop must check it |
| Slow bank or slow shop drags us down | D | Timeouts, circuit breaker, limits per bank and shop |
| Stolen database reveals API keys | I | Only hashes of long random keys are stored |

## 6. Rules the code must follow

These need no design change. They go into `CLAUDE.md` (step 10) and tests (step 9).

**Secrets and signatures**
- A separate random secret for each purpose. No default values: the app refuses to start without them.
- Sign the raw bytes received. Compare signatures and keys in constant time.
- Reject timestamps more than 5 minutes old.
- Encrypt webhook secrets with AES-GCM; keep that key outside the database.
- Create demo shops with random keys, shown once. No key in Git.

**Web**
- Checkout page: no third-party scripts, a Content-Security-Policy, no framing, no CORS.
- Put the checkout token after `#` in the page address, so it stays out of server logs.
- Webhooks: do not follow redirects; check the resolved IP address at the moment of sending.
- Request bodies up to 16 KB. Only the health and metrics actuator endpoints.

**Data and build**
- SQL with parameters only.
- Never log keys, tokens, signatures, UPI ids or account numbers.
- Log who asked for every change to money: shop, kind of credential, request id.
- Fixed versions of libraries and images, scanned in CI.

**AI (release 4)**
- Treat the bank's file as untrusted text. The model gets ids and amounts only, answers from a fixed list of causes, has no tools, and a person decides.

## 7. Risks accepted (14 December 2026)

| # | Risk | Why it is acceptable here | A real product would |
|---|---|---|---|
| R1 | One admin key; we cannot tell which person acted | One operator | Named logins, roles, audit log |
| R2 | Someone with database write access can add false but balanced entries, or change a shop's bank account | Only you have access | Two-person approval, alerts |
| R3 | A shop is paid, then refunds, and has no new sales: we lose the money | No real money | Check the shop's balance or keep a reserve |
| R4 | A checkout token never expires | It works for one order only | Add an expiry |
| R5 | Plain HTTP between processes | Everything stays on one laptop | TLS, and two-way TLS to banks |
| R6 | The simulator has no login | It listens on `127.0.0.1` only (gap 4.2) | Not applicable |
| R7 | A leaked shop key is replaced by hand in the database | One developer | Self-service, two active keys |
| R8 | A false "approved" from a bank is found only at reconciliation (release 3) | Fake banks | Same check, run more often |

## 8. The puzzle

Someone who could reach Kafka published a fake `payment.captured` event. `settlement` recorded it and paid the shop at the next run. Our own app wrote every database row.

Two fixes stop this payout, and either one is enough: **close the port** (4.2), or **compare with the bank before paying** (4.1). Having both is *defence in depth*.

## 9. Check yourself

Without looking: which of the six STRIDE questions does a signature answer, and which does it not?
