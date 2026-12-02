-- A transaction-local notification is delivered by PostgreSQL only after commit.
-- Identical notifications within a transaction coalesce. No recipient data leaves the outbox.
CREATE FUNCTION taxido.signal_realtime_event() RETURNS trigger
LANGUAGE plpgsql SET search_path=pg_catalog,taxido,pg_temp AS $$
BEGIN
    PERFORM pg_notify('taxido_realtime_event', '');
    RETURN NULL;
END $$;

REVOKE ALL ON FUNCTION taxido.signal_realtime_event() FROM PUBLIC;

CREATE TRIGGER realtime_delivery_signal AFTER INSERT ON taxido.realtime_event
    FOR EACH STATEMENT EXECUTE FUNCTION taxido.signal_realtime_event();

-- Receipt identity only. Retention and erasure are activation gates (#33/#34).
CREATE TABLE taxido.realtime_offer_receipt (
    session_id uuid NOT NULL,
    event_id uuid NOT NULL,
    received_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (session_id,event_id)
);

GRANT INSERT (session_id,event_id) ON taxido.realtime_offer_receipt TO taxido_app;
