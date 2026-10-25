CREATE TABLE taxido.application_metadata (
    metadata_key varchar(100) PRIMARY KEY,
    metadata_value varchar(255) NOT NULL
);

INSERT INTO taxido.application_metadata (metadata_key, metadata_value)
VALUES ('bootstrap.version', '1');

GRANT SELECT, INSERT, UPDATE, DELETE ON taxido.application_metadata TO taxido_app;
