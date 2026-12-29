-- Reversión de 20261229120000_ui_update_reservation.sql.
-- Quita el RPC de edición. No toca datos.
-- Ojo: la web (useReservationStore.updateReservation) llama a este RPC. Revertir
-- también el cliente o desplegar la versión anterior de la web; si no, editar
-- reservas, confirmar pagos y cambiar estados desde la web dará 404 (PGRST202).
--
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261229120000';

DROP FUNCTION IF EXISTS public.ui_update_reservation(uuid, jsonb);

NOTIFY pgrst, 'reload schema';
