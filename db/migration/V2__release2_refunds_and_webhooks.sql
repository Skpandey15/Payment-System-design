-- Release 2: refunds and webhooks.

CREATE SCHEMA webhooks;

ALTER TABLE api.merchant
  ADD COLUMN webhook_url        text,
  ADD COLUMN webhook_secret_enc bytea;   -- encrypted, not hashed: we need it to sign

CREATE TABLE payments.refund (
  id            uuid        PRIMARY KEY,
  payment_id    uuid        NOT NULL REFERENCES payments.payment (id),
  merchant_id   bigint      NOT NULL,
  amount_minor  bigint      NOT NULL CHECK (amount_minor >= 100),
  state         text        NOT NULL CHECK (state IN
                  ('CREATED', 'PROCESSING', 'UNKNOWN', 'PROCESSED', 'FAILED')),
  bank_ref      text,
  check_count   integer     NOT NULL DEFAULT 0,
  next_check_at timestamptz,
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX refund_payment_idx ON payments.refund (payment_id);
CREATE INDEX refund_open_idx ON payments.refund (next_check_at)
  WHERE state IN ('CREATED', 'PROCESSING', 'UNKNOWN');

CREATE TABLE webhooks.webhook_delivery (
  id              bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  merchant_id     bigint      NOT NULL,
  event_id        uuid        NOT NULL,
  payload         jsonb       NOT NULL,
  status          text        NOT NULL DEFAULT 'PENDING'
                              CHECK (status IN ('PENDING', 'DELIVERED', 'PARKED')),
  attempts        integer     NOT NULL DEFAULT 0,
  next_attempt_at timestamptz NOT NULL DEFAULT now(),
  last_error      text,
  created_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (merchant_id, event_id)
);

CREATE INDEX webhook_due_idx ON webhooks.webhook_delivery (next_attempt_at)
  WHERE status = 'PENDING';

GRANT USAGE ON SCHEMA webhooks TO paygate_app;
GRANT SELECT, INSERT, UPDATE ON payments.refund, webhooks.webhook_delivery TO paygate_app;
