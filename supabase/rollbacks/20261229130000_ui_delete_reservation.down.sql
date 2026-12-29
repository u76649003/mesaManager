-- Reversión de 20261229130000_ui_delete_reservation.sql.
-- Quita el RPC de borrado. No toca datos.
-- Ojo: la web (useReservationStore.removeReservation) llama a este RPC. Revertir
-- también el cliente o desplegar la versión anterior de la web; si no, borrar
-- reservas desde la web dará 404 (PGRST202).
--
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261229130000';

DROP FUNCTION IF EXISTS public.ui_delete_reservation(uuid);

NOTIFY pgrst, 'reload schema';
