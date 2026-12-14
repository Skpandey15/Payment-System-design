# Step 7: Low-level design (approved 14 December 2026, updated after the threat model and the test plan)

The drawing is one page: [04-LLD.pdf](04-LLD.pdf).

## 1. Code layout

```text
gateway/     com.paygate.api | payments | provider | ledger | webhooks | settlement | shared
simulator/   fake banks and demo shop (shares no code with the gateway)
```

In each module, the top package is what others may use. Everything under `internal` is private. An ArchUnit test fails the build if that is broken.

## 2. Who may call whom

```text
api         -> payments, provider, ledger, webhooks, settlement
payments    -> provider
settlement  -> payments, provider, ledger
ledger, webhooks, settlement  read events published by payments
```

There are no cycles. When a lower module needs merchant data, it declares a small interface (a **port**) and `api` implements it: `FeePolicy` (ledger), `MerchantEndpoints` (webhooks), `PayoutAccounts` (settlement).

## 3. Main classes

| Module | Others use | Inside |
|---|---|---|
| `api` | (nothing) | controllers, `ApiKeyAuthenticator`, `CheckoutTokens`, `RateLimiter`, `ProblemHandler`, `MerchantDirectory` |
| `payments` | `Payments`, `PaymentState`, `PaymentEvent` | `PaymentService`, `IdempotencyStore`, `PaymentStateMachine`, `RiskRule`, repositories, `OutboxRelay`, `StatusChecker` |
| `provider` | `BankGateway`, `BankResult` | `BankRouter`, `HttpBankClient`, `CallbackVerifier`, `AttemptRepository` |
| `ledger` | `Ledger`, `FeePolicy` | `LedgerListener`, `PostingRules`, `FeeCalculator` |
| `webhooks` | `MerchantEndpoints` | `WebhookListener`, `Dispatcher`, `Signer`, `UrlGuard` |
| `settlement` | `Settlements`, `PayoutAccounts` | `SettlementListener`, `SettlementRun`, `Reconciler` |

## 4. Patterns, and what breaks without each

| Pattern | Where | Without it |
|---|---|---|
| State machine | `PaymentStateMachine` | A late callback turns a captured payment into failed |
| Compare-and-set | repositories | Two threads both "win" the same update |
| Idempotency key | `IdempotencyStore` | A retry charges twice |
| Adapter | `HttpBankClient` | Bank formats leak into payment code |
| Strategy | `BankRouter` | Routing rules become `if` chains in the service |
| Circuit breaker, bulkhead | around each bank | One slow bank uses every thread and connection |
| Transactional outbox | `OutboxRelay` | Events are lost on a crash |
| Idempotent consumer | the three listeners | A repeated event posts money twice |
| Dependency inversion (ports) | `FeePolicy` and others | `ledger` and `api` depend on each other |

**Left out on purpose:** event sourcing, CQRS, a saga framework, a generic repository and factories with one product. Nothing in the requirements needs them.

## 5. Key types

```java
sealed interface BankResult {
    record Approved(String bankRef) implements BankResult {}
    record Declined(String bankRef, String reason) implements BankResult {}
    record Pending(String bankRef, String approvalUrl) implements BankResult {}
    record Unknown(String why) implements BankResult {}
    record NotSent(String why) implements BankResult {}
}

sealed interface Claim {
    record Owner(UUID paymentId) implements Claim {}
    record Replay(int status, String body) implements Claim {}
    record InProgress() implements Claim {}
    record Mismatch() implements Claim {}
}
```

The compiler makes every `switch` over these handle each case, so a new result cannot be forgotten.

```java
PaymentState next = switch (result) {
    case BankResult.Approved _ -> PaymentState.CAPTURED;
    case BankResult.Declined _ -> PaymentState.FAILED;
    case BankResult.Pending _  -> PaymentState.REQUIRES_ACTION;
    case BankResult.Unknown _  -> PaymentState.UNKNOWN;
    case BankResult.NotSent _  -> PaymentState.FAILED;   // no bank was reached
};
```

## 6. The pay method: where each commit is

```java
PaymentView pay(PayCommand cmd) {   // api has checked the caller and set the shop id and key scope
    Claim claim = tx.execute(() -> claimAndCreate(cmd));                 // commit A
    if (!(claim instanceof Claim.Owner owner)) return replayOrReject(claim);

    Order order = orders.get(cmd.orderId());
    if (risk.rejects(cmd, order)) return tx.execute(() -> fail(owner, "risk"));

    Bank bank = router.pick(cmd.method(), Set.of());        // skips open circuits
    Attempt attempt = tx.execute(() -> startProcessing(owner, bank));    // commit B
    BankResult result = banks.charge(attempt);              // NO transaction open

    if (result instanceof BankResult.NotSent) {             // only now is a retry safe
        attempt = tx.execute(() -> replaceAttempt(attempt, router.pick(cmd.method(), Set.of(bank))));
        result = banks.charge(attempt);
    }
    return record(attempt, result);                         // commit C
}
```

Inside commit A, **claim the key first, then check the order**. A retry for a paid order then gets the first answer, not `409`. A `404` or `409` thrown here rolls the claim back.

`RiskRule` allows 5 payments per order. It counts after commit A, so even parallel requests cannot get more than 5 through: the sixth to commit always sees at least 6.

Commit C moves the state **only if it is still `PROCESSING`**. If a callback got there first, it changes nothing and returns the current payment.

**One rule for every path** (commit C, callback, status check, risk rule and recovery). In the same commit as the state change:

- whoever first moves a payment out of `CREATED` or `PROCESSING` finishes its idempotency key, with the response;
- whoever makes it `CAPTURED`, `FAILED` or `EXPIRED` adds the outbox row (`EXPIRED` is sent as `payment.failed`);
- whoever makes it `CAPTURED` also marks the order paid.

Put this in one method that all of them use.

If a second payment succeeds for a paid order, it is flagged for refund.

## 7. Background work

| Job | How often | What it does |
|---|---|---|
| `OutboxRelay` | every 100 ms | Sends up to 100 events |
| `StatusChecker` | every second | Due payments: crashed, unknown or waiting for approval |
| Refund worker | every second | Sends new refunds to the bank |
| `Dispatcher` | every 500 ms | Due webhooks |
| `Reconciler`, then `SettlementRun` | daily | Compare records, then pay shops |

`Reconciler` gets the bank's file and each payment's bank reference through `provider`, and sets `bank_confirmed_at` on the items that match. `SettlementRun` pays only those.

`Reconciler` also asks `ledger` for the posting of each payment captured more than a few minutes ago. One with no posting is listed as `MISSING_WITH_US`, with the detail "captured but not posted".

**All waits and limits are settings:** status checks, expiry, webhook retry gaps, the age allowed for a callback, job intervals, rate limits and the per-bank limit. Tests use short ones. "Due" times are compared with the database clock.

**A worker never holds a transaction while calling someone.** It first takes a short **lease**, commits, then calls:

```sql
UPDATE payments.payment
   SET next_check_at = now() + interval '1 minute', check_count = check_count + 1
 WHERE id IN (SELECT id FROM payments.payment
               WHERE state IN ('CREATED','PROCESSING','REQUIRES_ACTION','UNKNOWN')
                 AND next_check_at <= now()
               ORDER BY next_check_at LIMIT 50 FOR UPDATE SKIP LOCKED)
RETURNING id, state;
```

If the worker dies, the lease runs out and another pass picks the row up.

## 8. Other paths

- **Callback:** verify signature and age (5 minutes), find the attempt, check that it belongs to the bank in the path, check amount and currency, move the state. A repeat changes nothing and returns `200`.
- **Rate limits:** secret-key calls per shop; checkout calls per order and per IP address.
- **Listeners:** each has its own Kafka consumer group and confirms a message only after its database commit.
- **Fee:** `fee = (amount * bps + 5000) / 10000`, `gst = (fee * 18 + 50) / 100`, shop gets `amount - fee - gst`. All in `long`.
- **Errors:** modules throw `DomainException(code)`; `ProblemHandler` turns the code into the HTTP status from the API contract.

## 9. Two changes made to the database design

Writing the classes showed two gaps. Both were approved, applied and tested on 14 December.

1. **Settlement cannot tell what is still unsettled** without reading another module's tables. So `settlement` records each captured payment and processed refund from events:
   ```sql
   -- in V3: settlement_item
   merchant_id   bigint NOT NULL,                                -- new
   settlement_id uuid REFERENCES settlement.settlement (id),     -- now empty until settled
   CREATE INDEX settlement_item_pending_idx ON settlement.settlement_item (merchant_id)
     WHERE settlement_id IS NULL;
   ```
   With pending items, the primary key alone no longer stops a payment being settled twice, so a trigger refuses any change to an item that is already in a settlement.
2. **Recovery must find the idempotency key of a crashed payment**, and there is no index for that:
   ```sql
   -- in V1
   CREATE INDEX idempotency_resource_idx ON payments.idempotency_key (resource_id);
   ```

## 10. Changed after the threat model and the test plan

The reasons are in [05-THREATS.md](05-THREATS.md), section 4, and [06-TEST-PLAN.md](06-TEST-PLAN.md), section 3. In the database, all tested on 14 December:

- `scope` is part of the idempotency key: `shop`, or the order id for a checkout token.
- `settlement_item.bank_confirmed_at`, and a check that refuses to settle an item without it.
- A role `paygate_app` for the app, which cannot delete or truncate anything, or change the ledger.

## 11. Check yourself

Without looking: how many commits does a successful card payment use, and why can the bank call not be inside one?
