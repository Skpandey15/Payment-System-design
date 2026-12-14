# Step 6: Database design (approved 14 December 2026)

| File | What it holds |
|---|---|
| [V1](migration/V1__release1_payments_and_ledger.sql) | Release 1: orders, payments, attempts, keys, outbox, ledger |
| [V2](migration/V2__release2_refunds_and_webhooks.sql) | Release 2: refunds, webhooks |
| [V3](migration/V3__release3_settlement.sql) | Release 3: settlement, reconciliation |
| [rules.sql](test/rules.sql) | One check for each rule below |

## Tested

Run on PostgreSQL 18.7 on 14 December 2026: all three migrations applied (13 tables), all 30 checks passed, an unbalanced ledger transaction was refused at a real `COMMIT`, and the statements below and the lease query in the low-level design are valid against this schema. A real login as a member of `paygate_app` could read, and was refused `TRUNCATE` and `DELETE`. Not tested: load, concurrency, or running through Flyway.

To run the checks again, with a PostgreSQL container named `pg` and the three migrations applied:

```bash
docker exec -i pg psql -U postgres -v ON_ERROR_STOP=1 -q < test/rules.sql
```

## The tables

```text
api          merchant
payments     payment_order  1 --- *  payment  1 --- *  refund
             idempotency_key        outbox
provider     payment_attempt
ledger       ledger_txn     1 --- *  ledger_entry
webhooks     webhook_delivery
settlement   settlement     1 --- *  settlement_item        recon_exception
```

## Which rule stops which bug

| Bug | Rule in the database |
|---|---|
| Two orders for one cart | Unique `(merchant_id, receipt)` |
| One request charged twice | Primary key `(merchant_id, scope, idem_key)` |
| A shopper takes a key the shop uses | `scope` is part of that key: `shop`, or an order id |
| Unknown payment sent to the other bank | Only one attempt per payment that is not `NOT_SENT` |
| Refunds larger than the payment | `refunded_minor` between 0 and `amount_minor` |
| Refund on a payment that never succeeded | Refunded amount only when `CAPTURED` |
| Same event posted twice | Unique `event_ref` |
| Money appears or disappears | Lines of a transaction must sum to zero at commit |
| History rewritten | Ledger rows refuse update and delete |
| Payment settled twice | Primary key `(item_type, item_id)`, and a settled item cannot be changed |
| Shop paid twice for a day | Unique `(merchant_id, period_end)` |
| Shop paid before the bank confirms | An item cannot be settled without `bank_confirmed_at` |
| The app wipes or rewrites the ledger | Its database user cannot delete or truncate, and can only read and add ledger rows |

## Four statements the code depends on

```sql
-- 1. Claim a key: one row means it is yours
INSERT INTO payments.idempotency_key (merchant_id, scope, idem_key, request_hash, status)
VALUES (?, ?, ?, ?, 'IN_PROGRESS') ON CONFLICT DO NOTHING;

-- 2. Move a payment: no row means someone else moved it
UPDATE payments.payment SET state = ?, updated_at = now()
 WHERE id = ? AND state = ?;

-- 3. Reserve a refund: no row means not allowed
UPDATE payments.payment SET refunded_minor = refunded_minor + ?
 WHERE id = ? AND state = 'CAPTURED' AND refunded_minor + ? <= amount_minor;

-- 4. Relay: take unsent events
SELECT * FROM payments.outbox WHERE published_at IS NULL
 ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED;
```

## Two database users

| User | Used by | May |
|---|---|---|
| Owner of the tables | Flyway, when migrating | Everything |
| A member of `paygate_app` | The running app | Read and add; update only where the app needs it; never delete or truncate |

The migrations create the role `paygate_app`, which cannot log in. [init/01-app-user.sh](init/01-app-user.sh) creates the app's login, `paygate_service`, as a member of it, with a password that stays out of Git. A new table needs its own `GRANT`, or the app is refused.

## Indexes

Background jobs look only for unfinished rows, so their indexes are **partial**: they hold just those rows and stay small as history grows. There is no index only for the operator views; every index slows writes.

## Choices to check

1. **No foreign keys between schemas.** A module can move to its own database later. The application must keep those references correct.
2. **The database checks that the ledger balances**, at commit. It costs a little on every posting. Lines of zero are not allowed, so the code leaves out a fee or GST that rounds to nothing.
3. **Ids are time-ordered UUIDs (version 7), made by the application.** New rows land near each other in the index, unlike random UUIDs.
4. **No settlement when refunds exceed sales.** Those items wait for the next run.
