-- Internal DEMO accounting only: no balances, withdrawals or money movement.
CREATE TABLE taxido.earning_account (
 id uuid PRIMARY KEY,
 driver_id uuid NOT NULL UNIQUE,
 account_id uuid NOT NULL UNIQUE,
 created_at timestamptz NOT NULL CHECK(isfinite(created_at)),
 FOREIGN KEY(driver_id,account_id) REFERENCES taxido.driver_profile(id,account_id) ON DELETE RESTRICT
);
CREATE TABLE taxido.earning_commission_policy (
 version varchar(64) PRIMARY KEY CHECK(version ~ '^[A-Za-z0-9_-]{1,64}$'),
 mode varchar(4) NOT NULL DEFAULT 'DEMO' CHECK(mode='DEMO'),
 rate numeric(9,8) NOT NULL CHECK(rate BETWEEN 0 AND 1),
 currency varchar(3) NOT NULL CHECK(currency='EUR'),
 rounding varchar(16) NOT NULL CHECK(rounding='HALF_UP'),
 created_at timestamptz NOT NULL CHECK(isfinite(created_at)),
 UNIQUE(version,rate,currency,rounding)
);
CREATE TABLE taxido.driver_earning (
 id uuid PRIMARY KEY,
 earning_account_id uuid NOT NULL REFERENCES taxido.earning_account(id) ON DELETE RESTRICT,
 booking_id uuid NOT NULL UNIQUE,
 reservation_id uuid NOT NULL UNIQUE,
 driver_id uuid NOT NULL REFERENCES taxido.driver_profile(id) ON DELETE RESTRICT,
 vehicle_id uuid NOT NULL REFERENCES taxido.vehicle(id) ON DELETE RESTRICT,
 accepted_offer_id uuid NOT NULL REFERENCES taxido.dispatch_offer(id) ON DELETE RESTRICT,
 quote_id uuid NOT NULL,
 tariff_version_id uuid NOT NULL,
 payment_method varchar(4) NOT NULL CHECK(payment_method IN ('CASH','CARD')),
 gross_amount numeric(18,2) NOT NULL CHECK(gross_amount>0),
 currency varchar(3) NOT NULL CHECK(currency='EUR'),
 policy_version varchar(64) NOT NULL,
 commission_rate numeric(9,8) NOT NULL,
 rounding varchar(16) NOT NULL CHECK(rounding='HALF_UP'),
 platform_commission numeric(18,2) NOT NULL CHECK(platform_commission>=0),
 driver_earning numeric(18,2) NOT NULL CHECK(driver_earning>=0),
 completed_at timestamptz NOT NULL CHECK(isfinite(completed_at)),
 created_at timestamptz NOT NULL CHECK(isfinite(created_at) AND created_at>=completed_at),
 booking_status varchar(24) GENERATED ALWAYS AS ('COMPLETED'::varchar) STORED,
 reservation_status varchar(16) GENERATED ALWAYS AS ('RELEASED'::varchar) STORED,
 release_reason varchar(48) GENERATED ALWAYS AS ('RIDE_COMPLETED'::varchar) STORED,
 FOREIGN KEY(booking_id,payment_method,quote_id,tariff_version_id,gross_amount,currency)
  REFERENCES taxido.booking(id,payment_method,quote_id,tariff_version_id,gross_total,currency) ON DELETE RESTRICT,
 FOREIGN KEY(booking_id,booking_status,completed_at) REFERENCES taxido.booking(id,status,completed_at) ON DELETE RESTRICT,
 FOREIGN KEY(reservation_id,booking_id,driver_id,reservation_status,completed_at,release_reason)
  REFERENCES taxido.dispatch_capacity_reservation(id,booking_id,driver_id,status,released_at,release_reason) ON DELETE RESTRICT,
 FOREIGN KEY(policy_version,commission_rate,currency,rounding)
  REFERENCES taxido.earning_commission_policy(version,rate,currency,rounding) ON DELETE RESTRICT,
 CHECK(platform_commission=round(gross_amount*commission_rate,2)),
 CHECK(gross_amount=platform_commission+driver_earning)
);
CREATE INDEX driver_earning_owner_history_idx ON taxido.driver_earning(earning_account_id,completed_at DESC,id DESC);
CREATE TABLE taxido.earning_event (
 id uuid PRIMARY KEY,
 earning_id uuid NOT NULL REFERENCES taxido.driver_earning(id) ON DELETE RESTRICT,
 sequence integer NOT NULL CHECK(sequence IN (1,2)),
 type varchar(32) NOT NULL,
 occurred_at timestamptz NOT NULL CHECK(isfinite(occurred_at)),
 payment_id uuid REFERENCES taxido.payment_record(id) ON DELETE RESTRICT,
 payment_event_id uuid UNIQUE REFERENCES taxido.payment_event(id) ON DELETE RESTRICT,
 UNIQUE(earning_id,sequence),
 CHECK((sequence=1 AND type='EARNING_RECORDED' AND payment_id IS NULL AND payment_event_id IS NULL)
    OR (sequence=2 AND type='PAYMENT_CONFIRMED_DEMO' AND payment_id IS NOT NULL AND payment_event_id IS NOT NULL))
);

CREATE FUNCTION taxido.guard_earning_history() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
BEGIN
 RAISE EXCEPTION 'Earnings history is immutable' USING ERRCODE='23514';
END $$;
CREATE TRIGGER earning_account_immutable BEFORE UPDATE OR DELETE ON taxido.earning_account FOR EACH ROW EXECUTE FUNCTION taxido.guard_earning_history();
CREATE TRIGGER earning_policy_immutable BEFORE UPDATE OR DELETE ON taxido.earning_commission_policy FOR EACH ROW EXECUTE FUNCTION taxido.guard_earning_history();
CREATE TRIGGER driver_earning_immutable BEFORE UPDATE OR DELETE ON taxido.driver_earning FOR EACH ROW EXECUTE FUNCTION taxido.guard_earning_history();
CREATE TRIGGER earning_event_immutable BEFORE UPDATE OR DELETE ON taxido.earning_event FOR EACH ROW EXECUTE FUNCTION taxido.guard_earning_history();

CREATE FUNCTION taxido.check_earning_receipts() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,taxido AS $$
DECLARE e taxido.driver_earning%ROWTYPE;
BEGIN
 IF TG_TABLE_NAME='driver_earning' THEN SELECT * INTO STRICT e FROM taxido.driver_earning WHERE id=NEW.id;
 ELSE SELECT * INTO STRICT e FROM taxido.driver_earning WHERE id=NEW.earning_id; END IF;
 IF NOT EXISTS(SELECT 1 FROM taxido.earning_account a WHERE a.id=e.earning_account_id AND a.driver_id=e.driver_id)
  OR NOT EXISTS(SELECT 1 FROM taxido.dispatch_capacity_reservation r WHERE r.id=e.reservation_id
   AND r.vehicle_id=e.vehicle_id AND r.accepted_offer_id=e.accepted_offer_id)
  OR NOT EXISTS(SELECT 1 FROM taxido.earning_event v WHERE v.earning_id=e.id AND v.sequence=1 AND v.occurred_at=e.created_at) THEN
  RAISE EXCEPTION 'Earning requires owner, accepted attribution and accrual receipt' USING ERRCODE='23514';
 END IF;
 IF EXISTS(SELECT 1 FROM taxido.earning_event v WHERE v.earning_id=e.id AND v.sequence=2 AND (
   v.occurred_at<e.created_at OR NOT EXISTS(
    SELECT 1 FROM taxido.payment_record p JOIN taxido.payment_event pe ON pe.payment_id=p.id
    WHERE p.id=v.payment_id AND p.booking_id=e.booking_id AND p.mode='DEMO' AND p.method=e.payment_method
     AND p.amount=e.gross_amount AND p.currency=e.currency AND p.status='DEMO_SUCCEEDED'
     AND p.settled_at=v.occurred_at AND pe.id=v.payment_event_id AND pe.status='DEMO_SUCCEEDED'
     AND pe.operation IN ('SETTLE','RECONCILE') AND pe.source='DEMO_ADAPTER' AND pe.occurred_at=p.settled_at))) THEN
  RAISE EXCEPTION 'Earning confirmation requires authoritative successful DEMO payment receipt' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER driver_earning_receipts AFTER INSERT ON taxido.driver_earning DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_earning_receipts();
CREATE CONSTRAINT TRIGGER earning_event_receipts AFTER INSERT ON taxido.earning_event DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.check_earning_receipts();

REVOKE ALL ON FUNCTION taxido.guard_earning_history(),taxido.check_earning_receipts() FROM PUBLIC;
REVOKE ALL ON taxido.earning_account,taxido.earning_commission_policy,taxido.driver_earning,taxido.earning_event FROM PUBLIC,taxido_app;
GRANT SELECT,INSERT ON taxido.earning_account,taxido.earning_commission_policy,taxido.driver_earning,taxido.earning_event TO taxido_app;
