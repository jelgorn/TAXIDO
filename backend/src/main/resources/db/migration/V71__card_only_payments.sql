-- TAXIDO accepts card payments only. V36 blocked new CASH bookings and changes to historical ones, and V62 required
-- current snapshots, which those rows never had. No CASH row can therefore reach this version and nothing is deleted;
-- validating the constraints below stops the migration if one does exist.
ALTER TABLE taxido.booking DROP CONSTRAINT booking_payment_method_check;
ALTER TABLE taxido.booking ADD CONSTRAINT booking_payment_method_check CHECK(payment_method='CARD');
ALTER TABLE taxido.booking ALTER COLUMN payment_method SET DEFAULT 'CARD';
ALTER TABLE taxido.payment_record DROP CONSTRAINT payment_record_method_check;
ALTER TABLE taxido.payment_record ADD CONSTRAINT payment_record_method_check CHECK(method='CARD');
ALTER TABLE taxido.driver_earning DROP CONSTRAINT driver_earning_payment_method_check;
ALTER TABLE taxido.driver_earning ADD CONSTRAINT driver_earning_payment_method_check CHECK(payment_method='CARD');
ALTER TABLE taxido.booking_creation_idempotency DROP CONSTRAINT booking_receipt_payment_method_check;
ALTER TABLE taxido.booking_creation_idempotency ADD CONSTRAINT booking_receipt_payment_method_check
 CHECK(response_snapshot->>'paymentMethod'='CARD');

-- The constraints replace the V36 write guard and its list of historical CASH bookings.
DROP TRIGGER booking_card_only ON taxido.booking;
DROP FUNCTION taxido.guard_card_only_booking();
DROP TABLE taxido.legacy_cash_booking;
