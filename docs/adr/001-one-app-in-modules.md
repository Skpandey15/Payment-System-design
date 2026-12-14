# ADR-001: One application in modules, plus a separate fake bank

**Status:** Accepted (14 December 2026)

## Context
One developer, one laptop, 100 payments a second. The system design draws separate services.

## Options
| Option | Gain | Cost |
|---|---|---|
| A. Microservices as drawn | Parts scale and deploy alone | Many processes and much setup that teaches little here |
| **B. One Spring Boot app with modules** | Simple to run and debug | Boundaries must be enforced |
| C. One app, no module rules | Quickest start | Becomes a tangle |

## Decision
B. Modules: `api`, `payments`, `provider`, `ledger`, `webhooks`, `settlement`. Each owns its tables. They talk through interfaces or events, and a test fails the build if one reaches inside another. The fake bank is a **separate process**, so timeouts and lost callbacks are real network failures.

## Consequences
- One command starts the app, and a module can be split out later (the ledger first).
- One crash stops everything, and parts cannot scale separately.
- No Redis. Rate limits live in memory, so they apply per instance.

## Revisit when
A second team appears, or one part must scale or deploy on its own.
