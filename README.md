# Payment system design

This repository holds two things. They are sized very differently, so do not mix their numbers.

| | Design write-up | Payment gateway app |
|---|---|---|
| Where | `design-study/` | Everything else |
| What it is | A paper design of a gateway like Razorpay or Stripe | A small gateway for one laptop, with fake banks |
| Size | 10 million payments a day, about 1,200 a second at peak | About 100 payments a second (a target, not yet measured) |
| Methods | Cards, UPI, netbanking | Cards (test tokens) and UPI |
| State | Written | Designed; skeleton and orders are built |

Neither is how Razorpay or Stripe are actually built. There is no real money and there are no card numbers.

## Design write-up

- [The full design](design-study/PAYMENT_GATEWAY_DESIGN.md), also as a [25-page PDF](design-study/PAYMENT_SYSTEM_DESIGN_COMPLETE.pdf)
- Diagrams: [high level](design-study/PAYMENT_HLD.pdf) and [low level](design-study/PAYMENT_LLD.pdf)
- The core classes in one Java file (Java 25 or later): `java design-study/code/PaymentLld.java`

## Payment gateway app

**Built so far:** the two Spring Boot apps (`gateway` and `simulator`), the database tables and their rules, and orders: a shop with a secret key creates an order and reads it back, and the same receipt sent twice gives one order. **It takes no payments yet.**

You need Java 25 or later, Docker with the `docker-compose` command, and `openssl`. The first run downloads Maven, libraries and container images.

```bash
./run.sh          # makes local secrets, then starts PostgreSQL, Kafka and both apps
./mvnw verify     # runs the tests; Docker must be running
./scripts/create-shop.sh "Demo shop"   # while run.sh is up: prints a secret key, once
```

The apps and containers listen on `127.0.0.1` only: gateway 8180, simulator 8190, PostgreSQL 15432, Kafka 29092.

### Read in this order

1. [Requirements](docs/01-REQUIREMENTS.md) and [estimation](docs/02-ESTIMATION.md)
2. [System design](docs/03-DESIGN.md) and [low-level design](docs/04-LLD.md)
3. [Decisions and their reasons](docs/adr/README.md)
4. [API](api/README.md) and [database](db/README.md)
5. [Threats](docs/05-THREATS.md) and [test plan](docs/06-TEST-PLAN.md)
6. [Plan: what gets built next](docs/07-PLAN.md)
