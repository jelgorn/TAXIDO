-- Use psql -X -v ON_ERROR_STOP=1 and TLS verify-full with the approved migration login.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
SELECT current_database(), session_user, current_user, current_setting('server_version') AS postgres,
       coalesce((SELECT extversion FROM pg_extension WHERE extname='postgis'),'ABSENT') AS postgis,
       coalesce((SELECT ssl FROM pg_stat_ssl WHERE pid=pg_backend_pid()),false) AS tls,
       to_regclass('taxido.flyway_schema_history') IS NOT NULL AS has_history
\gset
\echo Database :current_database | Role :current_user | PostgreSQL :postgres | PostGIS :postgis | TLS :tls
SELECT nspname, pg_get_userbyid(nspowner) AS owner FROM pg_namespace
WHERE nspname IN ('taxido','taxido_geo') ORDER BY nspname;
\if :has_history
SELECT installed_rank, version, script, checksum, success
FROM taxido.flyway_schema_history ORDER BY installed_rank;
\endif
SELECT rolname, rolcanlogin, rolsuper, rolcreatedb, rolcreaterole, rolreplication, rolbypassrls,
       pg_has_role('taxido_app',oid,'MEMBER') AS runtime_member
FROM pg_roles WHERE rolname LIKE 'taxido\_%' OR pg_has_role('taxido_app',oid,'MEMBER') ORDER BY rolname;
SELECT c.relname, pg_get_userbyid(c.relowner) AS owner,
       has_table_privilege('taxido_app',c.oid,'SELECT') AS read,
       has_any_column_privilege('taxido_app',c.oid,'INSERT') AS insert_columns,
       has_any_column_privilege('taxido_app',c.oid,'UPDATE') AS update_columns,
       has_table_privilege('taxido_app',c.oid,'DELETE') AS delete,
       has_table_privilege('taxido_app',c.oid,'TRUNCATE') AS truncate
FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
WHERE n.nspname='taxido' AND c.relkind IN ('r','p') ORDER BY c.relname;
SELECT p.oid::regprocedure AS signature, pg_get_userbyid(p.proowner) AS owner, p.prosecdef AS definer,
       has_function_privilege('taxido_app',p.oid,'EXECUTE') AS runtime_execute, p.proconfig
FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
WHERE n.nspname='taxido' AND (p.prosecdef OR p.proname LIKE '%tracking%') ORDER BY p.oid::regprocedure::text;
SELECT c.relname, k.conname, k.contype, k.convalidated
FROM pg_constraint k JOIN pg_class c ON c.oid=k.conrelid JOIN pg_namespace n ON n.oid=c.relnamespace
WHERE n.nspname='taxido' ORDER BY c.relname,k.conname;
SELECT t.relname, i.relname AS index_name, ind.indisunique, ind.indisvalid
FROM pg_index ind JOIN pg_class t ON t.oid=ind.indrelid JOIN pg_class i ON i.oid=ind.indexrelid
JOIN pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname='taxido' ORDER BY t.relname,i.relname;
ROLLBACK;
