-- Bootstrap owner only. Run against a disposable DB or an explicitly approved, backed-up database.
BEGIN;
CREATE SCHEMA taxido_geo;
CREATE EXTENSION postgis WITH SCHEMA taxido_geo;
REVOKE ALL ON SCHEMA taxido_geo FROM PUBLIC;
GRANT USAGE ON SCHEMA taxido_geo TO taxido_migration,taxido_app;
COMMIT;
