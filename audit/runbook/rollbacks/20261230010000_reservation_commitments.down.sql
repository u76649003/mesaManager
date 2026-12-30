-- Reversión de 20261230010000_reservation_commitments (#46 sobre main; antes 20261218000000 y 20261229040000).
-- Archiva asignaciones y claves en rollback_archive, quita disparadores y vuelve a las funciones de main 64b2406
-- (incluida ui_update_reservation de 20261229120000). Antes, detener los clientes que envían table_ids en ediciones.
-- Repetible (issue 58): se puede revertir, reaplicar y volver a revertir con rollback_archive ya creado, y
-- ejecutarla dos veces seguidas no falla. Cada ejecución archiva en tablas nuevas con sufijo de fecha y hora
-- (rollback_archive.alloc_<AAAAMMDD_HHMMSS_us>, rollback_archive.requests_<…>, también sus índices); no borra
-- archivos anteriores.
BEGIN;
SET LOCAL lock_timeout = '5s';
CREATE SCHEMA IF NOT EXISTS rollback_archive; REVOKE ALL ON SCHEMA rollback_archive FROM PUBLIC, anon, authenticated;
DO $archive$
DECLARE
  sfx text := to_char(clock_timestamp(), 'YYYYMMDD_HH24MISS_US');
  ix record;
BEGIN
  IF EXISTS (SELECT FROM information_schema.columns
             WHERE table_schema = 'public' AND table_name = 'reservations' AND column_name = 'assigned_tables') THEN
    EXECUTE format('CREATE TABLE rollback_archive.%I AS SELECT id, assigned_tables, assigned_capacity FROM public.reservations',
                   'alloc_' || sfx);
    EXECUTE format('REVOKE ALL ON rollback_archive.%I FROM PUBLIC, anon, authenticated', 'alloc_' || sfx);
  END IF;
  IF to_regclass('reservation_internal.requests') IS NOT NULL THEN
    -- Los índices (y la PK) viajan con la tabla: se renombran para no chocar con los de un archivo anterior.
    FOR ix IN SELECT c.relname FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
              WHERE i.indrelid = 'reservation_internal.requests'::regclass LOOP
      EXECUTE format('ALTER INDEX reservation_internal.%I RENAME TO %I', ix.relname, left(ix.relname, 30) || '_' || sfx);
    END LOOP;
    EXECUTE format('ALTER TABLE reservation_internal.requests RENAME TO %I', 'requests_' || sfx);
    EXECUTE format('ALTER TABLE reservation_internal.%I SET SCHEMA rollback_archive', 'requests_' || sfx);
    EXECUTE format('REVOKE ALL ON rollback_archive.%I FROM PUBLIC, anon, authenticated', 'requests_' || sfx);
  END IF;
END $archive$;
DROP TRIGGER IF EXISTS guard_booking ON public.reservations;
DROP TRIGGER IF EXISTS protect_members ON public.table_group_members;
DROP TRIGGER IF EXISTS protect_group_delete ON public.table_groups;
DROP FUNCTION IF EXISTS public.guard_booking();
DROP FUNCTION IF EXISTS public.guard_membership();
DROP TABLE IF EXISTS reservation_internal.allocation_edits;
CREATE OR REPLACE FUNCTION assistant_table_candidates(
  p_date DATE,
  p_time TIME,
  p_party_size INT,
  p_duration_minutes INT DEFAULT NULL,
  p_room_id UUID DEFAULT NULL,
  p_exclude_reservation_id UUID DEFAULT NULL
)
RETURNS TABLE(
  allocation_type TEXT,
  allocation_id UUID,
  room_id UUID,
  label TEXT,
  capacity INT,
  wasted_capacity INT
)
LANGUAGE plpgsql
SECURITY DEFINER
STABLE
SET search_path = public
AS $$
DECLARE
  v_tenant UUID := current_tenant_id();
  v_duration INT;
BEGIN
  IF v_tenant IS NULL THEN RAISE EXCEPTION 'not_authenticated'; END IF;
  IF p_party_size < 1 THEN RAISE EXCEPTION 'invalid_party_size'; END IF;
  SELECT COALESCE(p_duration_minutes, default_reservation_duration, 90)
    INTO v_duration FROM tenants WHERE id = v_tenant;
  IF v_duration < 15 OR v_duration > 720 THEN RAISE EXCEPTION 'invalid_duration'; END IF;

  RETURN QUERY
  WITH active_reservations AS (
    SELECT r.table_id, r.group_id
    FROM reservations r
    WHERE r.tenant_id = v_tenant
      AND r.date = p_date
      AND r.status NOT IN ('cancelled', 'no_show', 'completed')
      AND (p_exclude_reservation_id IS NULL OR r.id <> p_exclude_reservation_id)
      AND p_time < r.time + make_interval(mins => r.duration_minutes)
      AND r.time < p_time + make_interval(mins => v_duration)
  ), blocked_tables AS (
    SELECT ar.table_id AS table_id FROM active_reservations ar WHERE ar.table_id IS NOT NULL
    UNION
    SELECT gm.table_id FROM active_reservations ar
      JOIN table_group_members gm ON gm.group_id = ar.group_id
    UNION
    SELECT gm.table_id FROM active_reservations ar
      JOIN table_group_members gm ON gm.group_id IN (
        SELECT gm2.group_id FROM table_group_members gm2 WHERE gm2.table_id = ar.table_id
      )
  ), singles AS (
    SELECT 'table'::TEXT allocation_type, t.id allocation_id, t.room_id,
           t.label, tt.capacity::INT capacity
    FROM tables t
    JOIN rooms ro ON ro.id = t.room_id AND ro.tenant_id = v_tenant
    JOIN table_types tt ON tt.id = t.table_type_id
    WHERE t.is_active AND ro.is_active AND t.status <> 'blocked'
      AND (p_room_id IS NULL OR t.room_id = p_room_id)
      AND tt.capacity >= p_party_size
      AND NOT EXISTS (SELECT 1 FROM blocked_tables bt WHERE bt.table_id = t.id)
  ), groups AS (
    SELECT 'group'::TEXT allocation_type, g.id allocation_id, g.room_id,
           COALESCE(g.label, string_agg(t.label, ' + ' ORDER BY t.label)) label,
           sum(tt.capacity)::INT capacity
    FROM table_groups g
    JOIN rooms ro ON ro.id = g.room_id AND ro.tenant_id = v_tenant
    JOIN table_group_members gm ON gm.group_id = g.id
    JOIN tables t ON t.id = gm.table_id AND t.is_active AND t.status <> 'blocked'
    JOIN table_types tt ON tt.id = t.table_type_id
    WHERE g.is_active AND ro.is_active
      AND (p_room_id IS NULL OR g.room_id = p_room_id)
      AND NOT EXISTS (SELECT 1 FROM blocked_tables bt WHERE bt.table_id = t.id)
    GROUP BY g.id, g.room_id, g.label
    HAVING sum(tt.capacity) >= p_party_size
  )
  SELECT c.allocation_type, c.allocation_id, c.room_id, c.label, c.capacity,
         c.capacity - p_party_size
  FROM (SELECT * FROM singles UNION ALL SELECT * FROM groups) c
  ORDER BY c.capacity - p_party_size, CASE WHEN c.allocation_type = 'table' THEN 0 ELSE 1 END, c.label;
END;
$$;

REVOKE ALL ON FUNCTION assistant_table_candidates(DATE, TIME, INT, INT, UUID, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION assistant_table_candidates(DATE, TIME, INT, INT, UUID, UUID) TO authenticated;

CREATE OR REPLACE FUNCTION assistant_execute_reservation(p_operation JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_tenant UUID := current_tenant_id();
  v_user UUID := auth.uid();
  v_action TEXT := p_operation->>'action';
  v_reservation reservations%ROWTYPE;
  v_candidate RECORD;
  v_id UUID;
  v_date DATE;
  v_time TIME;
  v_party INT;
  v_duration INT;
BEGIN
  IF v_tenant IS NULL OR current_user_role() NOT IN ('owner', 'manager', 'waiter') THEN
    RAISE EXCEPTION 'not_authorized';
  END IF;
  -- Serialize assistant allocation decisions per tenant and date.
  PERFORM pg_advisory_xact_lock(hashtextextended(v_tenant::TEXT || ':' || COALESCE(p_operation->>'date', ''), 0));

  IF v_action = 'create_reservation' THEN
    v_date := (p_operation->>'date')::DATE;
    v_time := (p_operation->>'time')::TIME;
    v_party := (p_operation->>'party_size')::INT;
    SELECT COALESCE((p_operation->>'duration_minutes')::INT, default_reservation_duration, 90)
      INTO v_duration FROM tenants WHERE id = v_tenant;
    SELECT * INTO v_candidate FROM assistant_table_candidates(
      v_date, v_time, v_party, v_duration, NULLIF(p_operation->>'room_id', '')::UUID, NULL
    ) c
    WHERE NULLIF(p_operation->>'table_id', '') IS NULL
       OR (c.allocation_type = 'table' AND c.allocation_id = (p_operation->>'table_id')::UUID)
    LIMIT 1;
    IF v_candidate.allocation_id IS NULL THEN RAISE EXCEPTION 'no_availability'; END IF;
    INSERT INTO reservations(
      tenant_id, room_id, table_id, group_id, guest_name, guest_phone, guest_email,
      party_size, date, time, duration_minutes, status, notes
    ) VALUES (
      v_tenant, v_candidate.room_id,
      CASE WHEN v_candidate.allocation_type = 'table' THEN v_candidate.allocation_id END,
      CASE WHEN v_candidate.allocation_type = 'group' THEN v_candidate.allocation_id END,
      trim(p_operation->>'guest_name'), NULLIF(trim(p_operation->>'guest_phone'), ''),
      NULLIF(trim(p_operation->>'guest_email'), ''), v_party, v_date, v_time, v_duration,
      'confirmed', NULLIF(trim(p_operation->>'notes'), '')
    ) RETURNING * INTO v_reservation;
    v_id := v_reservation.id;
  ELSE
    v_id := (p_operation->>'reservation_id')::UUID;
    SELECT * INTO v_reservation FROM reservations
      WHERE id = v_id AND tenant_id = v_tenant FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'reservation_not_found'; END IF;

    IF v_action = 'cancel_reservation' THEN
      IF v_reservation.status IN ('completed', 'cancelled') THEN RAISE EXCEPTION 'invalid_reservation_status'; END IF;
      UPDATE reservations SET status = 'cancelled' WHERE id = v_id RETURNING * INTO v_reservation;
    ELSIF v_action = 'seat_reservation' THEN
      IF v_reservation.status IN ('completed', 'cancelled', 'no_show') THEN RAISE EXCEPTION 'invalid_reservation_status'; END IF;
      IF v_reservation.table_id IS NULL AND v_reservation.group_id IS NULL THEN RAISE EXCEPTION 'reservation_has_no_table'; END IF;
      UPDATE reservations SET status = 'seated' WHERE id = v_id RETURNING * INTO v_reservation;
      IF v_reservation.table_id IS NOT NULL THEN
        UPDATE tables SET status = 'occupied', occupied_since = now(), current_reservation_id = v_id
        WHERE id = v_reservation.table_id
          AND room_id IN (SELECT id FROM rooms WHERE tenant_id = v_tenant);
      ELSE
        UPDATE tables SET status = 'occupied', occupied_since = now(), current_reservation_id = v_id
        WHERE id IN (SELECT table_id FROM table_group_members WHERE group_id = v_reservation.group_id)
          AND room_id IN (SELECT id FROM rooms WHERE tenant_id = v_tenant);
      END IF;
    ELSIF v_action = 'update_reservation' THEN
      v_date := COALESCE(NULLIF(p_operation->>'date', '')::DATE, v_reservation.date);
      v_time := COALESCE(NULLIF(p_operation->>'time', '')::TIME, v_reservation.time);
      v_party := COALESCE(NULLIF(p_operation->>'party_size', '')::INT, v_reservation.party_size);
      v_duration := COALESCE(NULLIF(p_operation->>'duration_minutes', '')::INT, v_reservation.duration_minutes);
      SELECT * INTO v_candidate FROM assistant_table_candidates(
        v_date, v_time, v_party, v_duration,
        COALESCE(NULLIF(p_operation->>'room_id', '')::UUID, v_reservation.room_id), v_id
      ) LIMIT 1;
      IF v_candidate.allocation_id IS NULL THEN RAISE EXCEPTION 'no_availability'; END IF;
      UPDATE reservations SET
        guest_name = COALESCE(NULLIF(trim(p_operation->>'guest_name'), ''), guest_name),
        party_size = v_party, date = v_date, time = v_time, duration_minutes = v_duration,
        room_id = v_candidate.room_id,
        table_id = CASE WHEN v_candidate.allocation_type = 'table' THEN v_candidate.allocation_id END,
        group_id = CASE WHEN v_candidate.allocation_type = 'group' THEN v_candidate.allocation_id END
      WHERE id = v_id RETURNING * INTO v_reservation;
    ELSIF v_action = 'require_prepayment' THEN
      IF COALESCE((p_operation->>'amount')::NUMERIC, 0) <= 0 THEN RAISE EXCEPTION 'invalid_amount'; END IF;
      UPDATE reservations SET is_prepayment = true,
        prepayment_amount = (p_operation->>'amount')::NUMERIC,
        prepayment_reason = COALESCE(NULLIF(trim(p_operation->>'reason'), ''), 'Garantía de reserva'),
        payment_status = 'pending', status = 'pending'
      WHERE id = v_id RETURNING * INTO v_reservation;
    ELSE
      RAISE EXCEPTION 'unsupported_action';
    END IF;
  END IF;

  INSERT INTO reservation_logs(reservation_id, user_id, event, payload)
  VALUES (v_id, v_user, 'assistant_' || v_action, p_operation - 'guest_phone' - 'guest_email');
  RETURN jsonb_build_object(
    'id', v_reservation.id, 'reservation_number', v_reservation.reservation_number,
    'status', v_reservation.status, 'table_id', v_reservation.table_id,
    'group_id', v_reservation.group_id
  );
END;
$$;

REVOKE ALL ON FUNCTION assistant_execute_reservation(JSONB) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION assistant_execute_reservation(JSONB) TO authenticated;
-- The UPDATE policy scopes rows to the tenant but does not restrict transitions.
-- Keep direct UPDATE unavailable. Use the same active staff roles as the UI RPC.
CREATE OR REPLACE FUNCTION public.ui_transition_reservation(
  p_id uuid, p_status text, p_table_id uuid DEFAULT NULL
) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  changed record;
  desks uuid[];
  affected integer;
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
  RETURNING r.id, r.tenant_id, r.room_id, r.table_id, r.group_id INTO changed;

  -- Do not reveal whether the id exists outside this tenant.
  IF NOT FOUND THEN
    RAISE EXCEPTION 'reservation_transition_rejected' USING ERRCODE = '42501';
  END IF;
  IF p_status = 'seated' THEN
    IF changed.table_id IS NOT NULL THEN
      desks := ARRAY[changed.table_id];
    ELSE
      SELECT array_agg(member.table_id) INTO desks
      FROM public.table_groups AS g
      JOIN public.rooms AS room ON room.id = g.room_id
      JOIN public.table_group_members AS member ON member.group_id = g.id
      WHERE g.id = changed.group_id AND g.is_active
        AND room.tenant_id = changed.tenant_id
        AND (changed.room_id IS NULL OR changed.room_id = room.id);
    END IF;

    -- One conditional write locks the targets. If any table is unavailable,
    -- raising rolls back the entire group and the preceding reservation update.
    UPDATE public.tables AS desk
    SET status = 'occupied', occupied_since = now(), current_reservation_id = changed.id
    FROM public.rooms AS room
    WHERE desk.id = ANY(desks) AND desk.is_active
      AND room.id = desk.room_id AND room.tenant_id = changed.tenant_id
      AND (changed.room_id IS NULL OR changed.room_id = room.id)
      AND desk.status IN ('available', 'reserved')
      AND (desk.current_reservation_id IS NULL OR desk.current_reservation_id = changed.id);
    GET DIAGNOSTICS affected = ROW_COUNT;
    IF affected = 0 OR affected <> cardinality(desks) THEN
      RAISE EXCEPTION 'reservation_transition_rejected' USING ERRCODE = '42501';
    END IF;
  ELSIF p_status = 'completed' THEN
    -- Match the web release flow. Never release a table since reassigned.
    UPDATE public.tables AS desk
    SET status = 'cleaning', occupied_since = NULL, current_reservation_id = NULL
    FROM public.rooms AS room
    WHERE desk.current_reservation_id = changed.id AND desk.status = 'occupied'
      AND room.id = desk.room_id AND room.tenant_id = changed.tenant_id;
  END IF;
  RETURN changed.id;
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
-- ui_update_reservation tal como la deja 20261229120000 (#49).
CREATE OR REPLACE FUNCTION public.ui_update_reservation(p_id uuid, p_data jsonb)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.current_tenant_id();
  d jsonb := COALESCE(p_data, '{}'::jsonb);
  cur public.reservations%ROWTYPE;
  nxt public.reservations%ROWTYPE;
BEGIN
  IF tenant IS NULL OR COALESCE(public.current_user_role(), '') NOT IN ('owner', 'manager', 'waiter') THEN
    RAISE EXCEPTION 'reservation_forbidden' USING ERRCODE = '42501';
  END IF;
  IF jsonb_typeof(d) <> 'object' THEN
    RAISE EXCEPTION 'reservation_invalid' USING ERRCODE = '22023';
  END IF;

  SELECT * INTO cur FROM public.reservations AS r
  WHERE r.id = p_id AND r.tenant_id = tenant
  FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'reservation_forbidden' USING ERRCODE = '42501';
  END IF;

  nxt := cur;
  IF d ? 'room_id'   THEN nxt.room_id   := NULLIF(d->>'room_id', '')::uuid; END IF;
  IF d ? 'table_id'  THEN nxt.table_id  := NULLIF(d->>'table_id', '')::uuid; END IF;
  IF d ? 'group_id'  THEN nxt.group_id  := NULLIF(d->>'group_id', '')::uuid; END IF;
  IF d ? 'shift_id'  THEN nxt.shift_id  := NULLIF(d->>'shift_id', '')::uuid; END IF;
  IF d ? 'waiter_id' THEN nxt.waiter_id := NULLIF(d->>'waiter_id', '')::uuid; END IF;
  IF d ? 'guest_name'  THEN nxt.guest_name  := btrim(d->>'guest_name'); END IF;
  IF d ? 'guest_phone' THEN nxt.guest_phone := NULLIF(btrim(d->>'guest_phone'), ''); END IF;
  IF d ? 'guest_email' THEN nxt.guest_email := NULLIF(btrim(d->>'guest_email'), ''); END IF;
  IF d ? 'party_size'  THEN nxt.party_size  := (d->>'party_size')::int; END IF;
  IF d ? 'date'        THEN nxt.date        := (d->>'date')::date; END IF;
  IF d ? 'time'        THEN nxt.time        := (d->>'time')::time; END IF;
  IF d ? 'duration_minutes' THEN nxt.duration_minutes := (d->>'duration_minutes')::int; END IF;
  IF d ? 'status'         THEN nxt.status         := d->>'status'; END IF;
  IF d ? 'notes'          THEN nxt.notes          := NULLIF(btrim(d->>'notes'), ''); END IF;
  IF d ? 'internal_notes' THEN nxt.internal_notes := NULLIF(btrim(d->>'internal_notes'), ''); END IF;
  IF d ? 'send_email'        THEN nxt.send_email        := COALESCE((d->>'send_email')::boolean, false); END IF;
  IF d ? 'is_prepayment'     THEN nxt.is_prepayment     := COALESCE((d->>'is_prepayment')::boolean, false); END IF;
  IF d ? 'prepayment_amount' THEN nxt.prepayment_amount := COALESCE(NULLIF(d->>'prepayment_amount', '')::numeric, 0); END IF;
  IF d ? 'prepayment_reason' THEN nxt.prepayment_reason := NULLIF(btrim(d->>'prepayment_reason'), ''); END IF;
  IF d ? 'payment_status'    THEN nxt.payment_status    := COALESCE(NULLIF(d->>'payment_status', ''), 'no_payment_required'); END IF;
  IF d ? 'payment_method'    THEN nxt.payment_method    := NULLIF(d->>'payment_method', ''); END IF;
  IF d ? 'bizum_phone'       THEN nxt.bizum_phone       := NULLIF(btrim(d->>'bizum_phone'), ''); END IF;
  IF d ? 'bizum_name'        THEN nxt.bizum_name        := NULLIF(btrim(d->>'bizum_name'), ''); END IF;

  IF COALESCE(nxt.guest_name, '') = ''
     OR nxt.party_size IS NULL OR nxt.party_size < 1
     OR nxt.date IS NULL OR nxt.time IS NULL
     OR nxt.status IS NULL
     OR nxt.status NOT IN ('pending', 'confirmed', 'seated', 'completed', 'cancelled', 'no_show')
     OR nxt.prepayment_amount < 0
     OR (d ? 'duration_minutes' AND (nxt.duration_minutes IS NULL OR nxt.duration_minutes NOT BETWEEN 15 AND 720)) THEN
    RAISE EXCEPTION 'reservation_invalid' USING ERRCODE = '22023';
  END IF;

  IF NOT app_private.reservation_refs_ok(tenant, nxt.room_id, nxt.table_id, nxt.group_id, nxt.shift_id, nxt.waiter_id) THEN
    RAISE EXCEPTION 'reservation_forbidden' USING ERRCODE = '42501';
  END IF;

  IF (nxt.table_id IS NOT NULL OR nxt.group_id IS NOT NULL)
     AND nxt.status NOT IN ('cancelled', 'no_show', 'completed')
     AND (nxt.table_id IS DISTINCT FROM cur.table_id
          OR nxt.group_id IS DISTINCT FROM cur.group_id
          OR nxt.date <> cur.date OR nxt.time <> cur.time
          OR nxt.duration_minutes <> cur.duration_minutes
          OR cur.status IN ('cancelled', 'no_show', 'completed')) THEN
    -- Mismo bloqueo que ui_create_reservation: serializa altas y ediciones
    -- del mismo restaurante y fecha.
    PERFORM pg_advisory_xact_lock(hashtextextended(tenant::text || ':' || nxt.date::text, 0));

    IF nxt.table_id IS NOT NULL AND EXISTS (
      SELECT 1 FROM public.reservations AS r
      WHERE r.tenant_id = tenant AND r.id <> cur.id
        AND r.table_id = nxt.table_id
        AND r.date = nxt.date
        AND r.status NOT IN ('cancelled', 'no_show', 'completed')
        AND nxt.time < r.time + make_interval(mins => r.duration_minutes)
        AND r.time < nxt.time + make_interval(mins => nxt.duration_minutes)
    ) THEN
      RAISE EXCEPTION 'table_conflict';
    END IF;

    IF nxt.group_id IS NOT NULL AND EXISTS (
      SELECT 1 FROM public.reservations AS r
      JOIN public.table_group_members AS gm ON gm.table_id = r.table_id
      WHERE r.tenant_id = tenant AND r.id <> cur.id
        AND gm.group_id = nxt.group_id
        AND r.date = nxt.date
        AND r.status NOT IN ('cancelled', 'no_show', 'completed')
        AND nxt.time < r.time + make_interval(mins => r.duration_minutes)
        AND r.time < nxt.time + make_interval(mins => nxt.duration_minutes)
    ) THEN
      RAISE EXCEPTION 'table_conflict';
    END IF;
  END IF;

  UPDATE public.reservations AS r
  SET room_id = nxt.room_id, table_id = nxt.table_id, group_id = nxt.group_id,
      shift_id = nxt.shift_id, waiter_id = nxt.waiter_id,
      guest_name = nxt.guest_name, guest_phone = nxt.guest_phone, guest_email = nxt.guest_email,
      party_size = nxt.party_size, date = nxt.date, time = nxt.time,
      duration_minutes = nxt.duration_minutes, status = nxt.status,
      notes = nxt.notes, internal_notes = nxt.internal_notes,
      send_email = nxt.send_email, is_prepayment = nxt.is_prepayment,
      prepayment_amount = nxt.prepayment_amount, prepayment_reason = nxt.prepayment_reason,
      payment_status = nxt.payment_status, payment_method = nxt.payment_method,
      bizum_phone = nxt.bizum_phone, bizum_name = nxt.bizum_name
  WHERE r.id = cur.id
  RETURNING r.* INTO nxt;

  RETURN to_jsonb(nxt);
EXCEPTION
  WHEN invalid_text_representation OR numeric_value_out_of_range
       OR invalid_datetime_format OR datetime_field_overflow
       OR string_data_right_truncation THEN
    RAISE EXCEPTION 'reservation_invalid' USING ERRCODE = '22023';
END;
$$;

REVOKE ALL ON FUNCTION public.ui_update_reservation(uuid, jsonb) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.ui_update_reservation(uuid, jsonb) TO authenticated;

DROP FUNCTION IF EXISTS reservation_internal.execute_request(jsonb,boolean);
DROP FUNCTION IF EXISTS reservation_internal.voice(jsonb);
DROP FUNCTION IF EXISTS reservation_internal.create_ui(jsonb);
DROP FUNCTION IF EXISTS reservation_internal.resolve_group(uuid,uuid,jsonb);
DROP FUNCTION IF EXISTS reservation_internal.validate_staff_refs(uuid,uuid,uuid);
DROP SCHEMA IF EXISTS reservation_internal;
DROP INDEX IF EXISTS public.reservations_active_desks;
ALTER TABLE public.reservations DROP COLUMN IF EXISTS assigned_tables, DROP COLUMN IF EXISTS assigned_capacity;
NOTIFY pgrst, 'reload schema';
COMMIT;
