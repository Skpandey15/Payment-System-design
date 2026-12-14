# ADR-004: The database prevents double charges

**Status:** Accepted (14 December 2026)

## Context
Retries, double clicks, repeated callbacks and two refunds at once.

## Options
| Option | Gain | Cost |
|---|---|---|
| **A. Unique keys and conditional updates** | Holds across restarts and instances | Code must handle the rejections |
| B. Redis lock | Stops duplicates early | A lock can expire while work is still running |
| C. Locks inside the application | Easy to write | Protects one process only |

## Decision
A.
- Unique (`merchant_id`, `scope`, `idem_key`) for payment requests. `scope` was added after the threat model (14 December), so a shopper cannot take a shop's key.
- Unique (`merchant_id`, `receipt`) for orders.
- State changes only with `WHERE state = <expected>`.
- Refunds reserve the amount with one conditional update.

## Consequences
- No extra system to run.
- Every duplicate reaches the database.
