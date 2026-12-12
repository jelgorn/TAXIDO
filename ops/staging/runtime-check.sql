-- Run only as runtime, never as owner. No PII, mutations, functions with side effects or DDL.
BEGIN READ ONLY;
WITH realtime_acl AS (
    SELECT NOT EXISTS (
        SELECT FROM (VALUES ('realtime_policy'),('realtime_head'),('realtime_revision'),('realtime_event')) v(name)
        WHERE NOT has_table_privilege('taxido.'||v.name,'SELECT')
           OR has_any_column_privilege('taxido.'||v.name,'INSERT,UPDATE,REFERENCES')
           OR has_table_privilege('taxido.'||v.name,'DELETE,TRUNCATE,TRIGGER,MAINTAIN')
    )
    AND NOT EXISTS (
        SELECT FROM (VALUES
            ('realtime_policy_epoch()'),
            ('append_realtime_event(uuid,text,text,uuid,timestamptz,timestamptz)'),
            ('capture_realtime_payment(uuid,uuid,timestamptz)'),
            ('capture_realtime_change()'),
            ('capture_realtime_refund_recovery()'),
            ('capture_realtime_rating()'),
            ('capture_realtime_offer_dependency()'),
            ('signal_realtime_event()')
        ) v(signature)
        WHERE has_function_privilege('taxido.'||v.signature,'EXECUTE')
    )
    AND has_column_privilege('taxido.realtime_offer_receipt','session_id','INSERT')
    AND has_column_privilege('taxido.realtime_offer_receipt','event_id','INSERT')
    AND NOT has_column_privilege('taxido.realtime_offer_receipt','received_at','INSERT')
    AND NOT has_any_column_privilege('taxido.realtime_offer_receipt','SELECT,UPDATE,REFERENCES')
    AND NOT has_table_privilege('taxido.realtime_offer_receipt','DELETE,TRUNCATE,TRIGGER,MAINTAIN')
    AS allowed
)
SELECT 'D2_DB_PASS'
WHERE current_user='taxido_app' AND session_user='taxido_app'
AND NOT EXISTS (
    SELECT FROM pg_catalog.pg_auth_members
    WHERE member=(SELECT oid FROM pg_catalog.pg_roles WHERE rolname=session_user)
)
AND (SELECT allowed FROM realtime_acl)
AND EXISTS (SELECT 1 FROM pg_stat_ssl WHERE pid=pg_backend_pid() AND ssl)
AND EXISTS (SELECT 1 FROM pg_extension WHERE extname='postgis')
AND NOT EXISTS (SELECT 1 FROM pg_roles r WHERE pg_has_role(current_user,r.oid,'MEMBER')
    AND (r.rolsuper OR r.rolcreatedb OR r.rolcreaterole OR r.rolreplication OR r.rolbypassrls))
AND NOT pg_has_role(current_user,'taxido_migration','MEMBER')
AND NOT pg_has_role(current_user,'taxido_role_writer','MEMBER')
AND NOT pg_has_role(current_user,'taxido_admin_provisioner','MEMBER')
AND NOT has_database_privilege(current_database(),'CREATE')
AND NOT has_schema_privilege('public','CREATE')
AND NOT has_schema_privilege('taxido','CREATE')
AND NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
    WHERE n.nspname='taxido' AND c.relkind IN ('r','p')
    AND (c.relowner=(SELECT oid FROM pg_roles WHERE rolname=current_user)
         OR has_table_privilege(c.oid,'TRUNCATE')
         OR (has_table_privilege(c.oid,'DELETE') AND c.relname NOT IN (
             'identity_session','identity_email_verification','identity_rate_limit',
             'identity_refresh_family','identity_password_reset','identity_password_reset_notice',
             'identity_external_identity','identity_oauth_transaction','driver_current_location','ride_current_location'))))
AND NOT has_table_privilege('taxido.flyway_schema_history','SELECT')
AND has_table_privilege('taxido.tracking_current_location','SELECT')
AND has_table_privilege('taxido.tracking_current_location','INSERT')
AND NOT has_table_privilege('taxido.tracking_authority','DELETE')
AND has_function_privilege('taxido.remove_expired_tracking_points(timestamptz)','EXECUTE')
AND has_table_privilege('taxido.pricing_quote_route','INSERT')
AND NOT has_table_privilege('taxido.pricing_quote_route','UPDATE,DELETE')
AND has_table_privilege('taxido.pricing_quote_route','SELECT')
AND has_table_privilege('taxido.booking_route_stop','SELECT')
AND NOT has_function_privilege('taxido.clear_tracking_point()','EXECUTE')
AND NOT has_function_privilege('taxido.invalidate_tracking_source()','EXECUTE')
AND NOT EXISTS (
    SELECT FROM pg_proc p
    WHERE p.oid IN ('taxido.clear_tracking_point()'::regprocedure,
                    'taxido.invalidate_tracking_source()'::regprocedure,
                    'taxido.remove_expired_tracking_points(timestamptz)'::regprocedure)
      AND (NOT p.prosecdef OR pg_get_userbyid(p.proowner)<>'taxido_migration'
           OR p.proconfig IS DISTINCT FROM ARRAY['search_path=pg_catalog, pg_temp']
           OR EXISTS (SELECT FROM aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a
               WHERE a.grantee=0 AND a.privilege_type='EXECUTE'))
)
AND has_table_privilege('taxido.google_usage_period','SELECT')
AND NOT has_any_column_privilege('taxido.google_billing_policy','INSERT,UPDATE')
AND NOT has_table_privilege('taxido.google_billing_policy','DELETE,TRUNCATE')
AND has_table_privilege('taxido.google_usage_counter','SELECT')
AND NOT has_any_column_privilege('taxido.google_usage_counter','INSERT,UPDATE')
AND NOT has_table_privilege('taxido.google_usage_counter','DELETE,TRUNCATE')
AND has_function_privilege('taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint)','EXECUTE')
AND has_table_privilege('taxido.payment_intent','SELECT')
AND has_table_privilege('taxido.gopay_operation','SELECT')
AND has_table_privilege('taxido.gopay_review_request','SELECT')
AND NOT has_table_privilege('taxido.gopay_review_request','DELETE,TRUNCATE')
AND NOT has_column_privilege('taxido.gopay_review_request','candidate_payment_id','UPDATE')
AND has_table_privilege('taxido.sandbox_financial_budget','SELECT')
AND has_table_privilege('taxido.sandbox_financial_reservation','SELECT')
AND NOT has_any_column_privilege('taxido.sandbox_financial_budget','INSERT,UPDATE')
AND NOT has_any_column_privilege('taxido.sandbox_financial_reservation','INSERT,UPDATE')
AND has_function_privilege('taxido.reserve_sandbox_financial_budget(uuid,text,uuid)','EXECUTE')
AND NOT has_function_privilege('taxido.guard_sandbox_budget_terms()','EXECUTE')
AND has_table_privilege('taxido.sandbox_quote_approval','SELECT')
AND NOT has_any_column_privilege('taxido.sandbox_quote_approval','INSERT,UPDATE')
AND NOT has_table_privilege('taxido.sandbox_quote_approval','DELETE,TRUNCATE')
AND has_function_privilege('taxido.reserve_staging_sandbox_quote(uuid,text,uuid)','EXECUTE')
AND NOT has_function_privilege('taxido.guard_sandbox_quote_approval()','EXECUTE')
AND NOT has_column_privilege('taxido.gopay_operation','approval_reference','UPDATE')
AND has_table_privilege('taxido.sandbox_commission_policy','SELECT')
AND NOT has_any_column_privilege('taxido.sandbox_commission_policy','INSERT,UPDATE,REFERENCES')
AND NOT has_table_privilege('taxido.sandbox_commission_policy','DELETE,TRUNCATE,TRIGGER,MAINTAIN')
AND has_column_privilege('taxido.pricing_tariff_version','per_km_net','INSERT')
AND NOT has_column_privilege('taxido.pricing_tariff_version','per_km_net','UPDATE')
AND NOT has_column_privilege('taxido.pricing_tariff_version','set_member','INSERT,UPDATE')
AND NOT has_column_privilege('taxido.pricing_tariff_version','status','INSERT')
AND NOT has_function_privilege('taxido.guard_tariff_lifecycle()','EXECUTE')
AND NOT has_function_privilege('taxido.check_published_tariff_set()','EXECUTE')
AND has_table_privilege('taxido.automatic_dispatch_state','SELECT')
AND has_table_privilege('taxido.automatic_dispatch_quota','SELECT')
AND has_table_privilege('taxido.automatic_dispatch_quota_slot','SELECT')
AND has_table_privilege('taxido.mobile_device_registration','SELECT')
AND has_table_privilege('taxido.push_event','SELECT')
AND has_table_privilege('taxido.push_delivery','SELECT')
AND has_column_privilege('taxido.push_event','recipient_account_id','INSERT')
AND NOT has_column_privilege('taxido.push_event','recipient_account_id','UPDATE')
AND has_column_privilege('taxido.push_delivery','status','UPDATE')
AND NOT has_column_privilege('taxido.push_delivery','id','UPDATE')
AND NOT has_column_privilege('taxido.dispatch_offer_audit','occurred_at','UPDATE');
ROLLBACK;
