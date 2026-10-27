-- Workflow coordination only. Booking/Offer/Reservation remain the business authorities.
ALTER TABLE taxido.dispatch_offer ADD CONSTRAINT dispatch_offer_coordination_key UNIQUE(id,booking_id);
CREATE TABLE taxido.automatic_dispatch_state (
    booking_id uuid PRIMARY KEY REFERENCES taxido.booking(id) ON DELETE RESTRICT,
    mode varchar(24) NOT NULL CHECK (mode IN ('AUTO','MANUAL_TAKEOVER','TERMINAL')),
    active_offer_id uuid,
    claim_owner uuid,
    generation bigint NOT NULL DEFAULT 0 CHECK (generation>=0),
    lease_until timestamptz,
    next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    evaluations integer NOT NULL DEFAULT 0 CHECK (evaluations>=0),
    offered_count integer NOT NULL DEFAULT 0 CHECK (offered_count>=0),
    eta_rounds integer NOT NULL DEFAULT 0 CHECK (eta_rounds>=0),
    eta_requests integer NOT NULL DEFAULT 0 CHECK (eta_requests>=0),
    eta_elements integer NOT NULL DEFAULT 0 CHECK (eta_elements>=0),
    last_outcome varchar(48) NOT NULL DEFAULT 'ENQUEUED' CHECK (last_outcome ~ '^[A-Z_]{1,48}$'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(active_offer_id,booking_id) REFERENCES taxido.dispatch_offer(id,booking_id) ON DELETE RESTRICT,
    CHECK ((claim_owner IS NULL)=(lease_until IS NULL)),
    CHECK (mode='AUTO' OR claim_owner IS NULL),
    CHECK (isfinite(created_at) AND isfinite(updated_at) AND isfinite(next_attempt_at) AND (lease_until IS NULL OR isfinite(lease_until)))
);
CREATE INDEX automatic_dispatch_due_idx ON taxido.automatic_dispatch_state(next_attempt_at,booking_id) WHERE mode='AUTO';
CREATE FUNCTION taxido.guard_automatic_dispatch_state() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.booking_id IS DISTINCT FROM OLD.booking_id OR NEW.created_at IS DISTINCT FROM OLD.created_at
       OR NEW.generation<OLD.generation OR NEW.evaluations<OLD.evaluations OR NEW.offered_count<OLD.offered_count
       OR NEW.eta_rounds<OLD.eta_rounds OR NEW.eta_requests<OLD.eta_requests OR NEW.eta_elements<OLD.eta_elements
       OR (OLD.mode='MANUAL_TAKEOVER' AND NEW.mode<>OLD.mode)
       OR (OLD.mode='TERMINAL' AND NEW.mode NOT IN ('TERMINAL','MANUAL_TAKEOVER')) THEN
        RAISE EXCEPTION 'Automatic dispatch history conflict' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.guard_automatic_dispatch_state() FROM PUBLIC;
CREATE TRIGGER automatic_dispatch_state_guard BEFORE UPDATE ON taxido.automatic_dispatch_state
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_automatic_dispatch_state();
CREATE FUNCTION taxido.guard_automatic_dispatch_commit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.active_offer_id IS NOT NULL AND NEW.claim_owner IS NULL AND OLD.claim_owner IS NOT NULL
       AND NEW.last_outcome IN ('OFFER_CREATED','OFFER_REPLAYED')
       AND (OLD.claim_owner IS NULL OR OLD.lease_until<=clock_timestamp()) THEN
        RAISE EXCEPTION 'Automatic dispatch claim expired before commit' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.guard_automatic_dispatch_commit() FROM PUBLIC;
CREATE CONSTRAINT TRIGGER automatic_dispatch_commit_guard AFTER UPDATE ON taxido.automatic_dispatch_state
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION taxido.guard_automatic_dispatch_commit();
CREATE TABLE taxido.automatic_dispatch_audit (
    id uuid PRIMARY KEY,
    booking_id uuid NOT NULL REFERENCES taxido.automatic_dispatch_state(booking_id) ON DELETE RESTRICT,
    actor_type varchar(8) NOT NULL CHECK (actor_type IN ('SYSTEM','ADMIN')),
    actor_account_id uuid REFERENCES taxido.identity_account(id) ON DELETE RESTRICT,
    previous_mode varchar(24),
    new_mode varchar(24) NOT NULL CHECK (new_mode IN ('AUTO','MANUAL_TAKEOVER','TERMINAL')),
    reason_code varchar(48) NOT NULL CHECK (reason_code ~ '^[A-Z_]{1,48}$'),
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((actor_type='SYSTEM' AND actor_account_id IS NULL) OR (actor_type='ADMIN' AND actor_account_id IS NOT NULL))
);
CREATE FUNCTION taxido.guard_automatic_dispatch_audit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Automatic dispatch audit is immutable' USING ERRCODE='23514'; END $$;
REVOKE ALL ON FUNCTION taxido.guard_automatic_dispatch_audit() FROM PUBLIC;
CREATE TRIGGER automatic_dispatch_audit_guard BEFORE UPDATE OR DELETE ON taxido.automatic_dispatch_audit
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_automatic_dispatch_audit();
-- Fixed-size rolling-minute ledger; every HTTP attempt reserves a slot before network I/O.
CREATE TABLE taxido.automatic_dispatch_quota (id smallint PRIMARY KEY CHECK (id=1),updated_at timestamptz NOT NULL DEFAULT clock_timestamp());
INSERT INTO taxido.automatic_dispatch_quota(id) VALUES (1);
CREATE TABLE taxido.automatic_dispatch_quota_slot (
    id smallint PRIMARY KEY CHECK (id BETWEEN 0 AND 119),
    used_at timestamptz,
    elements integer NOT NULL DEFAULT 0 CHECK (elements BETWEEN 0 AND 20),
    CHECK ((used_at IS NULL AND elements=0) OR (used_at IS NOT NULL AND isfinite(used_at) AND elements>0))
);
INSERT INTO taxido.automatic_dispatch_quota_slot(id) SELECT generate_series(0,119);
GRANT SELECT ON taxido.automatic_dispatch_state,taxido.automatic_dispatch_audit,taxido.automatic_dispatch_quota,taxido.automatic_dispatch_quota_slot TO taxido_app;
GRANT INSERT(booking_id,mode,offered_count,last_outcome) ON taxido.automatic_dispatch_state TO taxido_app;
GRANT UPDATE(mode,active_offer_id,claim_owner,generation,lease_until,next_attempt_at,evaluations,offered_count,eta_rounds,eta_requests,eta_elements,last_outcome,updated_at) ON taxido.automatic_dispatch_state TO taxido_app;
GRANT INSERT(id,booking_id,actor_type,actor_account_id,previous_mode,new_mode,reason_code) ON taxido.automatic_dispatch_audit TO taxido_app;
GRANT UPDATE(updated_at) ON taxido.automatic_dispatch_quota TO taxido_app;
GRANT UPDATE(used_at,elements) ON taxido.automatic_dispatch_quota_slot TO taxido_app;
