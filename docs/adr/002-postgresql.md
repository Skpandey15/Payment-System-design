# ADR-002: PostgreSQL is the source of truth

**Status:** Accepted (14 December 2026)

## Context
Money records need transactions across several rows, and rules that cannot be bypassed.

## Options
| Option | Gain | Cost |
|---|---|---|
| **A. PostgreSQL** | Transactions, unique and check constraints, `FOR UPDATE SKIP LOCKED` | Sharding would be our job |
| B. MySQL | Also transactional and widely used | No clear gain for this app |
| C. DynamoDB or Cassandra | Scales writes easily | Multi-row rules move into application code |

## Decision
A. One database, one schema per module.

## Consequences
- The database can enforce "no duplicate" rules for us.
- About 650 commits a second inside a virtual machine must be measured, not assumed.

## Revisit when
Peak writes no longer fit on one server.
