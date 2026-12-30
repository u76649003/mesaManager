-- ui_create_reservation: validación explícita de restaurante y soporte de table_ids.
-- Apilada sobre 20261230010000_reservation_commitments (#46 sobre main). Solo reemplaza
-- reservation_internal.create_ui; el resto (claves de petición, disparadores, voz) no cambia.
--
-- 1) La sala, las mesas y el grupo indicados deben pertenecer al restaurante del usuario.
--    Antes dependía solo del disparador guard_booking. Ahora se rechaza al principio con
--    invalid_room / invalid_table / invalid_group, sin crear grupos ni tocar filas.
-- 2) table_ids (o expected_table_ids, que tiene prioridad) con varias mesas reserva
--    TODAS: se reutiliza el grupo activo con exactamente esas mesas o se crea en la misma
--    transacción (resolve_group). Con una sola mesa equivale a table_id. Las mesas deben ser
--    de una misma sala del restaurante; si no se indica room_id, se toma la de las mesas.
--    Al terminar se comprueba que assigned_tables coincide con las mesas pedidas
--    (allocation_changed / PT409 si un grupo cambió entre la selección y la transacción).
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
  v_room_id  UUID := NULLIF(p_data->>'room_id', '')::UUID;
  v_date     DATE := (p_data->>'date')::DATE;
  v_time     TIME := (p_data->>'time')::TIME;
  v_duration INT  := COALESCE(NULLIF(p_data->>'duration_minutes', '')::INT, 90);
  v_ids      JSONB := COALESCE(NULLIF(p_data->'expected_table_ids', 'null'::jsonb),
                               NULLIF(p_data->'table_ids', 'null'::jsonb));
  v_desks    UUID[] := '{}';
  v_rooms    UUID[];
  v_found    INT;
  v_result   reservations%ROWTYPE;
BEGIN
  IF v_tenant IS NULL THEN RAISE EXCEPTION 'not_authenticated'; END IF;
  IF COALESCE(current_user_role(), '') NOT IN ('owner', 'manager', 'waiter') THEN
    RAISE EXCEPTION 'not_authorized';
  END IF;

  PERFORM reservation_internal.validate_staff_refs(v_tenant,
    NULLIF(p_data->>'shift_id','')::uuid,NULLIF(p_data->>'waiter_id','')::uuid);

  -- Sala del restaurante
  IF v_room_id IS NOT NULL AND NOT EXISTS (
    SELECT FROM rooms WHERE id = v_room_id AND tenant_id = v_tenant AND is_active
  ) THEN RAISE EXCEPTION 'invalid_room'; END IF;

  -- Mesas pedidas: table_ids / expected_table_ids, o table_id
  IF v_ids IS NOT NULL THEN
    IF jsonb_typeof(v_ids) <> 'array' THEN RAISE EXCEPTION 'invalid_table'; END IF;
    v_desks := ARRAY(SELECT DISTINCT x::uuid FROM jsonb_array_elements_text(v_ids) AS j(x) ORDER BY 1);
  END IF;
  IF cardinality(v_desks) = 0 AND v_table_id IS NOT NULL THEN v_desks := ARRAY[v_table_id]; END IF;
  IF v_table_id IS NOT NULL AND (cardinality(v_desks) <> 1 OR v_desks[1] <> v_table_id) THEN
    RAISE EXCEPTION 'invalid_table';
  END IF;

  IF cardinality(v_desks) > 0 THEN
    SELECT count(*), array_agg(DISTINCT t.room_id) INTO v_found, v_rooms
    FROM tables t JOIN rooms r ON r.id = t.room_id
    WHERE t.id = ANY(v_desks) AND r.tenant_id = v_tenant;
    IF v_found <> cardinality(v_desks) THEN RAISE EXCEPTION 'invalid_table'; END IF;
    IF cardinality(v_rooms) <> 1 OR (v_room_id IS NOT NULL AND v_rooms[1] <> v_room_id) THEN
      RAISE EXCEPTION 'invalid_table';
    END IF;
    v_room_id := COALESCE(v_room_id, v_rooms[1]);
    IF v_table_id IS NULL AND v_group_id IS NULL THEN
      IF cardinality(v_desks) = 1 THEN v_table_id := v_desks[1];
      ELSE v_group_id := reservation_internal.resolve_group(v_tenant, v_room_id, to_jsonb(v_desks));
      END IF;
    END IF;
  END IF;

  -- Grupo del restaurante (y de la sala indicada)
  IF v_group_id IS NOT NULL AND NOT EXISTS (
    SELECT FROM table_groups g JOIN rooms r ON r.id = g.room_id
    WHERE g.id = v_group_id AND r.tenant_id = v_tenant AND (v_room_id IS NULL OR g.room_id = v_room_id)
  ) THEN RAISE EXCEPTION 'invalid_group'; END IF;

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
    v_room_id,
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

  -- Un grupo puede haber cambiado entre la selección en el plano y esta transacción.
  IF v_ids IS NOT NULL AND v_result.assigned_tables IS DISTINCT FROM v_desks THEN
    RAISE EXCEPTION 'allocation_changed' USING ERRCODE = 'PT409';
  END IF;
  RETURN to_jsonb(v_result);
END;
$$;
REVOKE ALL ON FUNCTION reservation_internal.create_ui(jsonb) FROM PUBLIC, anon, authenticated;

NOTIFY pgrst, 'reload schema';
