-- Reversión de 20261230020000_ui_create_reservation_tables.sql: vuelve a la versión de
-- reservation_internal.create_ui de 20261230010000 (#46 sobre main). No toca datos: las reservas y los
-- grupos creados con table_ids se conservan.
--
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   supabase migration repair --status reverted 20261230020000
CREATE OR REPLACE FUNCTION reservation_internal.create_ui(p_data JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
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

  PERFORM reservation_internal.validate_staff_refs(v_tenant,
    NULLIF(p_data->>'shift_id','')::uuid,NULLIF(p_data->>'waiter_id','')::uuid);
  IF v_table_id IS NULL AND v_group_id IS NULL AND jsonb_array_length(NULLIF(p_data->'expected_table_ids','null'::jsonb))>1 THEN
    v_group_id:=reservation_internal.resolve_group(v_tenant,(p_data->>'room_id')::uuid,p_data->'expected_table_ids');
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

  -- A group may have changed between the floor selection and this transaction.
  IF p_data->>'expected_table_ids' IS NOT NULL AND
     v_result.assigned_tables IS DISTINCT FROM ARRAY(
       SELECT item::uuid FROM jsonb_array_elements_text(p_data->'expected_table_ids') AS x(item) ORDER BY item::uuid
     ) THEN RAISE EXCEPTION 'allocation_changed' USING ERRCODE='PT409'; END IF;
  RETURN to_jsonb(v_result);
END;
$$;
REVOKE ALL ON FUNCTION reservation_internal.create_ui(jsonb) FROM PUBLIC, anon, authenticated;

NOTIFY pgrst, 'reload schema';
