-- Reversión de 20261229030000_service_role_grants.sql.
-- Revoca a service_role solo los privilegios que no tenía antes de la migración,
-- según la instantánea: en tablas, en secuencias y en los privilegios por
-- defecto de public. Deja la ACL previa exacta y en el remoto no cambia nada.
-- Idempotente: si no hay instantánea, no hace nada.
--
-- Límite: las tablas creadas entre la migración y esta reversión recibieron los
-- privilegios por defecto y los conservan (no estaban en la instantánea).
--
-- Después, si se gestiona con la CLI de Supabase:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261229030000';

DO $revert$
DECLARE
  g record;
BEGIN
  IF to_regclass('app_private.service_role_grants_20261229_snapshot') IS NULL THEN
    RAISE NOTICE 'Sin instantánea de 20261229030000: nada que revertir';
    RETURN;
  END IF;

  FOR g IN SELECT kind, obj, privilege FROM app_private.service_role_grants_20261229_snapshot
           WHERE NOT had_before ORDER BY kind, obj, privilege
  LOOP
    IF g.kind = 'table' AND to_regclass(g.obj) IS NOT NULL THEN
      EXECUTE format('REVOKE %s ON TABLE %s FROM service_role', g.privilege, g.obj);
    ELSIF g.kind = 'sequence' AND to_regclass(g.obj) IS NOT NULL THEN
      EXECUTE format('REVOKE %s ON SEQUENCE %s FROM service_role', g.privilege, g.obj);
    ELSIF g.kind = 'default:r' THEN
      EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE %I IN SCHEMA public REVOKE %s ON TABLES FROM service_role', g.obj, g.privilege);
    ELSIF g.kind = 'default:S' THEN
      EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE %I IN SCHEMA public REVOKE %s ON SEQUENCES FROM service_role', g.obj, g.privilege);
    END IF;
  END LOOP;

  DROP TABLE IF EXISTS app_private.service_role_grants_20261229_snapshot_reverted;
  ALTER TABLE app_private.service_role_grants_20261229_snapshot RENAME TO service_role_grants_20261229_snapshot_reverted;
END
$revert$;

NOTIFY pgrst, 'reload schema';
