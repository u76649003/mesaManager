-- AND-001 QA: Ocupar/Limpiar/Liberar returned 403 because the app PATCHed tables directly.
-- Manual service actions on a single table (Ocupar, Limpiar, Liberar).
-- authenticated has no UPDATE on tables; this is the only write path.
-- Seated reservations release their tables through ui_transition_reservation.
CREATE FUNCTION public.ui_set_table_status(p_id uuid, p_status text)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  desk record;
BEGIN
  -- Lock first so the checks below see the latest committed link.
  SELECT t.id, t.status, t.current_reservation_id, room.tenant_id INTO desk
  FROM public.tables AS t
  JOIN public.rooms AS room ON room.id = t.room_id
  WHERE t.id = p_id AND t.is_active
    AND EXISTS (
      SELECT 1 FROM public.user_profiles AS staff
      WHERE staff.id = auth.uid() AND staff.tenant_id = room.tenant_id
        AND staff.is_active AND staff.role IN ('owner', 'manager', 'waiter')
    )
  FOR UPDATE OF t;

  -- Same error for missing, foreign, inactive and invalid transitions.
  IF NOT FOUND OR NOT (
    (desk.status IN ('available', 'reserved') AND p_status = 'occupied'
      AND desk.current_reservation_id IS NULL)
    OR (desk.status = 'occupied' AND p_status IN ('cleaning', 'available'))
    OR (desk.status = 'cleaning' AND p_status = 'available')
  ) THEN
    RAISE EXCEPTION 'table_transition_rejected' USING ERRCODE = '42501';
  END IF;

  IF p_status IN ('cleaning', 'available') AND EXISTS (
    SELECT 1 FROM public.reservations AS r
    WHERE r.tenant_id = desk.tenant_id AND r.status = 'seated'
      AND (r.id = desk.current_reservation_id OR r.table_id = desk.id)
  ) THEN
    RAISE EXCEPTION 'table_has_seated_reservation' USING ERRCODE = '42501';
  END IF;

  UPDATE public.tables AS t
  SET status = p_status,
      occupied_since = CASE WHEN p_status = 'occupied' THEN now() END,
      current_reservation_id = NULL
  WHERE t.id = desk.id;
  RETURN desk.id;
END;
$$;

REVOKE ALL ON FUNCTION public.ui_set_table_status(uuid, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.ui_set_table_status(uuid, text) TO authenticated;

NOTIFY pgrst, 'reload schema';
