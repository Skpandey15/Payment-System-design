-- Release 3: settlement and reconciliation.

CREATE SCHEMA settlement;

ALTER TABLE api.merchant ADD COLUMN bank_account text;

CREATE TABLE settlement.settlement (
  id            uuid        PRIMARY KEY,      -- also the payout reference sent to the bank
  merchant_id   bigint      NOT NULL,
  period_end    date        NOT NULL,
  gross_minor   bigint      NOT NULL CHECK (gross_minor >= 0),
  refunds_minor bigint      NOT NULL CHECK (refunds_minor >= 0),
  fee_minor     bigint      NOT NULL CHECK (fee_minor >= 0),
  gst_minor     bigint      NOT NULL CHECK (gst_minor >= 0),
  net_minor     bigint      NOT NULL CHECK (net_minor > 0),
  status        text        NOT NULL CHECK (status IN ('PENDING', 'PAID', 'FAILED')),
  created_at    timestamptz NOT NULL DEFAULT now(),
  UNIQUE (merchant_id, period_end),
  CHECK (net_minor = gross_minor - refunds_minor - fee_minor - gst_minor)
);

-- Every captured payment and processed refund, recorded from events.
CREATE TABLE settlement.settlement_item (
  item_type     text   NOT NULL CHECK (item_type IN ('PAYMENT', 'REFUND')),
  item_id       uuid   NOT NULL,
  merchant_id   bigint NOT NULL,
  settlement_id uuid   REFERENCES settlement.settlement (id),   -- empty until settled
  amount_minor  bigint NOT NULL CHECK (amount_minor > 0),
  bank_confirmed_at timestamptz,             -- set when found in the bank's file
  PRIMARY KEY (item_type, item_id),          -- each is recorded once
  CHECK (settlement_id IS NULL OR bank_confirmed_at IS NOT NULL)   -- check, then pay
);

CREATE INDEX settlement_item_settlement_idx ON settlement.settlement_item (settlement_id);
CREATE INDEX settlement_item_pending_idx ON settlement.settlement_item (merchant_id)
  WHERE settlement_id IS NULL;

-- An item goes into a settlement once and stays there.
CREATE FUNCTION settlement.refuse_resettle() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% % is already in a settlement', OLD.item_type, OLD.item_id
    USING ERRCODE = 'restrict_violation';
END $$;

CREATE TRIGGER settlement_item_settled_once BEFORE UPDATE OR DELETE ON settlement.settlement_item
  FOR EACH ROW WHEN (OLD.settlement_id IS NOT NULL)
  EXECUTE FUNCTION settlement.refuse_resettle();

CREATE TABLE settlement.recon_exception (
  id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  source     text        NOT NULL,            -- which statement, for example bank a, one day
  reference  text        NOT NULL,
  kind       text        NOT NULL CHECK (kind IN
               ('MISSING_WITH_US', 'MISSING_AT_BANK', 'AMOUNT_DIFFERS')),
  detail     text        NOT NULL,
  status     text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (source, reference, kind)            -- running it again adds nothing
);

GRANT USAGE ON SCHEMA settlement TO paygate_app;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA settlement TO paygate_app;
