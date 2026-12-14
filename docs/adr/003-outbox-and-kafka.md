# ADR-003: Events go through an outbox to Kafka

**Status:** Accepted (14 December 2026)

## Context
After a capture, the ledger and the shop must hear about it, with nothing lost. We expect 100 to 300 events a second, so Kafka is **not needed for speed**.

## Options
| Option | Gain | Cost |
|---|---|---|
| A. Post the ledger in the payment's own transaction; poll a table for webhooks | Simplest, and the ledger is never behind | Does not show the production design |
| B. Outbox table read inside the app, no Kafka | Few moving parts | Each new reader needs its own bookkeeping |
| **C. Outbox, relay, Kafka; ledger and webhooks consume** | Matches the production design | Another container, repeats to handle |

## Decision
C, because this project exists to learn the production design and to prove "no event lost when Kafka stops". **For a real product of this size, A would be the better choice.** Say so in an interview.

## Consequences
- Payments continue while Kafka is down.
- The ledger is a moment behind the payment.
- Delivery is at least once, so every consumer ignores repeats.
- With one app instance and one relay, using `payment_id` as the key keeps each payment's events in order.

## Revisit when
We run several app instances. The relay must then be split by payment.
