-- Borrar reservas desde la web sin DELETE directo en public.reservations.
-- useReservationStore.removeReservation hacía .delete() con la sesión del
-- usuario: depende del grant DELETE por defecto de Supabase y, si falla, el
-- error se perdía (solo console.error). Junto con ui_update_reservation
-- (20261229120000) y ui_create_reservation, la web ya no necesita INSERT,
-- UPDATE ni DELETE directos en reservations.
--
-- ui_delete_reservation(p_id) → id borrado.
--   · Solo owner, manager y waiter del restaurante de la reserva (los mismos
--     que pueden crearla y editarla). Otra reserva o inexistente: 42501.
--   · Si una mesa la tenía como reserva en curso (sentada), la mesa pasa a
--     'cleaning' sin reserva, igual que al completar en ui_transition_reservation.
--     Antes el ON DELETE SET NULL dejaba la mesa 'occupied' sin reserva.
-- Reversión: supabase/rollbacks/20261229130000_ui_delete_reservation.down.sql

CREATE FUNCTION public.ui_delete_reservation(p_id uuid)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.current_tenant_id();
  gone uuid;
BEGIN
  IF tenant IS NULL OR COALESCE(public.current_user_role(), '') NOT IN ('owner', 'manager', 'waiter') THEN
    RAISE EXCEPTION 'reservation_forbidden' USING ERRCODE = '42501';
  END IF;

  PERFORM 1 FROM public.reservations AS r
  WHERE r.id = p_id AND r.tenant_id = tenant
  FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'reservation_forbidden' USING ERRCODE = '42501';
  END IF;

  UPDATE public.tables AS desk
  SET status = 'cleaning', occupied_since = NULL, current_reservation_id = NULL
  WHERE desk.current_reservation_id = p_id AND desk.status = 'occupied';

  DELETE FROM public.reservations AS r
  WHERE r.id = p_id AND r.tenant_id = tenant
  RETURNING r.id INTO gone;

  RETURN gone;
END;
$$;

REVOKE ALL ON FUNCTION public.ui_delete_reservation(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.ui_delete_reservation(uuid) TO authenticated;

NOTIFY pgrst, 'reload schema';
