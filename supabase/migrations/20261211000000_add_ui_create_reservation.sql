-- Migration: ui_create_reservation
-- Protege la creación de reservas desde el formulario UI contra
-- doble-booking concurrente usando pg_advisory_xact_lock, igual que
-- assistant_execute_reservation. Sin cambio de esquema.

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
  IF current_user_role() NOT IN ('owner', 'manager', 'waiter') THEN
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
