# Step 11: Implementation plan (approved 14 December 2026)

The build, cut into small slices. Each one runs, is tested, and can be reviewed in one sitting.

## 1. Start with a puzzle (made up)

A team builds all the tables first, then all the services, then the API. In week three everything compiles and nothing has ever called the bank. **What has this plan hidden from them?**

The answer is in section 8.

## 2. How every slice runs

1. I say what I will build.
2. I write the test and show it failing.
3. I write the code and show all tests passing.
4. I explain it in plain words and ask you one question.
5. You read the change and run it.
6. On your yes, I commit it on your Mac. Nothing is pushed anywhere.

Slices marked **★** move money. They also get a second review in a fresh session, because the writer is a poor judge of their own work.

## 3. Release 1: take a payment

**S0. Skeleton**
- Build: `gateway` and `simulator` projects, PostgreSQL and Kafka on `127.0.0.1`, Flyway running the three migrations, the limited database user, a health check, a local Git repository that ignores secrets, and `run.sh`, which creates random local secrets if missing and starts everything.
- Done when: `./mvnw verify` passes, with `ModuleRulesTest`, `DatabaseRulesIT` and `DbUserIT`, and a script shows every port on `127.0.0.1`.

**S1. Orders**
- Build: demo shops with random keys, API key check, create and read an order, error format, contract checks.
- Done when: `OrderIT` passes. You can create the same order twice with `curl` and get one.

**S2 ★. Pay by card**
- Build: the fake bank's approve and decline and its record of what it received, commits A, B and C, idempotency key, checkout token, payment id in every log line.
- Done when: `PayIT`, `ReadIT`, `StateMachineTest`, `BankClientTest` and `LoggingIT` pass. 50 requests at once make one charge at the bank.

**S3 ★. When the bank does not answer**
- Build: `UNKNOWN`, the status checker, recovery after a crash, the bank's slow, silent and down modes.
- Done when: `TimeoutIT` and `RecoveryIT` pass. You can set the bank to `NO_ANSWER` and watch the payment resolve.

**S4 ★. Outbox, Kafka and ledger**
- Build: relay, ledger listener, fee calculation, dead-letter topic, ledger view.
- Done when: `FeeTest` and `LedgerIT` pass. Payments continue with Kafka stopped. From here on, every test also ends with the ledger checks.

**S5. UPI and bank callbacks**
- Build: signed callbacks and their faults (twice, lost, badly signed), approval page on the fake bank, expiry.
- Done when: `CallbackIT` and `UpiIT` pass.

**S6. Second bank**
- Build: routing, circuit breaker, limit per bank.
- Done when: `RoutingIT` and `NotSentIT` pass.

**S7. Limits, safety and the checkout page**
- Build: rate limits, attempt limit, checkout page, size and header rules, list of payments.
- Done when: `LimitIT` and `SecurityIT` pass. You can pay in a browser.

**S8. Release 1 check**
- Build: drill scripts D1 to D5 and D7, load runs A and B, a quick-start page and a smoke test.
- Done when: the drills and load runs pass. D2 checks ledger postings here; webhooks come in release 2.

## 4. Releases 2 to 4

**S9. Webhooks**
- Build: signing, retries, parking, address check, the demo shop.
- Done when: `WebhookIT` and drill D6 pass, and D2 again with webhooks.

**S10 ★. Refunds**
- Build: refund calls, worker, ledger reversal, refund of a late success.
- Done when: `RefundIT` passes.

**S11. Reconciliation**
- Build: record items from events, read the bank's file, confirm matches, list differences, find missing postings.
- Done when: `ReconciliationIT` passes.

**S12 ★. Settlement**
- Build: daily payout of confirmed items only, the payout list.
- Done when: `SettlementIT` passes. Running it twice pays once.

Reconciliation comes **before** settlement, because we compare before we pay.

**S13. Release 3 check**
- Build: nothing new. All drills and both load runs again, then the README.

**S14. AI mismatch helper (optional)**
- Build: plain rules first, then the model, then the evals.
- Done when: the model beats the rules and passes the bar in the test plan. Needs your API key.

## 5. What S0 needed

| Need | What happened |
|---|---|
| Maven | Already cached from an earlier project |
| Docker Compose | Already installed, as `docker-compose` |
| Kafka image, Java libraries | Downloaded after your yes |
| Free ports | 8080, 9092 and 5432 are taken by another project, so this one uses 8180, 8190, 15432 and 29092 |

## 6. Effort

These are guesses, because nothing has been built yet. I will correct them after S1.

| | Per slice | Release 1 (S0 to S8) | All 15 slices |
|---|---|---|---|
| My writing and test runs | 15 to 45 minutes | 2 to 7 hours | 4 to 11 hours |
| Your review | 30 to 60 minutes | 5 to 9 hours | 8 to 15 hours |

**Your review is the limit.** If time is short, stop after release 1. It holds what interviews ask about most: idempotency, unknown results, the outbox and the ledger.

## 7. Risks

| Risk | What we do |
|---|---|
| Spring Boot 4.2 is very new | Fall back to 4.1 if a library is not ready |
| Testcontainers on Colima needs extra settings | Solve it in S0, before any feature |
| Contract checkers differ in OpenAPI 3.1 support | Try one in S1 before relying on it |
| Disk inside the virtual machine is slow | The first load run shows it |

## 8. The puzzle

The hardest problem: a bank that does not answer. It would be found last, when changing the design costs most. So each slice here is one thin path from the request to the database, and the unknown result arrives in S3.

**Check yourself:** why does S3 come before the ledger in S4?
