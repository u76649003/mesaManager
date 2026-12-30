-- Reversión de 20261230040000_revoke_authenticated_writes.sql (solo en emergencia).
-- Devuelve a authenticated exactamente los privilegios que la migración retiró, según la
-- instantánea, en tablas y en privilegios por defecto. Reabre la escritura directa clásica.
-- Idempotente: si no hay instantánea no hace nada; la instantánea queda como *_reverted.
--
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261230040000';

DO $revert$
DECLARE
  g record;
BEGIN
  IF to_regclass('app_private.authenticated_writes_20261230_snapshot') IS NULL THEN
    RAISE NOTICE 'Sin instantánea de 20261230040000: nada que revertir';
    RETURN;
  END IF;

  FOR g IN SELECT obj, string_agg(privilege, ', ' ORDER BY privilege) AS privs
           FROM app_private.authenticated_writes_20261230_snapshot
           WHERE kind = 'table' AND to_regclass(obj) IS NOT NULL GROUP BY obj
  LOOP
    EXECUTE format('GRANT %s ON %s TO authenticated', g.privs, g.obj);
  END LOOP;

  FOR g IN SELECT obj, string_agg(privilege, ', ' ORDER BY privilege) AS privs
           FROM app_private.authenticated_writes_20261230_snapshot
           WHERE kind = 'default' GROUP BY obj
  LOOP
    EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE %s IN SCHEMA public GRANT %s ON TABLES TO authenticated',
                   g.obj, g.privs);
  END LOOP;

  DROP TABLE IF EXISTS app_private.authenticated_writes_20261230_snapshot_reverted;
  ALTER TABLE app_private.authenticated_writes_20261230_snapshot RENAME TO authenticated_writes_20261230_snapshot_reverted;
END
$revert$;

NOTIFY pgrst, 'reload schema';
