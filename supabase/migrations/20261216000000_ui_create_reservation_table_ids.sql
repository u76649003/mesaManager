-- Migration: ui_create_reservation acepta table_ids (AND-005 C7)
--
-- El asistente de voz Android envía `table_ids` (array de UUID) cuando el usuario dicta
-- varias mesas («mesa 1 y 2»). La versión anterior de la RPC ignoraba ese campo, así que la
-- reserva se guardaba sin mesas. El esquema no tiene columna reservations.table_ids: el
-- modelo existente para varias mesas es group_id → table_groups / table_group_members
-- (igual que hace el formulario web con mergeTables). Sin cambio de esquema.
--
-- Reglas:
--   * table_ids con 1 elemento  → table_id.
--   * table_ids con 2+ elementos → se reutiliza un grupo activo con exactamente esas mesas o
--     se crea uno nuevo (label «1+2»), y se guarda group_id (table_id = NULL, como la web).
--   * Todas las mesas deben pertenecer al tenant (si no: invalid_table).
--   * Si llega group_id explícito, table_ids se ignora (compatibilidad con la web).
--   * Todo ocurre tras el pg_advisory_xact_lock y antes de las comprobaciones de solapamiento;
--     si hay table_conflict la transacción se aborta y el grupo creado se revierte.
--   * Solapamiento: ahora también detecta reservas guardadas por group_id (antes solo se
--     comparaba r.table_id, así que dos reservas de grupo sobre las mismas mesas no chocaban).

CREATE OR REPLACE FUNCTION ui_create_reservation(p_data JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_tenant    UUID := current_tenant_id();
  v_table_id  UUID := NULLIF(p_data->>'table_id', '')::UUID;
  v_group_id  UUID := NULLIF(p_data->>'group_id', '')::UUID;
  v_room_id   UUID := NULLIF(p_data->>'room_id',  '')::UUID;
  v_date      DATE := (p_data->>'date')::DATE;
  v_time      TIME := (p_data->>'time')::TIME;
  v_duration  INT  := COALESCE(NULLIF(p_data->>'duration_minutes', '')::INT, 90);
  v_table_ids UUID[];
  v_valid     INT;
  v_label     TEXT;
  v_result    reservations%ROWTYPE;
BEGIN
  IF v_tenant IS NULL THEN RAISE EXCEPTION 'not_authenticated'; END IF;
  IF current_user_role() NOT IN ('owner', 'manager', 'waiter') THEN
    RAISE EXCEPTION 'not_authorized';
  END IF;

  -- table_ids: array JSON de UUID (se ignoran vacíos y duplicados)
  IF jsonb_typeof(p_data->'table_ids') = 'array' THEN
    SELECT array_agg(DISTINCT x::UUID)
      INTO v_table_ids
      FROM jsonb_array_elements_text(p_data->'table_ids') AS x
     WHERE NULLIF(x, '') IS NOT NULL;
  END IF;

  -- Serializar inserciones que afecten al mismo tenant y fecha
  IF v_table_id IS NOT NULL OR v_group_id IS NOT NULL OR v_table_ids IS NOT NULL THEN
    PERFORM pg_advisory_xact_lock(
      hashtextextended(v_tenant::TEXT || ':' || v_date::TEXT, 0)
    );
  END IF;

  IF v_table_ids IS NOT NULL AND v_group_id IS NULL THEN
    SELECT count(*) INTO v_valid
      FROM tables t
      JOIN rooms r ON r.id = t.room_id
     WHERE t.id = ANY (v_table_ids)
       AND r.tenant_id = v_tenant;
    IF v_valid <> cardinality(v_table_ids) THEN
      RAISE EXCEPTION 'invalid_table';
    END IF;

    IF cardinality(v_table_ids) = 1 THEN
      v_table_id := v_table_ids[1];
    ELSE
      -- Reutilizar un grupo activo con exactamente las mismas mesas
      SELECT g.id INTO v_group_id
        FROM table_groups g
        JOIN rooms r ON r.id = g.room_id
       WHERE r.tenant_id = v_tenant
         AND g.is_active
         AND (SELECT array_agg(gm.table_id ORDER BY gm.table_id)
                FROM table_group_members gm WHERE gm.group_id = g.id)
             = (SELECT array_agg(u ORDER BY u) FROM unnest(v_table_ids) AS u)
       LIMIT 1;

      IF v_group_id IS NULL THEN
        SELECT string_agg(t.label, '+' ORDER BY t.label) INTO v_label
          FROM tables t WHERE t.id = ANY (v_table_ids);

        INSERT INTO table_groups (room_id, label, is_active)
        SELECT t.room_id, COALESCE(v_label, ''), true
          FROM tables t WHERE t.id = v_table_ids[1]
        RETURNING id INTO v_group_id;

        INSERT INTO table_group_members (group_id, table_id)
        SELECT v_group_id, u FROM unnest(v_table_ids) AS u;
      END IF;

      v_table_id := NULL;
    END IF;

    IF v_room_id IS NULL THEN
      SELECT t.room_id INTO v_room_id FROM tables t WHERE t.id = v_table_ids[1];
    END IF;
  END IF;

  -- Verificar solapamiento: cualquier reserva activa que ocupe alguna de las mesas pedidas,
  -- tanto si está guardada por table_id como por group_id (grupo con alguna mesa en común).
  IF v_table_id IS NOT NULL OR v_group_id IS NOT NULL THEN
    IF EXISTS (
      WITH wanted AS (
        SELECT v_table_id AS table_id WHERE v_table_id IS NOT NULL
        UNION
        SELECT gm.table_id FROM table_group_members gm WHERE gm.group_id = v_group_id
      )
      SELECT 1 FROM reservations r
      WHERE r.tenant_id = v_tenant
        AND r.date      = v_date
        AND r.status NOT IN ('cancelled', 'no_show', 'completed')
        AND v_time < r.time + make_interval(mins => r.duration_minutes)
        AND r.time < v_time + make_interval(mins => v_duration)
        AND (
          r.table_id IN (SELECT table_id FROM wanted)
          OR EXISTS (
            SELECT 1 FROM table_group_members gm2
            WHERE gm2.group_id = r.group_id
              AND gm2.table_id IN (SELECT table_id FROM wanted)
          )
        )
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

  RETURN to_jsonb(v_result);
END;
$$;

REVOKE ALL ON FUNCTION ui_create_reservation(JSONB) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ui_create_reservation(JSONB) TO authenticated;

NOTIFY pgrst, 'reload schema';
