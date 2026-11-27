CREATE TABLE taxido.sandbox_earning_terms (
 booking_id uuid PRIMARY KEY REFERENCES taxido.booking(id) ON DELETE RESTRICT,
 payment_id uuid NOT NULL UNIQUE REFERENCES taxido.payment_record(id) ON DELETE RESTRICT,
 booked_at timestamptz NOT NULL CHECK(isfinite(booked_at)),
 activated_at timestamptz NOT NULL CHECK(isfinite(activated_at) AND activated_at<=booked_at),
 activation_reference varchar(150) NOT NULL CHECK(activation_reference ~ '^[A-Za-z0-9_./:-]{8,150}$'),
 policy_version smallint NOT NULL CHECK(policy_version=1),
 commission_rate numeric(9,8) NOT NULL CHECK(commission_rate=0.10),
 commission_basis varchar(16) NOT NULL CHECK(commission_basis='GROSS_TOTAL'),
 rounding varchar(16) NOT NULL CHECK(rounding='HALF_UP'),
 gross_amount numeric(18,2) NOT NULL CHECK(gross_amount>0),
 currency varchar(3) NOT NULL CHECK(currency='EUR'),
 payment_method varchar(4) NOT NULL CHECK(payment_method='CARD'),
 environment varchar(7) NOT NULL CHECK(environment='SANDBOX')
);

CREATE FUNCTION taxido.check_sandbox_earning_terms() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF NOT EXISTS(SELECT 1 FROM taxido.booking b JOIN taxido.payment_record p ON p.booking_id=b.id
    JOIN taxido.gopay_payment g ON g.intent_id=p.intent_id
    WHERE b.id=NEW.booking_id AND b.status='SEARCHING' AND b.created_at=NEW.booked_at
    AND b.gross_total=NEW.gross_amount AND b.currency=NEW.currency AND b.payment_method=NEW.payment_method
    AND p.id=NEW.payment_id AND p.mode='GOPAY' AND p.status='AUTHORIZED' AND p.intent_id=b.payment_intent_id
    AND g.environment=NEW.environment AND g.authorized_at IS NOT NULL) THEN
  RAISE EXCEPTION 'Sandbox earning terms require the original authorized booking' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER sandbox_earning_terms_guard BEFORE INSERT ON taxido.sandbox_earning_terms
 FOR EACH ROW EXECUTE FUNCTION taxido.check_sandbox_earning_terms();
CREATE TRIGGER sandbox_earning_terms_immutable BEFORE UPDATE OR DELETE ON taxido.sandbox_earning_terms
 FOR EACH ROW EXECUTE FUNCTION taxido.guard_earning_history();

CREATE TABLE taxido.sandbox_driver_earning (
 booking_id uuid PRIMARY KEY REFERENCES taxido.sandbox_earning_terms(booking_id) ON DELETE RESTRICT,
 reservation_id uuid NOT NULL UNIQUE,
 driver_id uuid NOT NULL,
 completed_at timestamptz NOT NULL CHECK(isfinite(completed_at)),
 platform_commission numeric(18,2) NOT NULL CHECK(platform_commission>=0),
 driver_earning numeric(18,2) NOT NULL CHECK(driver_earning>=0),
 booking_status varchar(24) GENERATED ALWAYS AS ('COMPLETED'::varchar) STORED,
 reservation_status varchar(16) GENERATED ALWAYS AS ('RELEASED'::varchar) STORED,
 release_reason varchar(48) GENERATED ALWAYS AS ('RIDE_COMPLETED'::varchar) STORED,
 FOREIGN KEY(booking_id,booking_status,completed_at)
  REFERENCES taxido.booking(id,status,completed_at) ON DELETE RESTRICT,
 FOREIGN KEY(reservation_id,booking_id,driver_id,reservation_status,completed_at,release_reason)
  REFERENCES taxido.dispatch_capacity_reservation(id,booking_id,driver_id,status,released_at,release_reason) ON DELETE RESTRICT
);
CREATE INDEX sandbox_driver_earning_history_idx ON taxido.sandbox_driver_earning(driver_id,completed_at DESC,booking_id DESC);

CREATE FUNCTION taxido.check_sandbox_driver_earning() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,taxido AS $$
BEGIN
 IF NOT EXISTS(SELECT 1 FROM taxido.sandbox_earning_terms t WHERE t.booking_id=NEW.booking_id
    AND NEW.platform_commission=round(t.gross_amount*t.commission_rate,2)
    AND NEW.platform_commission+NEW.driver_earning=t.gross_amount) THEN
  RAISE EXCEPTION 'Sandbox earning does not reconcile with its booking terms' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER sandbox_driver_earning_guard BEFORE INSERT ON taxido.sandbox_driver_earning
 FOR EACH ROW EXECUTE FUNCTION taxido.check_sandbox_driver_earning();
CREATE TRIGGER sandbox_driver_earning_immutable BEFORE UPDATE OR DELETE ON taxido.sandbox_driver_earning
 FOR EACH ROW EXECUTE FUNCTION taxido.guard_earning_history();

-- The current immutable payment event supplies the correction identity. No extra financial writer consumes callbacks.
CREATE VIEW taxido.sandbox_earning_read AS
 SELECT e.booking_id,e.driver_id,e.completed_at,t.gross_amount,e.platform_commission,e.driver_earning,
        t.currency,t.payment_method,t.environment,t.policy_version,t.commission_rate,t.commission_basis,t.rounding,
        p.status AS payment_status,pe.id AS payment_event_id,
        CASE
          WHEN p.status='REFUNDED' AND pe.operation='REFUND' AND g.refunded_cents=g.amount_cents THEN 'REFUNDED'
          WHEN p.status='VOIDED' AND g.voided_at IS NOT NULL THEN 'VOIDED'
          WHEN g.disposition='REVIEW' OR g.provider_state='PARTIALLY_REFUNDED' OR EXISTS(
           SELECT 1 FROM taxido.gopay_operation o WHERE o.intent_id=g.intent_id
            AND o.kind IN ('CAPTURE','VOID','REFUND') AND o.state='REVIEW') THEN 'REVIEW'
          WHEN p.status='RECONCILIATION_REQUIRED' OR EXISTS(
           SELECT 1 FROM taxido.gopay_operation o WHERE o.intent_id=g.intent_id
            AND o.kind IN ('CAPTURE','VOID','REFUND') AND o.state='UNKNOWN') THEN 'UNKNOWN'
          WHEN p.status='CAPTURED' AND g.captured_at IS NOT NULL THEN 'CONFIRMED'
          ELSE 'PENDING'
        END AS status
 FROM taxido.sandbox_driver_earning e
 JOIN taxido.sandbox_earning_terms t USING (booking_id)
 JOIN taxido.payment_record p ON p.id=t.payment_id
 JOIN taxido.gopay_payment g ON g.intent_id=p.intent_id AND g.environment=t.environment
 JOIN taxido.payment_event pe ON pe.payment_id=p.id AND pe.revision=p.revision AND pe.status=p.status AND pe.source='GOPAY';

REVOKE ALL ON FUNCTION taxido.check_sandbox_earning_terms(),taxido.check_sandbox_driver_earning() FROM PUBLIC;
REVOKE ALL ON taxido.sandbox_earning_terms,taxido.sandbox_driver_earning,taxido.sandbox_earning_read FROM PUBLIC,taxido_app;
GRANT SELECT,INSERT ON taxido.sandbox_earning_terms,taxido.sandbox_driver_earning TO taxido_app;
GRANT SELECT ON taxido.sandbox_earning_read TO taxido_app;
