# ADR-005: An unknown bank result is checked, never sent elsewhere

**Status:** Accepted (14 December 2026)

## Context
When the bank does not answer in time, the money may or may not have moved.

## Options
| Option | Gain | Cost |
|---|---|---|
| A. Mark it failed | Simple | The customer may have paid |
| B. Retry with another provider | Higher success rate | The customer may pay twice |
| **C. Mark `UNKNOWN` and check the status** | No double charge from our routing | The customer waits |

## Decision
C. Switch provider only when the request was never sent. Reconciliation is the last safety net.

## Consequences
- A status poller is needed.
- The shop must handle "pending".
