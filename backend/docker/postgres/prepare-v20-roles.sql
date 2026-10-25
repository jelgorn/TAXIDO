-- Explicit bootstrap-owner step on an existing V19 database, before Flyway V20.
-- NOLOGIN groups have no passwords; this does not create an operator login.
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='taxido_role_writer') THEN
        CREATE ROLE taxido_role_writer NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='taxido_admin_provisioner') THEN
        CREATE ROLE taxido_admin_provisioner NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
    END IF;
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname IN ('taxido_role_writer','taxido_admin_provisioner')
        AND (rolcanlogin OR rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)) THEN
        RAISE EXCEPTION 'Unsafe pre-existing provisioning role attributes';
    END IF;
    IF pg_has_role('taxido_app','taxido_role_writer','MEMBER')
        OR pg_has_role('taxido_app','taxido_admin_provisioner','MEMBER')
        OR pg_has_role('taxido_admin_provisioner','taxido_role_writer','MEMBER') THEN
        RAISE EXCEPTION 'Unsafe provisioning membership';
    END IF;
END $$;
GRANT taxido_role_writer TO taxido_migration WITH INHERIT FALSE;
GRANT taxido_role_writer TO taxido_migration WITH SET TRUE;
GRANT taxido_role_writer TO taxido_migration WITH ADMIN FALSE;
GRANT CONNECT ON DATABASE :"db_name" TO taxido_admin_provisioner;
