-- The UPDATE policy scopes rows to the tenant but does not restrict transitions.
-- Keep direct UPDATE unavailable. Use the same active staff roles as the UI RPC.
CREATE FUNCTION public.ui_transition_reservation(
  p_id uuid, p_status text, p_table_id uuid DEFAULT NULL
) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  changed_id uuid;
BEGIN
  UPDATE public.reservations AS r
  SET status = p_status
  WHERE r.id = p_id
    AND EXISTS (
      SELECT 1 FROM public.user_profiles AS staff
      WHERE staff.id = auth.uid() AND staff.tenant_id = r.tenant_id
        AND staff.is_active AND staff.role IN ('owner', 'manager', 'waiter')
    )
    AND (p_table_id IS NULL OR r.table_id = p_table_id)
    AND (
      (r.status = 'pending' AND p_status IN ('confirmed', 'seated', 'cancelled'))
      OR (r.status = 'confirmed' AND p_status IN ('seated', 'cancelled'))
      OR (r.status = 'seated' AND p_status = 'completed')
    )
  RETURNING r.id INTO changed_id;

  -- Do not reveal whether the id exists outside this tenant.
  IF NOT FOUND THEN
    RAISE EXCEPTION 'reservation_transition_rejected' USING ERRCODE = '42501';
  END IF;
  RETURN changed_id;
END;
$$;

REVOKE ALL ON FUNCTION public.ui_transition_reservation(uuid, text, uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.ui_transition_reservation(uuid, text, uuid) TO authenticated;

-- Reinstall the unchanged JSONB contract with a fail-closed role check.
-- current_user_role() returns NULL for inactive staff, so NOT IN alone is insufficient.
CREATE OR REPLACE FUNCTION ui_create_reservation(p_data JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_tenant   UUID := current_tenant_id();
  v_table_id UUID := NULLIF(p_data->>'table_id', '')::UUID;
  v_group_id UUID := NULLIF(p_data->>'group_id', '')::UUID;
  v_date     DATE := (p_data->>'date')::DATE;
  v_time     TIME := (p_data->>'time')::TIME;
  v_duration INT  := COALESCE(NULLIF(p_data->>'duration_minutes', '')::INT, 90);
  v_result   reservations%ROWTYPE;
BEGIN
  IF v_tenant IS NULL THEN RAISE EXCEPTION 'not_authenticated'; END IF;
  IF COALESCE(current_user_role(), '') NOT IN ('owner', 'manager', 'waiter') THEN
    RAISE EXCEPTION 'not_authorized';
  END IF;

  -- Serializar inserciones que afecten al mismo tenant y fecha
  IF v_table_id IS NOT NULL OR v_group_id IS NOT NULL THEN
    PERFORM pg_advisory_xact_lock(
      hashtextextended(v_tenant::TEXT || ':' || v_date::TEXT, 0)
    );

    -- Verificar solapamiento para mesa individual
    IF v_table_id IS NOT NULL AND EXISTS (
      SELECT 1 FROM reservations r
      WHERE r.tenant_id = v_tenant
        AND r.table_id  = v_table_id
        AND r.date      = v_date
        AND r.status NOT IN ('cancelled', 'no_show', 'completed')
        AND v_time < r.time + make_interval(mins => r.duration_minutes)
        AND r.time < v_time + make_interval(mins => v_duration)
    ) THEN
      RAISE EXCEPTION 'table_conflict';
    END IF;

    -- Verificar solapamiento para grupo de mesas
    IF v_group_id IS NOT NULL AND EXISTS (
      SELECT 1 FROM reservations r
      JOIN table_group_members gm ON gm.table_id = r.table_id
      WHERE r.tenant_id  = v_tenant
        AND gm.group_id  = v_group_id
        AND r.date       = v_date
        AND r.status NOT IN ('cancelled', 'no_show', 'completed')
        AND v_time < r.time + make_interval(mins => r.duration_minutes)
        AND r.time < v_time + make_interval(mins => v_duration)
    ) THEN
      RAISE EXCEPTION 'table_conflict';
    END IF;
  END IF;

  INSERT INTO reservations (
    tenant_id, room_id, table_id, group_id, shift_id, waiter_id,
    guest_name, guest_phone, guest_email,
    party_size, date, time, duration_minutes,
    status, notes, internal_notes,
    send_email,
    is_prepayment, prepayment_amount, prepayment_reason,
    payment_status, payment_method, bizum_phone, bizum_name
  ) VALUES (
    v_tenant,
    NULLIF(p_data->>'room_id',    '')::UUID,
    v_table_id,
    v_group_id,
    NULLIF(p_data->>'shift_id',   '')::UUID,
    NULLIF(p_data->>'waiter_id',  '')::UUID,
    trim(p_data->>'guest_name'),
    NULLIF(trim(p_data->>'guest_phone'),  ''),
    NULLIF(trim(p_data->>'guest_email'),  ''),
    (p_data->>'party_size')::INT,
    v_date,
    v_time,
    v_duration,
    COALESCE(NULLIF(p_data->>'status', ''), 'confirmed'),
    NULLIF(trim(p_data->>'notes'),            ''),
    NULLIF(trim(p_data->>'internal_notes'),   ''),
    COALESCE((p_data->>'send_email')::BOOLEAN,     false),
    COALESCE((p_data->>'is_prepayment')::BOOLEAN,  false),
    COALESCE(NULLIF(p_data->>'prepayment_amount',  '')::NUMERIC, 0),
    NULLIF(trim(p_data->>'prepayment_reason'), ''),
    COALESCE(NULLIF(p_data->>'payment_status',  ''), 'no_payment_required'),
    NULLIF(p_data->>'payment_method', ''),
    NULLIF(trim(p_data->>'bizum_phone'), ''),
    NULLIF(trim(p_data->>'bizum_name'),  '')
  )
  RETURNING * INTO v_result;

  RETURN to_jsonb(v_result);
END;
$$;

REVOKE ALL ON FUNCTION ui_create_reservation(JSONB) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ui_create_reservation(JSONB) TO authenticated;

NOTIFY pgrst, 'reload schema';
