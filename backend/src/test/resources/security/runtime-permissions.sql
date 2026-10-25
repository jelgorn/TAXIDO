SELECT jsonb_build_object(
 'current_user',current_user,
 'tables',(SELECT jsonb_agg(jsonb_build_object('table',c.relname,'owner',pg_get_userbyid(c.relowner),
   'select',has_table_privilege(current_user,c.oid,'SELECT'),'insert',has_table_privilege(current_user,c.oid,'INSERT'),
   'update',has_table_privilege(current_user,c.oid,'UPDATE'),'delete',has_table_privilege(current_user,c.oid,'DELETE'),
   'truncate',has_table_privilege(current_user,c.oid,'TRUNCATE'),'references',has_table_privilege(current_user,c.oid,'REFERENCES'),
   'trigger',has_table_privilege(current_user,c.oid,'TRIGGER'),'acl',c.relacl,
   'columns',(SELECT jsonb_agg(jsonb_build_object('name',a.attname,'insert',has_column_privilege(current_user,c.oid,a.attnum,'INSERT'),
      'update',has_column_privilege(current_user,c.oid,a.attnum,'UPDATE'),'acl',a.attacl) ORDER BY a.attnum)
      FROM pg_attribute a WHERE a.attrelid=c.oid AND a.attnum>0 AND NOT a.attisdropped)) ORDER BY c.relname)
   FROM pg_class c WHERE c.relnamespace='taxido'::regnamespace AND c.relkind='r'),
 'functions',(SELECT jsonb_agg(jsonb_build_object('name',p.oid::regprocedure::text,'owner',pg_get_userbyid(p.proowner),
   'definer',p.prosecdef,'config',p.proconfig,'execute',has_function_privilege(current_user,p.oid,'EXECUTE'),'acl',p.proacl) ORDER BY p.proname)
   FROM pg_proc p WHERE p.pronamespace='taxido'::regnamespace),
 'roles',(SELECT jsonb_agg(jsonb_build_object('name',rolname,'login',rolcanlogin,'superuser',rolsuper,'createRole',rolcreaterole,
   'createDb',rolcreatedb,'bypassRls',rolbypassrls,'member',pg_has_role(current_user,oid,'MEMBER')) ORDER BY rolname)
   FROM pg_roles WHERE rolname LIKE 'taxido_%'),
 'schemaCreate',has_schema_privilege(current_user,'taxido','CREATE'),
 'publicSchemaCreate',has_schema_privilege(current_user,'public','CREATE'),
 'temp',has_database_privilege(current_user,current_database(),'TEMP'))::text;
