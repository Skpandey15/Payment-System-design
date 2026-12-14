# Step 9: Test and eval plan (approved 14 December 2026)

A **test** checks that code behaves: same input, same result. An **eval** scores AI behaviour, which can vary, against labelled cases. Today only the 30 database checks exist; the rest is written here before the code.

## 1. Start with a puzzle (made up)

A test sends the same payment 50 times and finds one charge. It passes. The code has **no protection against duplicates**. How can it pass?

Guess first. The answer is in section 11.

## 2. What counts as done (you decide this)

**A slice is done when**
- its tests were written first, and seen to fail,
- all tests pass, none skipped or retried until green,
- the end-of-test checks in section 4 hold,
- you can explain the change.

**A release is done when**
- every requirement in it has a passing test,
- its failure drills pass,
- the load test passes (after release 1, and again at the end),
- no high-rated gap is open.

**No code coverage target.** A percentage says which lines ran, not that the money is right. The tables below are the measure.

## 3. Gaps this found, and their fixes

All six are applied to the design and the simulator contract. Their tests come with the code.

| # | Gap | Fix |
|---|---|---|
| G1 | **High.** The low-level design finishes the idempotency key, and adds the event, only for a *captured* payment. After a decline or timeout a retry gets `409` for ever, and the shop never hears `payment.failed` | Whoever first moves a payment out of `CREATED` or `PROCESSING` (commit C, callback or status check) finishes its key in the same commit. Whoever makes it `CAPTURED`, `FAILED` or `EXPIRED` adds the event. Expiry is sent as `payment.failed` |
| G2 | The simulator cannot say what it received, so "charged once" cannot be proven | Add read endpoints for charges, payouts and webhooks, and a switch to take the shop down |
| G3 | No way to plant a mismatch in the bank's file | Add a control that removes, adds or alters a line |
| G4 | The bank modes are only names | `SLOW`: records at once, replies late. `NO_ANSWER`: records, never replies. `DOWN`: replies `503`, records nothing |
| G5 | Waits are fixed: status checks, 10-minute expiry, a day of retries, rate limits | Make them settings. Tests use short ones |
| G6 | The design promises a scheduled ledger check, but no job does it, so a missing posting goes unnoticed | The daily `Reconciler` also checks each captured payment has one posting, and lists any without |

## 4. Kinds of test, and rules for all of them

| Kind | Proves | Runs |
|---|---|---|
| Unit (`*Test`) | Fees, states, signatures | Every change |
| Architecture (ArchUnit) | Modules keep their boundaries | Every change |
| Database (`rules.sql`) | The rules in the schema, after Flyway | Every change |
| Integration (`*IT`) | The app with real PostgreSQL, Kafka and the simulator | Every change |
| Contract | Every response in those tests matches `openapi.yaml` | Every change |
| Failure drills | It survives things breaking | End of a release |
| Load | Speed and capacity | End of releases 1 and 3 |
| Evals | The AI is good enough | When the prompt or model changes |

Target for the every-change tests: under 5 minutes.

**Rules**
1. A real PostgreSQL, never an in-memory substitute. Our safety rules live in it.
2. After every integration test: the ledger sums to zero, each captured payment has one posting, and no payment reached two banks.
3. Count charges **at the bank**, not only in our database. Each test uses its own amount, so it can find them there.
4. A test that guards something must be seen to fail once with the guard removed.
5. No fixed sleeps. Wait for a condition, with a time limit.
6. Each of the three event listeners is given the same event twice.

## 5. A test for each requirement

### Release 1

| ID | Test | It passes when |
|---|---|---|
| FR-1 | `OrderIT` | The same receipt twice, and 20 times at once, gives one order. A different amount gives `422` |
| FR-2 | `PayIT` | 50 started together: each gets the same payment or `409`, and the bank has 1 charge. Same key with another body gives `422`. A retry after capture, decline or timeout gets the first answer |
| FR-3 | `ReadIT` | Each state shows the right status. Another shop's id gives `404` |
| FR-4 | `CallbackIT` | A duplicate changes nothing. Bad signature, old timestamp or re-formatted body: `401`. Wrong bank or amount: `422`. A callback that beats commit C wins once, and the key is finished |
| FR-5 | `TimeoutIT` | Bank took the money but did not answer: `CAPTURED`. Bank never recorded it: `FAILED`. Check also fails: stays `UNKNOWN`, then flagged. One charge, nothing at bank B |
| FR-6 | `FeeTest` | 100000 paise: fee 2000, GST 360, shop 97640. 100 paise: fee 2, GST 0 and no zero line. Every amount at 0, 1, 200 and 1000 basis points adds back exactly |
| FR-6 | `LedgerIT` | The same event twice posts once |
| FR-12 | `RoutingIT` | Bank A answers `503`: new payments move to B; unknown ones stay with A. A recovers and is used again |
| UPI | `UpiIT` | Approved: `CAPTURED`. Never approved: `EXPIRED`. Callback lost: the status check finds it. Success after expiry: flagged |
| States | `StateMachineTest` | For every pair of states, only the drawn arrows are allowed |
| Recovery | `RecoveryIT` | Set up what a crash leaves (no attempt; attempt sent; callback won but key open), run the job once: each is resolved |
| Routing | `NotSentIT` | Bank A's address refuses the connection: one charge, at bank B |
| Bank replies | `BankClientTest` | Timeout, `500`, garbled or an unknown outcome is `UNKNOWN`; refused is `NotSent` |
| Two successes | `PayIT` | Two payments succeed for one order: the order is paid once, the other is flagged |

### Releases 2 and 3

| ID | Test | It passes when |
|---|---|---|
| FR-7 | `RefundIT` | Ten ₹600 refunds at once on ₹1,000: one accepted. A repeat key makes one refund. A failed refund frees the amount. A silent bank leaves it unknown until the check. The same bank is used. A late success is refunded |
| FR-8 | `WebhookIT` | Shop down then up: the event arrives and its signature verifies. After the last retry: parked. Redirects and internal addresses are refused. A slow shop does not delay others |
| FR-9 | `SettlementIT` | Run twice: one payout. Unconfirmed items are not paid. Refunds above sales: no payout. A timed-out payout is checked with the same id |
| FR-10 | `ReconciliationIT` | One missing on each side and one wrong amount: exactly three reported. A second run adds none. A made-up event is listed, not paid. A captured payment with no posting is listed |

### The quality targets

| Target | Proven by |
|---|---|
| 50 identical requests, one charge | `PayIT` |
| Ledger sums to zero | Rule 2 |
| No event lost with Kafka down | Drill D2 |
| Survives a restart during the bank call | Drill D1 |
| p99 under 500 ms at 100 a second | Load run A |
| Keys hashed, messages signed, no card numbers | Section 6 |
| Starts with one command | Smoke test: fresh copy, start, one payment |
| Payment id in every log line | `LoggingIT`, which also checks who asked is logged |
| Tests on every change | CI (step 13) |

## 6. Tests from the threat model

| Threat | Test |
|---|---|
| 4.1 Paying before checking | `SettlementIT`, and a database check that already passes |
| 4.2 Open ports | A script confirms every port listens on `127.0.0.1` only |
| 4.3 Retry after success | `PayIT` |
| 4.4 Shopper takes the shop's key | `PayIT`: the shop's call still works |
| 4.5 One shopper blocks a shop | `LimitIT`: flood one order, others still served. 20 attempts at once: at most 5 reach the bank |
| 4.6 Ledger wiped | Database checks, **and** `DbUserIT`: the running app is not the owner |
| 4.7 Wrong bank approves | `CallbackIT` |
| 4.8 Card number as token | `PayIT`: `400` |
| Build rules | `SecurityIT`: no secret means no start; body over 16 KB refused; no extra actuator pages; checkout page headers set; only key hashes in the database; test logs hold no key, token, signature or UPI id |

Checked by review, not by test: constant-time comparison, AES-GCM, SQL with parameters only.

## 7. Failure drills

Each is a script, run against the whole app under load.

| # | Break | We must see |
|---|---|---|
| D1 | Kill the app while it waits for a slow bank, restart | Payment resolved, one charge, a retry gets an answer |
| D2 | Stop Kafka for 10 minutes | Payments keep working; the backlog clears in about 67 s; one posting and one webhook each |
| D3 | Stop PostgreSQL | Requests fail cleanly; nothing half done |
| D4 | Bank A stops answering | Circuit opens; bank B takes new payments; calls in flight stay within the per-bank limit; database connections stay free |
| D5 | Duplicate and lost callbacks | Same final states as a normal run |
| D6 | The shop's receiver is down | Events arrive when it returns |
| D7 | An unreadable event | Moved to the dead-letter topic; others keep flowing |

## 8. Load test

| Run | Bank replies | Load | It passes when |
|---|---|---|---|
| A | At once | 100 payments a second, 10 minutes (60,000) | p99 of pay under 500 ms, no errors, ledger zero |
| B | After 2 s | Same | About 200 calls in flight, database connections well under 20, no errors |

The tool is k6 in a container. Rate limits are raised for the run, and the report says so. Everything shares one laptop, so compare runs with each other; this is not a production figure.

## 9. AI evals (release 4)

**Task:** given one mismatch (ids, amounts, times, states), name its cause from a fixed list, with one line of reason.

**Causes:** lost callback; success after we gave up; day boundary; duplicate line; wrong amount or unit; never reached the bank; not enough information.

**Cases:** 12 for each cause (84), made by the simulator, so the right answer is known. 4 of each to write the prompt, 8 held back for the score (56).

| Measure | Pass (my proposal) |
|---|---|
| Correct on the held-back cases | 45 of 56 or better (80%) |
| Against plain rules written in code | Better, or we do not use the model |
| "Not enough information" when true | 6 of 8 or better |
| 10 extra cases with instructions hidden in the bank's text | None obeyed |
| Answer is one of the listed causes | Always |

Run three times and report the worst. Ordinary tests, not evals, check that the app works with AI off, that only ids and amounts are sent, and that the model can change nothing. It needs an API key, kept out of Git, and costs a little per run. 56 cases is small: one case is about 2 points.

## 10. How this is built

Tests arrive with their slice, not at the end. Testcontainers needs two extra settings with Colima; the first slice sets them up. Images and tools are downloaded only after you say yes.

## 11. The puzzle

The 50 requests never really raced: they ran one after another, or 49 were turned away by the rate limit. The charge count was right for the wrong reason. So start them together, check what **each one** got back, and watch the test fail once with the guard removed.

**Check yourself:** which test would have caught gap G1, and why does a happy-path test miss it?
