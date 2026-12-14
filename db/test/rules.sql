-- Proves that each database rule rejects the bug it is meant to stop.
-- Run after the migrations, with:  psql -v ON_ERROR_STOP=1 -f rules.sql
-- Everything is rolled back at the end.
BEGIN;

CREATE FUNCTION pg_temp.must_fail(rule text, statement text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  BEGIN
    EXECUTE statement;
  EXCEPTION WHEN integrity_constraint_violation THEN
    RAISE NOTICE 'PASS  %', rule;
    RETURN;
  END;
  RAISE EXCEPTION 'FAIL  % (the statement was accepted)', rule;
END $$;

CREATE FUNCTION pg_temp.must_pass(rule text, statement text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  EXECUTE statement;
  RAISE NOTICE 'PASS  %', rule;
END $$;

-- Like must_fail, but for a right the user does not have.
CREATE FUNCTION pg_temp.must_deny(rule text, statement text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  BEGIN
    EXECUTE statement;
  EXCEPTION WHEN insufficient_privilege THEN
    RAISE NOTICE 'PASS  %', rule;
    RETURN;
  END;
  RAISE EXCEPTION 'FAIL  % (the statement was accepted)', rule;
END $$;

INSERT INTO payments.payment_order (id, merchant_id, receipt, amount_minor, currency)
VALUES ('00000000-0000-0000-0000-000000000001', 101, 'cart-981', 100000, 'INR');

INSERT INTO payments.payment (id, order_id, merchant_id, amount_minor, currency, method, state)
VALUES ('00000000-0000-0000-0000-0000000000a1', '00000000-0000-0000-0000-000000000001',
        101, 100000, 'INR', 'card', 'CAPTURED'),
       ('00000000-0000-0000-0000-0000000000a2', '00000000-0000-0000-0000-000000000001',
        101, 100000, 'INR', 'card', 'UNKNOWN');

INSERT INTO payments.idempotency_key (merchant_id, scope, idem_key, request_hash, status)
VALUES (101, 'shop', 'k1', 'hash-1', 'IN_PROGRESS');

INSERT INTO provider.payment_attempt (id, payment_id, bank, outcome)
VALUES ('00000000-0000-0000-0000-0000000000b1', '00000000-0000-0000-0000-0000000000a2', 'a', 'UNKNOWN');

SELECT pg_temp.must_fail('same shop cannot reuse a receipt', $q$
  INSERT INTO payments.payment_order (id, merchant_id, receipt, amount_minor, currency)
  VALUES ('00000000-0000-0000-0000-000000000002', 101, 'cart-981', 100000, 'INR') $q$);

SELECT pg_temp.must_pass('another shop may use the same receipt', $q$
  INSERT INTO payments.payment_order (id, merchant_id, receipt, amount_minor, currency)
  VALUES ('00000000-0000-0000-0000-000000000003', 202, 'cart-981', 100000, 'INR') $q$);

SELECT pg_temp.must_fail('an order below 1 rupee is refused', $q$
  INSERT INTO payments.payment_order (id, merchant_id, receipt, amount_minor, currency)
  VALUES ('00000000-0000-0000-0000-000000000004', 101, 'cart-982', 99, 'INR') $q$);

SELECT pg_temp.must_fail('an idempotency key is used once', $q$
  INSERT INTO payments.idempotency_key (merchant_id, scope, idem_key, request_hash, status)
  VALUES (101, 'shop', 'k1', 'hash-2', 'IN_PROGRESS') $q$);

SELECT pg_temp.must_pass('a shopper using the same key does not take the shop''s', $q$
  INSERT INTO payments.idempotency_key (merchant_id, scope, idem_key, request_hash, status)
  VALUES (101, '00000000-0000-0000-0000-000000000001', 'k1', 'hash-3', 'IN_PROGRESS') $q$);

SELECT pg_temp.must_fail('a finished key must keep its response', $q$
  UPDATE payments.idempotency_key SET status = 'DONE'
   WHERE merchant_id = 101 AND scope = 'shop' AND idem_key = 'k1' $q$);

SELECT pg_temp.must_fail('a payment cannot have a made-up state', $q$
  UPDATE payments.payment SET state = 'PAID' WHERE id = '00000000-0000-0000-0000-0000000000a1' $q$);

SELECT pg_temp.must_fail('refunds cannot exceed the payment', $q$
  UPDATE payments.payment SET refunded_minor = 100001
   WHERE id = '00000000-0000-0000-0000-0000000000a1' $q$);

SELECT pg_temp.must_fail('only a captured payment can be refunded', $q$
  UPDATE payments.payment SET refunded_minor = 100
   WHERE id = '00000000-0000-0000-0000-0000000000a2' $q$);

SELECT pg_temp.must_fail('an unknown payment cannot be sent to the other bank', $q$
  INSERT INTO provider.payment_attempt (id, payment_id, bank)
  VALUES ('00000000-0000-0000-0000-0000000000b2', '00000000-0000-0000-0000-0000000000a2', 'b') $q$);

SELECT pg_temp.must_pass('if nothing was sent, the other bank may be tried', $q$
  UPDATE provider.payment_attempt SET outcome = 'NOT_SENT'
   WHERE id = '00000000-0000-0000-0000-0000000000b1';
  INSERT INTO provider.payment_attempt (id, payment_id, bank)
  VALUES ('00000000-0000-0000-0000-0000000000b3', '00000000-0000-0000-0000-0000000000a2', 'b') $q$);

SELECT pg_temp.must_pass('a balanced ledger transaction is accepted', $q$
  INSERT INTO ledger.ledger_txn (id, event_ref)
  VALUES ('00000000-0000-0000-0000-0000000000c1', 'captured-a1');
  INSERT INTO ledger.ledger_entry (txn_id, account, amount_minor) VALUES
    ('00000000-0000-0000-0000-0000000000c1', 'bank_receivable', 100000),
    ('00000000-0000-0000-0000-0000000000c1', 'merchant:101',    -97640),
    ('00000000-0000-0000-0000-0000000000c1', 'fee_income',       -2000),
    ('00000000-0000-0000-0000-0000000000c1', 'gst_payable',       -360);
  SET CONSTRAINTS ALL IMMEDIATE;
  SET CONSTRAINTS ALL DEFERRED $q$);

SELECT pg_temp.must_fail('an unbalanced ledger transaction is refused', $q$
  INSERT INTO ledger.ledger_txn (id, event_ref)
  VALUES ('00000000-0000-0000-0000-0000000000c2', 'captured-a2');
  INSERT INTO ledger.ledger_entry (txn_id, account, amount_minor) VALUES
    ('00000000-0000-0000-0000-0000000000c2', 'bank_receivable', 100000),
    ('00000000-0000-0000-0000-0000000000c2', 'merchant:101',    -90000);
  SET CONSTRAINTS ALL IMMEDIATE $q$);

SELECT pg_temp.must_fail('one event is posted once', $q$
  INSERT INTO ledger.ledger_txn (id, event_ref)
  VALUES ('00000000-0000-0000-0000-0000000000c3', 'captured-a1') $q$);

SELECT pg_temp.must_fail('a ledger line cannot be changed', $q$
  UPDATE ledger.ledger_entry SET amount_minor = 1 WHERE account = 'fee_income' $q$);

SELECT pg_temp.must_fail('a ledger line cannot be deleted', $q$
  DELETE FROM ledger.ledger_entry WHERE account = 'fee_income' $q$);

INSERT INTO settlement.settlement
  (id, merchant_id, period_end, gross_minor, refunds_minor, fee_minor, gst_minor, net_minor, status)
VALUES ('00000000-0000-0000-0000-0000000000d1', 101, DATE '2027-01-05', 100000, 0, 2000, 360, 97640, 'PENDING');

SELECT pg_temp.must_pass('an item can wait unsettled', $q$
  INSERT INTO settlement.settlement_item (item_type, item_id, merchant_id, amount_minor)
  VALUES ('PAYMENT', '00000000-0000-0000-0000-0000000000a1', 101, 100000) $q$);

SELECT pg_temp.must_fail('a payment is recorded for settlement once', $q$
  INSERT INTO settlement.settlement_item (item_type, item_id, merchant_id, amount_minor)
  VALUES ('PAYMENT', '00000000-0000-0000-0000-0000000000a1', 101, 100000) $q$);

SELECT pg_temp.must_fail('an item is not paid before the bank confirms it', $q$
  UPDATE settlement.settlement_item SET settlement_id = '00000000-0000-0000-0000-0000000000d1'
   WHERE item_id = '00000000-0000-0000-0000-0000000000a1' $q$);

SELECT pg_temp.must_pass('a confirmed item can be settled', $q$
  UPDATE settlement.settlement_item SET bank_confirmed_at = now()
   WHERE item_id = '00000000-0000-0000-0000-0000000000a1';
  UPDATE settlement.settlement_item SET settlement_id = '00000000-0000-0000-0000-0000000000d1'
   WHERE item_id = '00000000-0000-0000-0000-0000000000a1' $q$);

INSERT INTO settlement.settlement
  (id, merchant_id, period_end, gross_minor, refunds_minor, fee_minor, gst_minor, net_minor, status)
VALUES ('00000000-0000-0000-0000-0000000000d3', 101, DATE '2027-01-06', 100, 0, 0, 0, 100, 'PENDING');

SELECT pg_temp.must_fail('a settled item cannot move to another settlement', $q$
  UPDATE settlement.settlement_item SET settlement_id = '00000000-0000-0000-0000-0000000000d3'
   WHERE item_id = '00000000-0000-0000-0000-0000000000a1' $q$);

SELECT pg_temp.must_fail('a settled item cannot be removed', $q$
  DELETE FROM settlement.settlement_item WHERE item_id = '00000000-0000-0000-0000-0000000000a1' $q$);

SELECT pg_temp.must_fail('a shop is paid once for a period', $q$
  INSERT INTO settlement.settlement
    (id, merchant_id, period_end, gross_minor, refunds_minor, fee_minor, gst_minor, net_minor, status)
  VALUES ('00000000-0000-0000-0000-0000000000d2', 101, DATE '2027-01-05', 100, 0, 0, 0, 100, 'PENDING') $q$);

SELECT pg_temp.must_fail('settlement amounts must add up', $q$
  UPDATE settlement.settlement SET net_minor = 100000
   WHERE id = '00000000-0000-0000-0000-0000000000d1' $q$);

-- From here on we have only the app's rights.
SET LOCAL ROLE paygate_app;

SELECT pg_temp.must_deny('the app cannot empty the ledger', $q$
  TRUNCATE ledger.ledger_entry $q$);

SELECT pg_temp.must_deny('the app cannot change a ledger line', $q$
  UPDATE ledger.ledger_entry SET amount_minor = 1 $q$);

SELECT pg_temp.must_deny('the app cannot switch off a ledger trigger', $q$
  ALTER TABLE ledger.ledger_entry DISABLE TRIGGER ledger_entry_is_final $q$);

SELECT pg_temp.must_deny('the app cannot delete a payment', $q$
  DELETE FROM payments.payment $q$);

SELECT pg_temp.must_deny('the app cannot change a shop''s bank account', $q$
  UPDATE api.merchant SET bank_account = 'someone-else' $q$);

-- A missing grant would show here: one write in every table the app uses.
SELECT pg_temp.must_pass('the app can still do its work', $q$
  INSERT INTO api.merchant (name, secret_key_hash) VALUES ('shop', 'hash');
  INSERT INTO payments.payment_order (id, merchant_id, receipt, amount_minor, currency)
  VALUES ('00000000-0000-0000-0000-000000000009', 101, 'cart-app', 100000, 'INR');
  INSERT INTO payments.payment (id, order_id, merchant_id, amount_minor, currency, method, state)
  VALUES ('00000000-0000-0000-0000-0000000000a9', '00000000-0000-0000-0000-000000000009',
          101, 100000, 'INR', 'card', 'PROCESSING');
  SELECT 1 FROM payments.payment WHERE id = '00000000-0000-0000-0000-0000000000a9' FOR UPDATE;
  UPDATE payments.payment SET state = 'CAPTURED' WHERE id = '00000000-0000-0000-0000-0000000000a9';
  INSERT INTO payments.idempotency_key (merchant_id, scope, idem_key, request_hash, status)
  VALUES (101, 'shop', 'k-app', 'hash', 'IN_PROGRESS');
  UPDATE payments.idempotency_key SET resource_id = '00000000-0000-0000-0000-0000000000a9'
   WHERE idem_key = 'k-app';
  INSERT INTO payments.outbox (event_id, aggregate_id, type, payload)
  VALUES ('00000000-0000-0000-0000-0000000000e1', '00000000-0000-0000-0000-0000000000a9',
          'payment.captured', '{}');
  UPDATE payments.outbox SET published_at = now();
  INSERT INTO payments.refund (id, payment_id, merchant_id, amount_minor, state)
  VALUES ('00000000-0000-0000-0000-0000000000f1', '00000000-0000-0000-0000-0000000000a9',
          101, 100, 'CREATED');
  UPDATE payments.refund SET state = 'PROCESSING';
  INSERT INTO provider.payment_attempt (id, payment_id, bank)
  VALUES ('00000000-0000-0000-0000-0000000000b9', '00000000-0000-0000-0000-0000000000a9', 'a');
  UPDATE provider.payment_attempt SET outcome = 'APPROVED'
   WHERE id = '00000000-0000-0000-0000-0000000000b9';
  INSERT INTO ledger.ledger_txn (id, event_ref)
  VALUES ('00000000-0000-0000-0000-0000000000c9', 'captured-a9');
  INSERT INTO ledger.ledger_entry (txn_id, account, amount_minor) VALUES
    ('00000000-0000-0000-0000-0000000000c9', 'bank_receivable', 100),
    ('00000000-0000-0000-0000-0000000000c9', 'merchant:101',   -100);
  INSERT INTO webhooks.webhook_delivery (merchant_id, event_id, payload)
  VALUES (101, '00000000-0000-0000-0000-0000000000e1', '{}');
  UPDATE webhooks.webhook_delivery SET attempts = 1;
  INSERT INTO settlement.settlement
    (id, merchant_id, period_end, gross_minor, refunds_minor, fee_minor, gst_minor, net_minor, status)
  VALUES ('00000000-0000-0000-0000-0000000000d9', 101, DATE '2027-01-07', 100, 0, 0, 0, 100, 'PENDING');
  UPDATE settlement.settlement SET status = 'PAID' WHERE id = '00000000-0000-0000-0000-0000000000d9';
  INSERT INTO settlement.settlement_item (item_type, item_id, merchant_id, amount_minor)
  VALUES ('PAYMENT', '00000000-0000-0000-0000-0000000000a9', 101, 100);
  UPDATE settlement.settlement_item SET bank_confirmed_at = now()
   WHERE item_id = '00000000-0000-0000-0000-0000000000a9';
  INSERT INTO settlement.recon_exception (source, reference, kind, detail)
  VALUES ('bank a', 'ref', 'MISSING_AT_BANK', 'test');
  UPDATE settlement.recon_exception SET status = 'CLOSED';
  SET CONSTRAINTS ALL IMMEDIATE;
  SET CONSTRAINTS ALL DEFERRED $q$);

RESET ROLE;

ROLLBACK;
