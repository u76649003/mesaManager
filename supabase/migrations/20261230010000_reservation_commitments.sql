-- AND-006 (#46 sobre main 64b2406, sustituye a #21/#46). Antes 20261218000000 y 20261229040000.
-- Va DESPUÉS de 20261229120000_ui_update_reservation (#49) y 20261229130000_ui_delete_reservation (#50)
-- porque amplía ui_update_reservation, que es la única RPC de edición de reservas.
--
-- Asignación física: assigned_tables/assigned_capacity fijados al asignar mesas; guard_booking impide
-- cambiarlos salvo desde una RPC de confianza que deja una marca de transacción en
-- reservation_internal.allocation_edits (esquema sin privilegios para anon/authenticated: un cliente no
-- puede fijarla). Las mesas sin tipo (capacidad desconocida) se pueden reservar; no se comprueba su aforo.
-- Keep the physical commitment independent of subsequent floor changes.
ALTER TABLE public.reservations
 ADD COLUMN assigned_tables uuid[] NOT NULL DEFAULT '{}',
 ADD COLUMN assigned_capacity int;

UPDATE public.reservations r SET assigned_tables = CASE
 WHEN r.table_id IS NOT NULL THEN ARRAY[r.table_id]
 ELSE ARRAY(SELECT table_id FROM public.table_group_members m WHERE m.group_id=r.group_id ORDER BY table_id) END
 WHERE table_id IS NOT NULL OR group_id IS NOT NULL;
UPDATE public.reservations r SET assigned_capacity = (
 SELECT CASE WHEN count(tt.capacity)=cardinality(r.assigned_tables) THEN sum(tt.capacity) END
 FROM public.tables t JOIN public.rooms ro ON ro.id=t.room_id AND ro.tenant_id=r.tenant_id
 JOIN public.table_types tt ON tt.id=t.table_type_id AND tt.tenant_id=r.tenant_id
 WHERE t.id=ANY(r.assigned_tables)
) WHERE cardinality(assigned_tables)>0;

CREATE INDEX reservations_active_desks ON public.reservations USING gin(assigned_tables)
 WHERE status NOT IN ('cancelled','no_show','completed');

CREATE FUNCTION public.guard_booking() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
DECLARE
 desks uuid[];
 seats int:=0;
 unknown boolean:=false;
 item record;
 n int:=0;
 zone uuid:=NEW.room_id;
 allocating boolean:=TG_OP='INSERT';
 moved boolean:=false;
BEGIN
 IF TG_OP='UPDATE' THEN
   moved:=(NEW.table_id,NEW.group_id,NEW.room_id) IS DISTINCT FROM (OLD.table_id,OLD.group_id,OLD.room_id);
   -- Se puede (re)asignar: una reserva viva aún sin mesas, o cualquier cambio hecho por una RPC de
   -- confianza que ha dejado la marca de esta transacción para esta reserva.
   allocating:=moved AND (
      (cardinality(OLD.assigned_tables)=0 AND OLD.table_id IS NULL AND OLD.group_id IS NULL
       AND OLD.status IN ('confirmed','pending'))
      OR EXISTS (SELECT FROM reservation_internal.allocation_edits e
                 WHERE e.xid=pg_current_xact_id() AND e.reservation_id=OLD.id));
   IF (NEW.tenant_id,NEW.assigned_tables,NEW.assigned_capacity)
      IS DISTINCT FROM (OLD.tenant_id,OLD.assigned_tables,OLD.assigned_capacity)
      OR (moved AND NOT allocating)
   THEN RAISE EXCEPTION 'immutable_allocation'; END IF;
   IF NOT allocating AND (NEW.party_size,NEW.date,NEW.time,NEW.duration_minutes) IS NOT DISTINCT FROM
      (OLD.party_size,OLD.date,OLD.time,OLD.duration_minutes)
      AND (OLD.status NOT IN ('cancelled','no_show','completed') OR NEW.status IN ('cancelled','no_show','completed'))
   THEN RETURN NEW; END IF;
 END IF;
 IF NEW.duration_minutes NOT BETWEEN 15 AND 720 THEN RAISE EXCEPTION 'invalid_duration'; END IF;
 IF NEW.party_size<1 THEN RAISE EXCEPTION 'invalid_party_size'; END IF;
 IF current_setting('transaction_isolation')<>'read committed' THEN RAISE EXCEPTION 'unsupported_isolation'; END IF;
 PERFORM pg_advisory_xact_lock(hashtextextended(NEW.tenant_id::text,42));
 IF allocating THEN
   IF zone IS NOT NULL AND NOT EXISTS (
     SELECT FROM public.rooms WHERE id=zone AND tenant_id=NEW.tenant_id AND is_active FOR SHARE
   ) THEN RAISE EXCEPTION 'invalid_room'; END IF;
   IF NEW.group_id IS NOT NULL THEN
     SELECT g.room_id INTO zone FROM public.table_groups g JOIN public.rooms ro ON ro.id=g.room_id
       WHERE g.id=NEW.group_id AND g.is_active AND ro.tenant_id=NEW.tenant_id FOR SHARE OF g,ro;
     IF NOT FOUND OR NEW.table_id IS NOT NULL OR zone<>NEW.room_id THEN RAISE EXCEPTION 'invalid_group'; END IF;
     desks:=ARRAY(SELECT table_id FROM public.table_group_members WHERE group_id=NEW.group_id ORDER BY table_id);
     IF cardinality(desks)=0 THEN RAISE EXCEPTION 'invalid_group'; END IF;
   ELSIF NEW.table_id IS NOT NULL THEN desks:=ARRAY[NEW.table_id];
   ELSE desks:='{}'; END IF;
   NEW.assigned_tables:=desks;
   NEW.assigned_capacity:=NULL;
 ELSE desks:=OLD.assigned_tables; END IF;
 IF cardinality(desks)=0 THEN
   IF NEW.table_id IS NOT NULL OR NEW.group_id IS NOT NULL THEN RAISE EXCEPTION 'invalid_group'; END IF;
   RETURN NEW;
 END IF;
 -- Mesas sin tipo: cuentan como válidas, pero con aforo desconocido (no se limita party_size).
 FOR item IN SELECT tt.id AS type_id, tt.capacity FROM public.tables t
   JOIN public.rooms ro ON ro.id=t.room_id AND ro.tenant_id=NEW.tenant_id
   LEFT JOIN public.table_types tt ON tt.id=t.table_type_id AND tt.tenant_id=NEW.tenant_id
   WHERE t.id=ANY(desks) AND (zone IS NULL OR t.room_id=zone) AND ro.is_active
     AND t.is_active AND t.status<>'blocked'
     AND (t.table_type_id IS NULL OR tt.capacity>0)
   ORDER BY t.id FOR SHARE OF t,ro
 LOOP
   IF item.type_id IS NULL THEN unknown:=true; ELSE seats:=seats+item.capacity; END IF;
   n:=n+1;
 END LOOP;
 IF allocating THEN NEW.assigned_capacity:=CASE WHEN unknown THEN NULL ELSE seats END; END IF;
 IF n<>cardinality(desks) THEN RAISE EXCEPTION 'capacity'; END IF;
 IF NOT unknown AND NEW.assigned_capacity IS NOT NULL
    AND NEW.party_size>least(seats,NEW.assigned_capacity) THEN RAISE EXCEPTION 'capacity'; END IF;
 IF NEW.status NOT IN ('cancelled','no_show','completed') AND EXISTS (
   SELECT FROM public.reservations r WHERE r.tenant_id=NEW.tenant_id AND r.id<>NEW.id
   AND r.status NOT IN ('cancelled','no_show','completed') AND r.assigned_tables && desks
   AND NEW.date+NEW.time < r.date+r.time+make_interval(mins=>r.duration_minutes)
   AND r.date+r.time < NEW.date+NEW.time+make_interval(mins=>NEW.duration_minutes)
 ) THEN RAISE EXCEPTION 'table_conflict'; END IF;
 RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION public.guard_booking() FROM PUBLIC,anon,authenticated;
CREATE TRIGGER guard_booking BEFORE INSERT OR UPDATE ON public.reservations
 FOR EACH ROW EXECUTE FUNCTION public.guard_booking();


CREATE FUNCTION public.guard_membership() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
DECLARE
 src uuid;
 dst uuid;
 desk uuid;
 removed uuid;
 tenant uuid;
BEGIN
 IF current_setting('transaction_isolation') <> 'read committed' THEN
   RAISE EXCEPTION 'unsupported_isolation';
 END IF;
 IF TG_TABLE_NAME='table_groups' THEN
   src:=OLD.id;
 ELSE
   IF TG_OP<>'INSERT' THEN src:=OLD.group_id; removed:=OLD.table_id; END IF;
   IF TG_OP<>'DELETE' THEN dst:=NEW.group_id; desk:=NEW.table_id; END IF;
   IF TG_OP='UPDATE' AND src=dst AND OLD.table_id=desk THEN RETURN NEW; END IF;
 END IF;
 FOR tenant IN
   SELECT DISTINCT ro.tenant_id FROM public.table_groups g JOIN public.rooms ro ON ro.id=g.room_id
   WHERE g.id IN(src,dst) ORDER BY 1
 LOOP
   PERFORM pg_advisory_xact_lock(hashtextextended(tenant::text,42));
 END LOOP;
 IF EXISTS (SELECT FROM public.reservations WHERE group_id=src AND (TG_TABLE_NAME='table_groups' OR removed=ANY(assigned_tables))
            AND status NOT IN ('cancelled','no_show','completed')) THEN
   RAISE EXCEPTION 'group_in_use';
 END IF;
 IF TG_OP='DELETE' THEN RETURN OLD; END IF;
 IF NOT EXISTS (SELECT FROM public.table_groups g JOIN public.tables t ON t.room_id=g.room_id
                WHERE g.id=dst AND t.id=desk) THEN RAISE EXCEPTION 'invalid_member'; END IF;
 IF EXISTS (
   SELECT FROM public.reservations a JOIN public.reservations b
   ON a.tenant_id=b.tenant_id AND a.id<>b.id
   WHERE a.group_id=dst AND a.status NOT IN ('cancelled','no_show','completed')
   AND b.status NOT IN ('cancelled','no_show','completed')
   AND a.date+a.time < b.date+b.time+make_interval(mins=>b.duration_minutes)
   AND b.date+b.time < a.date+a.time+make_interval(mins=>a.duration_minutes)
   AND (desk=ANY(b.assigned_tables) OR EXISTS (SELECT FROM public.table_group_members m WHERE m.group_id=b.group_id AND m.table_id=desk))
 ) THEN RAISE EXCEPTION 'table_conflict'; END IF;
 RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION public.guard_membership() FROM PUBLIC,anon,authenticated;
CREATE TRIGGER protect_members BEFORE INSERT OR UPDATE OR DELETE ON public.table_group_members
FOR EACH ROW EXECUTE FUNCTION public.guard_membership();
CREATE TRIGGER protect_group_delete BEFORE DELETE ON public.table_groups
FOR EACH ROW EXECUTE FUNCTION public.guard_membership();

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
  RETURNING r.id, r.tenant_id, r.room_id, r.table_id, r.group_id, r.assigned_tables INTO changed;

  -- Do not reveal whether the id exists outside this tenant.
  IF NOT FOUND THEN
    RAISE EXCEPTION 'reservation_transition_rejected' USING ERRCODE = '42501';
  END IF;
  IF p_status = 'seated' THEN
    desks := changed.assigned_tables;
    IF cardinality(desks)=0 THEN
      RAISE EXCEPTION 'reservation_transition_rejected' USING ERRCODE='42501';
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
SET search_path = public, pg_temp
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
    SELECT r.assigned_tables
    FROM reservations r
    WHERE r.tenant_id = v_tenant

      AND r.status NOT IN ('cancelled', 'no_show', 'completed')
      AND (p_exclude_reservation_id IS NULL OR r.id <> p_exclude_reservation_id)
      AND p_date+p_time < r.date+r.time + make_interval(mins => r.duration_minutes)
      AND r.date+r.time < p_date+p_time + make_interval(mins => v_duration)
  ), blocked_tables AS (
    SELECT unnest(ar.assigned_tables) AS table_id FROM active_reservations ar
  ), singles AS (
    SELECT 'table'::TEXT allocation_type, t.id allocation_id, t.room_id,
           t.label, tt.capacity::INT capacity
    FROM tables t
    JOIN rooms ro ON ro.id = t.room_id AND ro.tenant_id = v_tenant
    JOIN table_types tt ON tt.id = t.table_type_id AND tt.tenant_id=v_tenant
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
    JOIN tables t ON t.id = gm.table_id AND t.room_id=g.room_id AND t.is_active AND t.status <> 'blocked'
    JOIN table_types tt ON tt.id = t.table_type_id AND tt.tenant_id=v_tenant
    WHERE g.is_active AND ro.is_active
      AND (p_room_id IS NULL OR g.room_id = p_room_id)
    GROUP BY g.id, g.room_id, g.label
    HAVING sum(tt.capacity) >= p_party_size
      AND bool_and(NOT EXISTS (SELECT 1 FROM blocked_tables bt WHERE bt.table_id = t.id))
      AND count(*) = (SELECT count(*) FROM table_group_members all_members WHERE all_members.group_id=g.id)
  )
  SELECT c.allocation_type, c.allocation_id, c.room_id, c.label, c.capacity,
         c.capacity - p_party_size
  FROM (SELECT * FROM singles UNION ALL SELECT * FROM groups) c
  ORDER BY c.capacity - p_party_size, CASE WHEN c.allocation_type = 'table' THEN 0 ELSE 1 END, c.label;
END;
$$;

CREATE SCHEMA reservation_internal;
REVOKE ALL ON SCHEMA reservation_internal FROM PUBLIC, anon, authenticated;
-- Marca de reasignación: solo la escriben funciones SECURITY DEFINER (propietario postgres).
-- anon/authenticated no tienen USAGE en el esquema ni privilegios en la tabla: no pueden fijarla.
CREATE TABLE reservation_internal.allocation_edits (
 xid xid8 NOT NULL DEFAULT pg_current_xact_id(), reservation_id uuid NOT NULL,
 PRIMARY KEY (xid, reservation_id)
);
REVOKE ALL ON TABLE reservation_internal.allocation_edits FROM PUBLIC, anon, authenticated, service_role;
CREATE TABLE reservation_internal.requests (
 tenant uuid, actor uuid, request_id uuid, fingerprint bytea NOT NULL, result uuid,
 PRIMARY KEY(tenant, actor, request_id)
);
REVOKE ALL ON TABLE reservation_internal.requests FROM PUBLIC, anon, authenticated, service_role;
-- Validation and any new group are in the same transaction as the booking.
CREATE FUNCTION reservation_internal.validate_staff_refs(t uuid, shift_key uuid, waiter_key uuid)
RETURNS void LANGUAGE plpgsql SET search_path='' AS $$
BEGIN
 IF shift_key IS NOT NULL AND NOT EXISTS (
   SELECT FROM public.shifts WHERE id=shift_key AND tenant_id=t AND is_active FOR SHARE
 ) THEN RAISE EXCEPTION 'invalid_shift'; END IF;
 IF waiter_key IS NOT NULL AND NOT EXISTS (
   SELECT FROM public.waiters WHERE id=waiter_key AND tenant_id=t AND is_active FOR SHARE
 ) THEN RAISE EXCEPTION 'invalid_waiter'; END IF;
END $$;

CREATE FUNCTION reservation_internal.resolve_group(t uuid, zone uuid, ids jsonb)
RETURNS uuid LANGUAGE plpgsql SET search_path='' AS $$
DECLARE
 desks uuid[];
 chosen uuid;
 names text;
BEGIN
 PERFORM pg_advisory_xact_lock(hashtextextended(t::text,42));
 desks:=ARRAY(SELECT item::uuid FROM jsonb_array_elements_text(ids) x(item) ORDER BY item::uuid);
 IF cardinality(desks)<2 THEN RAISE EXCEPTION 'invalid_group'; END IF;
 SELECT string_agg(d.label,'+' ORDER BY d.id) INTO names
 FROM public.tables d JOIN public.rooms r ON r.id=d.room_id
 WHERE r.id=zone AND r.tenant_id=t AND r.is_active AND d.is_active AND d.id=ANY(desks)
 HAVING count(*)=cardinality(desks);
 IF NOT FOUND THEN RAISE EXCEPTION 'invalid_group'; END IF;
 SELECT g.id INTO chosen FROM public.table_groups g
 WHERE g.room_id=zone AND g.is_active AND desks=ARRAY(
   SELECT m.table_id FROM public.table_group_members m WHERE m.group_id=g.id ORDER BY m.table_id)
 ORDER BY g.id LIMIT 1 FOR SHARE;
 IF NOT FOUND THEN
   INSERT INTO public.table_groups(room_id,label) VALUES(zone,names) RETURNING id INTO chosen;
   INSERT INTO public.table_group_members(group_id,table_id) SELECT chosen,unnest(desks);
 END IF;
 RETURN chosen;
END $$;
CREATE FUNCTION reservation_internal.create_ui(p_data JSONB)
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
CREATE FUNCTION reservation_internal.voice(p_operation JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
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
      PERFORM public.ui_transition_reservation(v_id,'seated');
      v_reservation.status := 'seated';
    ELSIF v_action = 'update_reservation' THEN
      IF p_operation->>'seen' IS NOT NULL AND (p_operation->>'seen')::timestamptz IS DISTINCT FROM v_reservation.updated_at
      THEN RAISE EXCEPTION 'stale' USING ERRCODE='PT409'; END IF;
      v_date := COALESCE(NULLIF(p_operation->>'date', '')::DATE, v_reservation.date);
      v_time := COALESCE(NULLIF(p_operation->>'time', '')::TIME, v_reservation.time);
      v_party := COALESCE(NULLIF(p_operation->>'party_size', '')::INT, v_reservation.party_size);
      v_duration := COALESCE(NULLIF(p_operation->>'duration_minutes', '')::INT, v_reservation.duration_minutes);
      IF v_reservation.status NOT IN ('confirmed','pending') THEN RAISE EXCEPTION 'invalid_reservation_status'; END IF;
      UPDATE reservations SET
        guest_name = COALESCE(NULLIF(trim(p_operation->>'guest_name'), ''), guest_name),
        party_size = v_party, date = v_date, time = v_time, duration_minutes = v_duration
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

-- The key is optional for clients predating this migration. Scope includes
-- the actor and tenant. A change of channel is a different operation.
CREATE FUNCTION reservation_internal.execute_request(payload jsonb, voice boolean)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
DECLARE
 staff uuid;
 actor_id uuid:=auth.uid();
 token uuid:=(payload->>'request_id')::uuid;
 fingerprint_value bytea:=sha256(convert_to(jsonb_build_array(voice,payload-'request_id')::text,'UTF8'));
 prior reservation_internal.requests%ROWTYPE;
 response jsonb;
BEGIN
 SELECT tenant_id INTO staff FROM public.user_profiles
 WHERE id=actor_id AND is_active AND role IN ('owner','manager','waiter') FOR SHARE;
 IF NOT FOUND THEN RAISE EXCEPTION 'not_authorized'; END IF;
 IF voice AND payload->>'action'<>'create_reservation' THEN
   RETURN reservation_internal.voice(payload);
 END IF;
 IF token IS NOT NULL THEN
   INSERT INTO reservation_internal.requests VALUES(staff,actor_id,token,fingerprint_value,NULL)
   ON CONFLICT DO NOTHING;
   IF NOT FOUND THEN
     SELECT * INTO STRICT prior FROM reservation_internal.requests
       WHERE tenant=staff AND actor=actor_id AND request_id=token;
     IF prior.fingerprint<>fingerprint_value THEN RAISE EXCEPTION 'key_reused' USING ERRCODE='PT409'; END IF;
     SELECT to_jsonb(r) INTO response FROM public.reservations r WHERE id=prior.result AND tenant_id=staff;
     IF NOT FOUND THEN RAISE EXCEPTION 'reservation_removed' USING ERRCODE='PT410'; END IF;
     IF voice THEN
       RETURN jsonb_build_object('id',prior.result,'reservation_number',response->'reservation_number',
         'status',response->'status','table_id',response->'table_id','group_id',response->'group_id');
     END IF;
     RETURN response;
   END IF;
 END IF;
 PERFORM pg_advisory_xact_lock(hashtextextended(staff::text,42));
 IF voice THEN response:=reservation_internal.voice(payload);
 ELSE response:=reservation_internal.create_ui(payload); END IF;
 IF token IS NOT NULL THEN
   UPDATE reservation_internal.requests SET result=(response->>'id')::uuid
   WHERE tenant=staff AND actor=actor_id AND request_id=token;
 END IF;
 RETURN response;
END $$;
REVOKE ALL ON ALL FUNCTIONS IN SCHEMA reservation_internal FROM PUBLIC,anon,authenticated;

CREATE OR REPLACE FUNCTION public.ui_create_reservation(p_data jsonb)
RETURNS jsonb LANGUAGE sql SECURITY DEFINER SET search_path='' AS $$
 SELECT reservation_internal.execute_request(p_data,false)
$$;
CREATE OR REPLACE FUNCTION public.assistant_execute_reservation(p_operation jsonb)
RETURNS jsonb LANGUAGE sql SECURITY DEFINER SET search_path='' AS $$
 SELECT reservation_internal.execute_request(p_operation,true)
$$;


-- Única RPC de edición de reservas (#49), ampliada: table_ids, turno/camarero activos y marca de reasignación.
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
  ids jsonb;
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

  -- #46: varias mesas como en el alta. 0 = sin mesa; 1 = table_id; >1 = grupo existente o nuevo de esas mesas.
  ids := COALESCE(d->'table_ids', d->'expected_table_ids');
  IF ids IS NOT NULL AND jsonb_typeof(ids) <> 'null' THEN
    IF jsonb_typeof(ids) <> 'array' THEN
      RAISE EXCEPTION 'reservation_invalid' USING ERRCODE = '22023';
    END IF;
    IF jsonb_array_length(ids) = 0 THEN
      nxt.table_id := NULL; nxt.group_id := NULL;
    ELSIF jsonb_array_length(ids) = 1 THEN
      nxt.table_id := (ids->>0)::uuid; nxt.group_id := NULL;
    ELSE
      IF nxt.room_id IS NULL THEN
        SELECT t.room_id INTO nxt.room_id FROM public.tables AS t
        JOIN public.rooms AS ro ON ro.id = t.room_id AND ro.tenant_id = tenant
        WHERE t.id = (ids->>0)::uuid;
      END IF;
      nxt.table_id := NULL;
      nxt.group_id := reservation_internal.resolve_group(tenant, nxt.room_id, ids);
    END IF;
  END IF;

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
  -- Turno y camarero activos (#46; de otro restaurante ya es 42501 arriba). Solo los que llegan en p_data.
  PERFORM reservation_internal.validate_staff_refs(tenant,
    CASE WHEN d ? 'shift_id' THEN nxt.shift_id END, CASE WHEN d ? 'waiter_id' THEN nxt.waiter_id END);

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

  -- Marca de transacción: guard_booking acepta la reasignación (y la vuelve a validar entera).
  IF (nxt.table_id, nxt.group_id, nxt.room_id) IS DISTINCT FROM (cur.table_id, cur.group_id, cur.room_id) THEN
    INSERT INTO reservation_internal.allocation_edits(reservation_id) VALUES (cur.id) ON CONFLICT DO NOTHING;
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
  DELETE FROM reservation_internal.allocation_edits AS e
  WHERE e.xid = pg_current_xact_id() AND e.reservation_id = cur.id;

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

NOTIFY pgrst, 'reload schema';
