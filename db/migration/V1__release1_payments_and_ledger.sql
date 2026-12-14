-- Release 1: orders, payments, bank attempts, idempotency, outbox, ledger.
-- One schema per module (ADR-001, ADR-002). No foreign keys between schemas.

CREATE SCHEMA api;
CREATE SCHEMA payments;
CREATE SCHEMA provider;
CREATE SCHEMA ledger;

-- api ------------------------------------------------------------------------

CREATE TABLE api.merchant (
  id              bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name            text        NOT NULL,
  secret_key_hash text        NOT NULL UNIQUE,          -- SHA-256 of a long random key
  fee_bps         integer     NOT NULL DEFAULT 200      -- 200 = 2%
                              CHECK (fee_bps BETWEEN 0 AND 1000),
  created_at      timestamptz NOT NULL DEFAULT now()
);

-- payments -------------------------------------------------------------------

CREATE TABLE payments.payment_order (
  id              uuid        PRIMARY KEY,
  merchant_id     bigint      NOT NULL,
  receipt         text        NOT NULL CHECK (length(receipt) BETWEEN 1 AND 40),
  amount_minor    bigint      NOT NULL CHECK (amount_minor BETWEEN 100 AND 10000000),
  currency        char(3)     NOT NULL CHECK (currency = 'INR'),
  paid_payment_id uuid,                                 -- set once
  created_at      timestamptz NOT NULL DEFAULT now(),
  UNIQUE (merchant_id, receipt)
);

CREATE TABLE payments.payment (
  id             uuid        PRIMARY KEY,
  order_id       uuid        NOT NULL REFERENCES payments.payment_order (id),
  merchant_id    bigint      NOT NULL,
  amount_minor   bigint      NOT NULL CHECK (amount_minor > 0),
  currency       char(3)     NOT NULL CHECK (currency = 'INR'),
  method         text        NOT NULL CHECK (method IN ('card', 'upi')),
  state          text        NOT NULL CHECK (state IN
                   ('CREATED', 'PROCESSING', 'REQUIRES_ACTION', 'UNKNOWN',
                    'CAPTURED', 'FAILED', 'EXPIRED')),
  failure_reason text,
  refunded_minor bigint      NOT NULL DEFAULT 0,
  review_reason  text,                                  -- set when a person must look
  check_count    integer     NOT NULL DEFAULT 0,
  next_check_at  timestamptz,                           -- status checks and recovery
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  CHECK (refunded_minor BETWEEN 0 AND amount_minor),
  CHECK (refunded_minor = 0 OR state = 'CAPTURED')
);

CREATE INDEX payment_order_id_idx ON payments.payment (order_id);
CREATE INDEX payment_due_check_idx ON payments.payment (next_check_at)
  WHERE state IN ('CREATED', 'PROCESSING', 'REQUIRES_ACTION', 'UNKNOWN');
CREATE INDEX payment_review_idx ON payments.payment (created_at)
  WHERE review_reason IS NOT NULL;

CREATE TABLE payments.idempotency_key (
  merchant_id   bigint      NOT NULL,
  -- 'shop' for calls with the secret key, the order id for calls with a checkout
  -- token, so that a shopper cannot take a key that the shop or another order uses.
  scope         text        NOT NULL,
  idem_key      text        NOT NULL CHECK (length(idem_key) BETWEEN 1 AND 64),
  request_hash  text        NOT NULL,
  status        text        NOT NULL CHECK (status IN ('IN_PROGRESS', 'DONE')),
  resource_id   uuid,                                   -- the payment or refund it made
  response_code integer,
  response_body jsonb,
  created_at    timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (merchant_id, scope, idem_key),
  CHECK (status = 'IN_PROGRESS' OR (response_code IS NOT NULL AND response_body IS NOT NULL))
);

-- Recovery finds the key of a crashed payment by what it made.
CREATE INDEX idempotency_resource_idx ON payments.idempotency_key (resource_id);

CREATE TABLE payments.outbox (
  id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  event_id     uuid        NOT NULL UNIQUE,
  aggregate_id uuid        NOT NULL,                    -- always the payment id
  type         text        NOT NULL,
  payload      jsonb       NOT NULL,
  created_at   timestamptz NOT NULL DEFAULT now(),
  published_at timestamptz
);

CREATE INDEX outbox_unsent_idx ON payments.outbox (id) WHERE published_at IS NULL;

-- provider -------------------------------------------------------------------

CREATE TABLE provider.payment_attempt (
  id         uuid        PRIMARY KEY,                   -- our reference, sent to the bank
  payment_id uuid        NOT NULL,                      -- another module's table: no foreign key
  bank       text        NOT NULL CHECK (bank IN ('a', 'b')),
  bank_ref   text,
  outcome    text        NOT NULL DEFAULT 'SENT' CHECK (outcome IN
               ('SENT', 'PENDING', 'APPROVED', 'DECLINED', 'UNKNOWN', 'NOT_SENT')),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (bank, bank_ref)
);

CREATE INDEX attempt_payment_idx ON provider.payment_attempt (payment_id);

-- At most one attempt per payment may have reached a bank (ADR-005).
CREATE UNIQUE INDEX one_sent_attempt_per_payment
  ON provider.payment_attempt (payment_id) WHERE outcome <> 'NOT_SENT';

-- ledger ---------------------------------------------------------------------

CREATE TABLE ledger.ledger_txn (
  id         uuid        PRIMARY KEY,
  event_ref  text        NOT NULL UNIQUE,               -- stops double posting
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ledger.ledger_entry (
  id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  txn_id       uuid   NOT NULL REFERENCES ledger.ledger_txn (id),
  account      text   NOT NULL,       -- bank_receivable, merchant:7, fee_income, gst_payable
  amount_minor bigint NOT NULL CHECK (amount_minor <> 0)   -- debit +, credit -
);

CREATE INDEX ledger_entry_txn_idx ON ledger.ledger_entry (txn_id);
CREATE INDEX ledger_entry_account_idx ON ledger.ledger_entry (account, id);

-- Checked at commit, after all the lines of a transaction are in.
CREATE FUNCTION ledger.assert_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (SELECT sum(amount_minor) FROM ledger.ledger_entry WHERE txn_id = NEW.txn_id) <> 0 THEN
    RAISE EXCEPTION 'ledger transaction % does not balance', NEW.txn_id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER ledger_entry_balanced
  AFTER INSERT ON ledger.ledger_entry
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW EXECUTE FUNCTION ledger.assert_balanced();

CREATE FUNCTION ledger.refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'ledger rows are never changed or deleted'
    USING ERRCODE = 'restrict_violation';
END $$;

CREATE TRIGGER ledger_txn_is_final BEFORE UPDATE OR DELETE ON ledger.ledger_txn
  FOR EACH ROW EXECUTE FUNCTION ledger.refuse_change();
CREATE TRIGGER ledger_entry_is_final BEFORE UPDATE OR DELETE ON ledger.ledger_entry
  FOR EACH ROW EXECUTE FUNCTION ledger.refuse_change();

-- the app's rights -----------------------------------------------------------

-- Migrations run as the owner of the tables. The app logs in as a member of this
-- role, which may never delete, truncate or alter anything. Triggers alone do not
-- stop TRUNCATE, and an owner can switch them off. No password is kept here.
DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'paygate_app') THEN
    CREATE ROLE paygate_app NOLOGIN;
  END IF;
END $$;

GRANT USAGE ON SCHEMA api, payments, provider, ledger TO paygate_app;
GRANT SELECT, INSERT         ON ALL TABLES IN SCHEMA api, ledger         TO paygate_app;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA payments, provider  TO paygate_app;
