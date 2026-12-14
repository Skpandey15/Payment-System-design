# Step 1: Requirements (approved 14 December 2026)

## 1. Purpose

A mini payment gateway, like a very small Razorpay, that runs on one laptop. A shop creates an order, a customer pays, the money is recorded, and the shop is told and later paid.

## 2. Actors

| Actor | What they do |
|---|---|
| Merchant (shop) | Its server calls our API with a secret key |
| Customer | Pays on a simple checkout page |
| Operator (you) | Looks at payments, ledger and mismatches |
| Fake bank | A simulator we build. It can succeed, decline, time out, or send late or duplicate callbacks |

## 3. What it must do

Each release works on its own.

### Release 1: take a payment

| ID | Requirement | Done when |
|---|---|---|
| FR-1 | Merchant creates an order | The same receipt twice gives one order |
| FR-2 | Customer pays an order | The same idempotency key twice charges once |
| FR-3 | Merchant reads payment status | It matches what the database holds |
| FR-4 | Bank callback updates the payment | A duplicate or badly signed callback changes nothing |
| FR-5 | A timeout is resolved by a status check | The payment ends captured or failed, with no second charge |
| FR-6 | Ledger records each captured payment | Debits equal credits, posted once per payment |
| FR-12 | New payments avoid a failing bank (added with the design) | With bank A failing, new payments go to bank B |

### Release 2: tell the shop, give money back

| ID | Requirement | Done when |
|---|---|---|
| FR-7 | Full or partial refund | Refunds never exceed the payment, even when requested at the same time |
| FR-8 | Signed webhooks with retries | The shop's server is down, comes back, and still gets the event |

### Release 3: pay the shops

| ID | Requirement | Done when |
|---|---|---|
| FR-9 | Daily settlement | Running it twice pays once |
| FR-10 | Reconcile with the bank's file | Every mismatch we plant is reported |

### Release 4 (optional): AI

| ID | Requirement | Done when |
|---|---|---|
| FR-11 | An LLM suggests the likely cause of a mismatch; a person decides | It is scored on a fixed set of labelled cases, and the app works with AI switched off |

## 4. How well it must do it

| Area | Target on a laptop | Proven by |
|---|---|---|
| Correctness | 50 identical requests at once make one charge | Test |
| | The ledger sums to zero after every test | Test |
| | No event is lost when Kafka stops mid-run | Failure drill |
| | A payment survives an app restart during the bank call | Failure drill |
| Speed | p99 under 500 ms at 100 requests a second, not counting the fake bank's delay | Load test |
| Security | API keys stored hashed; webhooks and callbacks signed; no card numbers anywhere | Review |
| Operation | Starts with one command; every log line about a payment carries its id | Check |
| Quality | Tests run on every change | CI |

The figures in the design document (1,200 a second, 99.95% availability) are targets for a production system. A laptop cannot prove them.

## 5. Out of scope

Real banks, UPI or card networks; real card data (PCI); merchant KYC; recurring payments; disputes; more than one region; a polished user interface; real money.

## 6. Assumptions and constraints

- Proposed stack: Java (compiled for 25), Spring Boot, PostgreSQL, Kafka, Docker. Each choice will be an ADR in step 3.
- Rupees only, stored as whole paise.
- Capture is automatic. A separate authorise-then-capture step is left out.
- This laptop today: JDK 27 installed; Docker and Colima installed but the engine is not running; `docker compose` does not work yet; Maven and Gradle are not installed.

## 7. Decisions for you

| Question | My default |
|---|---|
| Build release 4 (AI)? | Yes, but last, and only after releases 1 to 3 work |
| Payment methods | UPI (simulated) and a test card token |
| Stack | As proposed above |
