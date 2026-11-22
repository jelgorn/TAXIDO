-- Existing manual history is retained. The migration owner can restore history; runtime cannot create it.
CREATE FUNCTION taxido.guard_automatic_only_offer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (current_user='taxido_app' AND NOT NEW.automatic) OR (NEW.automatic AND EXISTS (SELECT 1 FROM taxido.dispatch_offer WHERE booking_id=NEW.booking_id AND NOT automatic))
       OR EXISTS (SELECT 1 FROM taxido.automatic_dispatch_state WHERE booking_id=NEW.booking_id AND mode='MANUAL_TAKEOVER') THEN
        RAISE EXCEPTION 'Manual dispatch has been retired' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.guard_automatic_only_offer() FROM PUBLIC;
CREATE TRIGGER dispatch_offer_automatic_only BEFORE INSERT ON taxido.dispatch_offer
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_automatic_only_offer();

CREATE FUNCTION taxido.guard_no_new_manual_takeover() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF current_user='taxido_app' AND NEW.mode='MANUAL_TAKEOVER' AND (TG_OP='INSERT' OR OLD.mode IS DISTINCT FROM NEW.mode) THEN
        RAISE EXCEPTION 'Manual takeover has been retired' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION taxido.guard_no_new_manual_takeover() FROM PUBLIC;
CREATE TRIGGER automatic_dispatch_no_manual_takeover BEFORE INSERT OR UPDATE ON taxido.automatic_dispatch_state
    FOR EACH ROW EXECUTE FUNCTION taxido.guard_no_new_manual_takeover();

REVOKE UPDATE(aborted_at) ON taxido.booking FROM taxido_app;
