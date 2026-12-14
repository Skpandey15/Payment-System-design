# Payment gateway app

A small payment gateway for learning, like a very small Razorpay. Fake banks, no real money, no card numbers.

## Read what the task touches before changing it

| For | Read |
|---|---|
| What to build, and "done when" | `docs/01-REQUIREMENTS.md` |
| Components and failure cases | `docs/03-DESIGN.md` |
| Modules, classes, commit order, jobs | `docs/04-LLD.md` |
| Contracts | `api/openapi.yaml`, `api/bank.openapi.yaml` |
| Tables and database rules | `db/README.md`, `db/migration/` |
| Attacks and their fixes | `docs/05-THREATS.md` |
| Tests | `docs/06-TEST-PLAN.md` |
| Why a decision was made | `docs/adr/` |
| What to build next | `docs/07-PLAN.md` (step 11) |

## Stack and layout

Java compiled with `--release 25`, Spring Boot 4.2, Maven wrapper, PostgreSQL through `JdbcClient` (no JPA), Flyway, Kafka, Resilience4j, Testcontainers, ArchUnit. No Redis. No Lombok.

- `gateway/`: `com.paygate.` + `api`, `payments`, `provider`, `ledger`, `webhooks`, `settlement`, `shared`
- `simulator/`: fake banks and demo shop. It shares no code with the gateway.
- A module's top package is public; everything under `internal` is private.

## Commands

```bash
./run.sh                 # creates secrets if missing, starts everything
./mvnw verify            # every test that runs on each change (Docker must be up)
./mvnw -pl gateway -am verify -Dit.test=DbUserIT -Dfailsafe.failIfNoSpecifiedTests=false
./scripts/check-ports.sh # while run.sh is up: nothing reachable from the network
./scripts/create-shop.sh "Demo shop"   # while run.sh is up: a shop and its key, shown once
docker-compose down      # stop PostgreSQL and Kafka; add -v to delete the data
```

Ports: gateway 8180, simulator 8190, PostgreSQL 15432, Kafka 29092. The usual ports are taken by another project on this Mac. Use `docker-compose` with a hyphen.

## Rules that protect money

If a task seems to need one of these broken, stop and ask.

1. Money is a `long` number of paise. Never `float` or `double`.
2. No database transaction is open while calling a bank or a shop.
3. A timeout or unclear reply is `UNKNOWN`, never `FAILED`.
4. Try another bank only when nothing was sent.
5. Change state with `WHERE state = <expected>` and check the row count.
6. Claim the idempotency key before checking the order.
7. One method settles a payment: it finishes the key, adds the outbox row and marks the order paid, in one commit (LLD section 6).
8. Events leave only through the outbox. Every listener ignores repeats.
9. Ledger lines sum to zero and are never changed or deleted.
10. Compare with the bank's file before paying a shop.

## Rules that keep it safe

- A module uses only its own tables. No SQL or foreign keys across schemas.
- SQL uses parameters. No string building.
- The API contract decides names, status codes and error codes. Add nothing that is not in it without asking.
- Callbacks: check the signature on the raw bytes in constant time, then age (5 minutes), bank and amount.
- Never log keys, tokens, signatures, UPI ids or account numbers. Every log line about a payment has its id.
- No secrets in the repository, and no default secrets.
- Every port listens on `127.0.0.1`. The app logs in as a member of `paygate_app`, never as the owner.
- Waits and limits are settings, not constants in code.

## Code

- Records for data. Sealed interfaces for results, with no `default` branch in a `switch` over them, so the compiler catches a new case.
- Constructor injection only.
- Name tests as in the test plan: `*Test` for unit, `*IT` for integration.

## How to work

- One slice at a time. Say the plan before writing code.
- The approved documents are the design. If the code must differ, stop, say why and ask; then change the document in the same change.
- Write the test first and show it failing. Then make it pass and show that.
- Tests use a real PostgreSQL, never an in-memory one.
- Never delete, skip or weaken a test to get a pass. Report failures with their output.
- Done means: all tests pass, none skipped; the ledger sums to zero, each captured payment has one posting and no payment reached two banks.
- Ask before adding a library, downloading anything or installing a tool.

## After each slice

The owner is learning. Explain in plain English, briefly: what was built, what would break without it, and one question to check understanding.

## Never

- Commit or push unless asked.
- Use real keys or card data, or call a real bank.
- Edit a migration that has run on a database we keep. Add a new file, with its own `GRANT`.
- Stop, remove or change containers, images or volumes that this project did not create. Starting Colima also starts the owner's other containers, so ask first.
