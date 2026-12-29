-- Reversión de supabase/migrations/20261229010000_ui_create_reservation_overlap.sql
--
-- Manual, en una transacción:
--   psql "$DB_URL" -X -v ON_ERROR_STOP=1 -1 -f supabase/rollbacks/20261229010000_ui_create_reservation_overlap.down.sql
-- Restaura la definición exacta de public.ui_create_reservation(jsonb) guardada
-- antes de la migración (CREATE OR REPLACE conserva propietario y ACL). No toca
-- datos. Si la migración no llegó a modificar el RPC (modelo de PR #21
-- presente) no hay instantánea y no se hace nada.
-- Después, en un proyecto gestionado por la CLI:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261229010000';

DO $revert$
DECLARE
  previous text;
BEGIN
  IF to_regclass('app_private.overlap_20261229_snapshot') IS NULL THEN
    RAISE NOTICE 'ui_create_reservation_overlap: sin instantánea, nada que revertir';
    RETURN;
  END IF;
  SELECT def INTO previous FROM app_private.overlap_20261229_snapshot
  WHERE ident = 'public.ui_create_reservation(jsonb)';
  IF previous IS NOT NULL THEN
    EXECUTE previous;
  END IF;
  DROP TABLE IF EXISTS app_private.overlap_20261229_snapshot_reverted;
  ALTER TABLE app_private.overlap_20261229_snapshot RENAME TO overlap_20261229_snapshot_reverted;
END
$revert$;

NOTIFY pgrst, 'reload schema';
