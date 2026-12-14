# ADR-007: Plain SQL with JdbcClient, not JPA

**Status:** Accepted (14 December 2026)

## Context
Correctness depends on exact statements: conditional updates, `ON CONFLICT`, row locks.

## Options
| Option | Gain | Cost |
|---|---|---|
| A. JPA with Hibernate | Less code for simple records | Hides when and what SQL runs |
| **B. Spring `JdbcClient`** | Every statement is visible | Mapping is written by hand |
| C. jOOQ | SQL checked by the compiler | Adds code generation |

## Decision
B.

## Consequences
- A reviewer can see which line protects which rule.
- More mapping code, which tests must cover.
