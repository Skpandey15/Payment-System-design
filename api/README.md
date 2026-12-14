# Step 5: API contract (approved 14 December 2026)

Full contract: [openapi.yaml](openapi.yaml) (our gateway) and [bank.openapi.yaml](bank.openapi.yaml) (the simulator: fake banks and demo shop).

## Who calls what

| Call | Caller | Proves itself with | Release |
|---|---|---|---|
| `POST /v1/orders`, `GET /v1/orders/{id}` | Shop's server | Secret key | 1 |
| `POST /v1/payments`, `GET /v1/payments/{id}` | Checkout page or shop | Checkout token or secret key | 1 |
| `POST /v1/callbacks/{bank}` | Fake bank | Signature | 1 |
| `GET /admin/v1/...` | You | Admin key | 1 |
| Refunds, webhooks to the shop | Shop, gateway | Secret key, signature | 2 |
| Settlements and reconciliation | Shop, you | Secret key, admin key | 3 |

## One payment

Get `SECRET_KEY` from `scripts/create-shop.sh "Demo shop"` while `./run.sh` is up. Only the order calls work so far.

```bash
# 1. The shop creates an order
curl -X POST localhost:8180/v1/orders \
  -H "Authorization: Bearer $SECRET_KEY" -H "Content-Type: application/json" \
  -d '{"amountMinor":100000,"currency":"INR","receipt":"cart-981"}'

# 2. The checkout page pays it
curl -X POST localhost:8180/v1/payments \
  -H "X-Checkout-Token: $CHECKOUT_TOKEN" -H "Idempotency-Key: 7f3c" \
  -H "Content-Type: application/json" \
  -d '{"orderId":"ord_1","method":{"type":"card","token":"tok_ok"}}'
```

## Errors

One shape for all errors (`application/problem+json`, RFC 9457) with a stable `code`.

| HTTP | code | Meaning |
|---|---|---|
| 400 | `invalid_request` | Bad input |
| 401 | `unauthorized` | Wrong or missing key or signature |
| 404 | `not_found` | Missing, or another shop's |
| 409 | `request_in_progress` | Same key still running |
| 409 | `order_already_paid` | Nothing left to pay |
| 422 | `idempotency_key_reused` | Same key, different request |
| 422 | `receipt_conflict` | Same receipt, different amount or currency |
| 422 | `refund_exceeds_payment` | Too much refund |
| 422 | `callback_mismatch` | Callback amount or reference does not match |
| 429 | `rate_limited` | Slow down; see `Retry-After` |

## What the shop sees

| State inside | Status in the API |
|---|---|
| `CREATED`, `PROCESSING`, `UNKNOWN` | `PENDING` |
| `REQUIRES_ACTION`, `CAPTURED`, `FAILED`, `EXPIRED` | The same name |

The shop does not need to know **why** a payment is pending.

## Three choices to check

1. **A checkout token instead of a public key.** The production design document used a public key. A token works for one order only, so a leaked one exposes much less. It is computed from the order id with a server secret, so it needs no storage.
2. **A declined card returns `201`, not an error.** The request worked; the payment did not. Read `status`.
3. **A repeated `Idempotency-Key` returns the first response**, even if the payment has moved on since. Use `GET` for the latest state. With a checkout token, a key is unique within its order, so a shopper cannot take a key the shop uses.
