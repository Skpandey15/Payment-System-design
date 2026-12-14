# Step 2: Estimation (approved 14 December 2026)

All inputs are assumptions. Say them aloud before you calculate.

## 1. Two sizes

| | Production design | Our laptop app |
|---|---|---|
| Payments a day | 10 million | Load test only |
| Payments a second | 116 average, 1,200 peak | 100 sustained for 10 minutes |
| How it is checked | On paper | Measured |

100 a second is 8.6 million a day, close to the production **average**. It does not prove the production **peak**.

I read the requirement "100 requests a second" as 100 new payments a second, which is the harder reading.

## 2. One payment, in database terms

| Table | New rows | Updates |
|---|---|---|
| payment_order | 1 | 1 |
| idempotency_key | 1 | 1 |
| payment | 1 | 2 |
| payment_attempt | 1 | 1 |
| outbox | 1 | 1 |
| ledger_txn | 1 | 0 |
| ledger_entry | 4 | 0 |
| webhook_delivery | 1 | 1 |
| **Total** | **11** | **7** |

About 6 to 7 commits per payment.

## 3. Load at 100 payments a second

| What | Working | Result |
|---|---|---|
| API requests | order, pay, callback, 2 status reads = 5 per payment | 500 a second |
| Row writes | 100 x 18 | 1,800 a second |
| Commits | 100 x 6.5 | about 650 a second |
| Events to Kafka | 1 to 3 per payment | 100 to 300 a second |
| Payments in a 10 minute test | 100 x 600 | 60,000 |
| Storage per test | 60,000 x 5 KB | about 300 MB |

## 4. The two sums that shape the design

**Calls waiting on the bank** = arrival rate x waiting time.

| Case | Working | In flight |
|---|---|---|
| Normal | 100 a second x 2 s | 200 |
| Bank hanging until our 10 s timeout | 100 x 10 s | 1,000 |

So bank calls need virtual threads or async calls, and a strict timeout.

**Database connections** = commits a second x time per commit.

| Design | Working | Connections busy |
|---|---|---|
| Commit, then call the bank | 650 x 5 ms | about 3 (a pool of 20 is plenty) |
| Hold the transaction during the call | 100 x 2 s | 200 (the pool runs out) |

## 5. Time budget for the pay request (p99, without the bank)

| Step | Budget |
|---|---|
| Check API key and rate limit | 20 ms |
| Claim key and save payment | 50 ms |
| Risk rules | 20 ms |
| Save attempt | 50 ms |
| Save result and outbox row | 50 ms |
| Code, JSON, garbage collection | 60 ms |
| **Total** | **250 ms** |

The target is 500 ms, so half is spare. The ledger and webhooks run afterwards and are not counted.

## 6. After an outage

Kafka is down for 10 minutes at 100 payments a second: 60,000 events wait in the outbox. A relay sending 100 rows every 100 ms moves 1,000 a second. With 100 new ones still arriving, the backlog clears at 900 a second, in about **67 seconds**.

## 7. Does the laptop fit?

This Mac has 15 CPU cores and 24 GB of memory. Colima is set to 4 CPU, 10 GB and 40 GB of disk. PostgreSQL and Kafka run inside Colima; the app and the load tool run on the Mac. No change is needed.

**Risk:** disk writes inside a virtual machine can be slow. The first load test will show whether 650 commits a second is comfortable.

## 8. What this tells us (input to the ADRs)

1. Never hold a database transaction open during a bank call.
2. One PostgreSQL is enough for this app.
3. Kafka is **not** needed for speed at this size. A polled table would cope. Whether to use it is a real decision, and it gets its own ADR.
4. The bank call needs a timeout, and many of them must be able to wait at once.

Build effort is estimated at step 11, when the slices are known.
