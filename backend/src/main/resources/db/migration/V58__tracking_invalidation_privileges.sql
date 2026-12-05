-- V57 lifecycle triggers also run after the role writer's permitted account update.
-- Keep the existing trigger body and lock order, using the Flyway schema owner's rights.
ALTER FUNCTION taxido.invalidate_tracking_source() SECURITY DEFINER;
ALTER FUNCTION taxido.invalidate_tracking_source() SET search_path = pg_catalog, pg_temp;
REVOKE ALL ON FUNCTION taxido.invalidate_tracking_source() FROM PUBLIC, taxido_app, taxido_role_writer, taxido_admin_provisioner;
