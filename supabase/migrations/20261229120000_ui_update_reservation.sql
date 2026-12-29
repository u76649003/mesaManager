-- Observación O1 de QA (#43): la edición de reservas de la web hacía PATCH
-- directo a public.reservations. Con solo los grants del repo, authenticated
-- no tiene UPDATE en reservations y el PATCH devuelve 403 (42501). En el remoto
-- funciona por los grants por defecto de Supabase; si algún día se revocan,
-- como pasó con tables (20261216010000_revoke_tables_write), la edición se rompe.
--
-- ui_update_reservation(p_id, p_data) cambia solo las columnas que vienen en
-- p_data y deja el resto como estaba. Lista cerrada de columnas: nunca tenant_id,
-- reservation_number, seated_at, completed_at ni created_at.
--   · Solo owner, manager y waiter del mismo restaurante que la reserva.
--     Una reserva de otro restaurante (o inexistente) da 42501, sin decir cuál.
--   · Las referencias (sala, mesa, grupo, turno, camarero) deben ser del mismo
--     restaurante (app_private.reservation_refs_ok, la misma regla que la RLS).
--   · Si cambian mesa, grupo, fecha, hora o duración y la reserva sigue viva,
--     comprueba solapes con el mismo criterio que ui_create_reservation
--     (excluyendo la propia reserva) y con el mismo bloqueo por restaurante y
--     fecha. Error: table_conflict.
--   · Datos no válidos: reservation_invalid (22023).
-- El estado se acepta como hasta ahora con el PATCH (lo limita el CHECK de la
-- tabla). Las transiciones con efecto en mesas siguen en ui_transition_reservation.
-- Reversión: supabase/rollbacks/20261229120000_ui_update_reservation.down.sql

CREATE FUNCTION public.ui_update_reservation(p_id uuid, p_data jsonb)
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

NOTIFY pgrst, 'reload schema';
