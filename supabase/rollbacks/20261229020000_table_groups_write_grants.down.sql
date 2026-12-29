-- Reversión de 20261229020000_table_groups_write_grants.sql.
-- Revoca solo los privilegios que authenticated no tenía antes de la migración,
-- según la instantánea, y deja la ACL de table_groups y table_group_members
-- como estaba. Idempotente: si no hay instantánea no hace nada.
--
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261229020000';

DO $revert$
DECLARE
  g record;
BEGIN
  IF to_regclass('app_private.group_grants_20261229_snapshot') IS NULL THEN
    RAISE NOTICE 'Sin instantánea de 20261229020000: nada que revertir';
    RETURN;
  END IF;

  FOR g IN SELECT tbl, privilege FROM app_private.group_grants_20261229_snapshot WHERE NOT had_before
  LOOP
    EXECUTE format('REVOKE %s ON %s FROM authenticated', g.privilege, g.tbl);
  END LOOP;

  DROP TABLE IF EXISTS app_private.group_grants_20261229_snapshot_reverted;
  ALTER TABLE app_private.group_grants_20261229_snapshot RENAME TO group_grants_20261229_snapshot_reverted;
END
$revert$;

NOTIFY pgrst, 'reload schema';
