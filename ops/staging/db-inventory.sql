-- Use psql -X -v ON_ERROR_STOP=1 and TLS verify-full with the approved migration login.
\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '10s';
SELECT current_database(), session_user, current_user, current_setting('server_version') AS postgres,
       coalesce((SELECT extversion FROM pg_extension WHERE extname='postgis'),'ABSENT') AS postgis,
       coalesce((SELECT ssl FROM pg_stat_ssl WHERE pid=pg_backend_pid()),false) AS tls,
       to_regclass('taxido.flyway_schema_history') IS NOT NULL AS has_history
\gset
\echo Database :current_database | Role :current_user | PostgreSQL :postgres | PostGIS :postgis | TLS :tls
SELECT n.nspname, owner.rolname AS owner
FROM pg_catalog.pg_namespace n LEFT JOIN pg_catalog.pg_roles owner ON owner.oid=n.nspowner
WHERE n.nspname IN ('taxido','taxido_geo') ORDER BY n.nspname;
\if :has_history
SELECT installed_rank, version, script, checksum, success
FROM taxido.flyway_schema_history ORDER BY installed_rank;
\endif
-- Include both directions of membership, even through non-TAXIDO roles and disabled options.
-- Resolve names from the same MVCC snapshot as membership edges, without catalog-cache lookups.
WITH RECURSIVE role_snapshot AS MATERIALIZED (
    SELECT oid, rolname, rolcanlogin, rolinherit, rolsuper, rolcreatedb, rolcreaterole,
           rolreplication, rolbypassrls, rolconnlimit
    FROM pg_catalog.pg_roles
), role_scope(oid) AS (
    (SELECT oid FROM role_snapshot WHERE rolname LIKE 'taxido\_%'
     UNION
     SELECT datdba FROM pg_catalog.pg_database WHERE datname=current_database()
     UNION
     SELECT nspowner FROM pg_catalog.pg_namespace WHERE nspname IN ('taxido','taxido_geo'))
    UNION
    SELECT CASE WHEN m.member=r.oid THEN m.roleid ELSE m.member END
    FROM role_scope r JOIN pg_catalog.pg_auth_members m ON r.oid IN (m.member,m.roleid)
), memberships AS (
    SELECT m.grantor AS grantor_oid, granted.rolname AS granted_role, member.rolname AS member_role,
           grantor.rolname AS grantor, m.admin_option, m.inherit_option, m.set_option
    FROM pg_catalog.pg_auth_members m JOIN role_scope r ON r.oid=m.member
    LEFT JOIN role_snapshot granted ON granted.oid=m.roleid
    LEFT JOIN role_snapshot member ON member.oid=m.member
    LEFT JOIN role_snapshot grantor ON grantor.oid=m.grantor
), records AS (
    SELECT 'role' AS kind, jsonb_build_object(
        'name', rolname, 'login', rolcanlogin, 'inherit', rolinherit, 'superuser', rolsuper,
        'createdb', rolcreatedb, 'createrole', rolcreaterole, 'replication', rolreplication,
        'bypassrls', rolbypassrls, 'connection_limit', rolconnlimit) AS details
    FROM role_snapshot WHERE oid IN (SELECT oid FROM role_scope UNION SELECT grantor_oid FROM memberships)
    UNION ALL
    SELECT 'membership', jsonb_build_object(
        'granted_role', granted_role, 'member_role', member_role,
        'grantor', grantor, 'admin_option', admin_option,
        'inherit_option', inherit_option, 'set_option', set_option)
    FROM memberships
)
-- Fail before emitting any role or membership rows if a resolved name is missing.
SELECT NOT EXISTS (SELECT FROM memberships WHERE granted_role IS NULL OR member_role IS NULL OR grantor IS NULL)
           AS role_references_complete,
       coalesce(jsonb_agg(records), '[]'::jsonb) AS role_inventory
FROM records
\gset
\if :role_references_complete
SELECT kind, details::text
FROM jsonb_to_recordset(:'role_inventory') AS records(kind text, details jsonb)
ORDER BY kind COLLATE "C", details::text COLLATE "C";
\else
DO $$ BEGIN RAISE EXCEPTION 'Role inventory contains an unresolved membership reference'; END $$;
\endif
\unset role_inventory

-- Owner names come from catalog rows. The has_*_privilege calls probe effective ACLs.
SELECT c.relname, owner.rolname AS owner,
       has_table_privilege('taxido_app',c.oid,'SELECT') AS read,
       has_any_column_privilege('taxido_app',c.oid,'INSERT') AS insert_columns,
       has_any_column_privilege('taxido_app',c.oid,'UPDATE') AS update_columns,
       has_table_privilege('taxido_app',c.oid,'DELETE') AS delete,
       has_table_privilege('taxido_app',c.oid,'TRUNCATE') AS truncate
FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
LEFT JOIN pg_catalog.pg_roles owner ON owner.oid=c.relowner
WHERE n.nspname='taxido' AND c.relkind IN ('r','p') ORDER BY c.relname;
SELECT p.oid::regprocedure AS signature, owner.rolname AS owner, p.prosecdef AS definer,
       has_function_privilege('taxido_app',p.oid,'EXECUTE') AS runtime_execute, p.proconfig
FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
LEFT JOIN pg_catalog.pg_roles owner ON owner.oid=p.proowner
WHERE n.nspname='taxido' AND (p.prosecdef OR p.proname LIKE '%tracking%') ORDER BY p.oid::regprocedure::text;
SELECT c.relname, k.conname, k.contype, k.convalidated
FROM pg_constraint k JOIN pg_class c ON c.oid=k.conrelid JOIN pg_namespace n ON n.oid=c.relnamespace
WHERE n.nspname='taxido' ORDER BY c.relname,k.conname;
SELECT t.relname, i.relname AS index_name, ind.indisunique, ind.indisvalid
FROM pg_index ind JOIN pg_class t ON t.oid=ind.indrelid JOIN pg_class i ON i.oid=ind.indexrelid
JOIN pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname='taxido' ORDER BY t.relname,i.relname;
ROLLBACK;
