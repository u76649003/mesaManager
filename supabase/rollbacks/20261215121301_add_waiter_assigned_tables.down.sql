-- Reversión de 20261215121301_add_waiter_assigned_tables.sql: no-op deliberado.
--
-- La columna waiters.assigned_tables existía en el remoto antes de este marcador,
-- y la migración no la crea ahí (IF NOT EXISTS). Borrarla perdería datos que no
-- añadió esta migración, así que la reversión NO hace DROP COLUMN.
--
-- Si se gestiona con la CLI de Supabase y hay que quitar solo el registro:
--   supabase migration repair --status reverted 20261215121301
-- Ojo: con el registro quitado, `supabase db push` vuelve a fallar por la versión
-- remota ausente en local mientras el fichero no esté en supabase/migrations.
DO $noop$ BEGIN
  RAISE NOTICE '20261215121301: reversión no-op; waiters.assigned_tables se conserva';
END $noop$;
