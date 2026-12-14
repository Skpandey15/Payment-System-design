# ADR-006: Bank calls are blocking calls on virtual threads

**Status:** Accepted (14 December 2026)

## Context
About 200 calls wait on the bank normally, and 1,000 when it hangs.

## Options
| Option | Gain | Cost |
|---|---|---|
| A. A pool of platform threads | Familiar | The pool fills when the bank is slow |
| B. Reactive (WebFlux) | Handles many waits | Harder to read and debug |
| **C. Virtual threads with a blocking client** | Simple code that handles many waits | Limits must be added on purpose |

## Decision
C, with:
- a connect timeout and a 10 second response timeout,
- a limit on calls in flight for each provider,
- a circuit breaker (Resilience4j),
- no database transaction open during the call.

## Consequences
- Virtual threads do not limit themselves, so the per-provider limit is essential.
- From JDK 24, `synchronized` no longer pins a virtual thread, so Java 25 avoids that old trap.
