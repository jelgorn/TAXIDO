-- Version 0 represents the existing JSON contract and remains the default for older writers.
-- Keep the JSON roots and all historical values intact for database checks and runtime rollback.
ALTER TABLE taxido.pricing_quote
    ADD COLUMN snapshot_schema_version smallint NOT NULL DEFAULT 0,
    ADD CONSTRAINT pricing_quote_snapshot_schema_check CHECK (snapshot_schema_version IN (0, 1));

ALTER TABLE taxido.booking
    ADD COLUMN quote_snapshot_schema_version smallint NOT NULL DEFAULT 0,
    ADD CONSTRAINT booking_quote_snapshot_schema_check CHECK (quote_snapshot_schema_version IN (0, 1));

ALTER TABLE taxido.booking_creation_idempotency
    ADD COLUMN response_snapshot_schema_version smallint NOT NULL DEFAULT 0,
    ADD CONSTRAINT booking_response_snapshot_schema_check CHECK (response_snapshot_schema_version IN (0, 1));
