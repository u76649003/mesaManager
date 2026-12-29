-- P0 #25 / #28 · ui_create_reservation: solapes físicos, medianoche y duración.
--
-- Defectos reproducidos por la regresión de la PR #31 sobre el RPC actual
-- (20261215010000_reservation_transitions.sql):
--   1. Mesa 6 a las 14:15 se acepta aunque el grupo G56 (mesas 5+6) la ocupa
--      desde las 14:00: al reservar una mesa suelta no se miraban las reservas
--      de grupo que la contienen, ni grupo contra grupo con mesas compartidas.
--   2. Medianoche: `time + interval` da la vuelta a las 00:00 y solo se
--      comparaban reservas del mismo `date`; 23:00 (90 min) no chocaba con
--      23:30 ni con 00:15 del día siguiente.
--   3. La duración no se validaba (se aceptaban 5 y 1000 minutos).
--
-- Corrección mínima e interina: mismo contrato JSONB, mismos errores
-- (`table_conflict`) y mismas comprobaciones de identidad; se añade
-- `invalid_duration`. Los solapes se calculan sobre mesas físicas (mesa suelta
-- o miembros del grupo) con intervalos semiabiertos `date + time`.
--
-- Relación con PR #21: su migración 20261218000000_reservation_commitments
-- resuelve lo mismo con el trigger `guard_booking` y sustituye este RPC por un
-- envoltorio de `reservation_internal.execute_request`. Para no pisarlo, esta
-- migración NO hace nada si detecta ese modelo (trigger guard_booking o la
-- función reservation_internal.execute_request). Es idempotente.

CREATE SCHEMA IF NOT EXISTS app_private;
REVOKE ALL ON SCHEMA app_private FROM PUBLIC, anon;

CREATE TABLE IF NOT EXISTS app_private.overlap_20261229_snapshot (
  ident    text        PRIMARY KEY,
  def      text        NOT NULL,
  taken_at timestamptz NOT NULL DEFAULT now()
);
REVOKE ALL ON app_private.overlap_20261229_snapshot FROM PUBLIC, anon, authenticated;

DO $migrate$
BEGIN
  IF EXISTS (SELECT FROM pg_trigger WHERE tgname = 'guard_booking'
               AND tgrelid = 'public.reservations'::regclass)
     OR to_regprocedure('reservation_internal.execute_request(jsonb,boolean)') IS NOT NULL THEN
    RAISE NOTICE 'ui_create_reservation_overlap: modelo de PR #21 presente, no se modifica el RPC';
    RETURN;
  END IF;

  -- Instantánea de la definición previa (solo la primera vez).
  INSERT INTO app_private.overlap_20261229_snapshot(ident, def)
  VALUES ('public.ui_create_reservation(jsonb)',
          pg_get_functiondef('public.ui_create_reservation(jsonb)'::regprocedure))
  ON CONFLICT (ident) DO NOTHING;

  -- CREATE OR REPLACE conserva propietario y ACL (incluido el endurecimiento
  -- de 20261229000000).
  EXECUTE $fn$
CREATE OR REPLACE FUNCTION public.ui_create_reservation(p_data jsonb)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $body$
DECLARE
  v_tenant   uuid := current_tenant_id();
  v_table_id uuid := NULLIF(p_data->>'table_id', '')::uuid;
  v_group_id uuid := NULLIF(p_data->>'group_id', '')::uuid;
  v_date     date := (p_data->>'date')::date;
  v_time     time := (p_data->>'time')::time;
  v_duration int  := COALESCE(NULLIF(p_data->>'duration_minutes', '')::int, 90);
  v_start    timestamp;
  v_end      timestamp;
  v_desks    uuid[];
  v_result   reservations%ROWTYPE;
BEGIN
  IF v_tenant IS NULL THEN RAISE EXCEPTION 'not_authenticated'; END IF;
  IF COALESCE(current_user_role(), '') NOT IN ('owner', 'manager', 'waiter') THEN
    RAISE EXCEPTION 'not_authorized';
  END IF;
  IF v_duration NOT BETWEEN 15 AND 720 THEN
    RAISE EXCEPTION 'invalid_duration';
  END IF;

  IF v_table_id IS NOT NULL OR v_group_id IS NOT NULL THEN
    -- Un único candado por restaurante: el intervalo puede cruzar de día, así
    -- que un candado por fecha no serializa los casos de medianoche. Es la
    -- misma clave que usa guard_booking en PR #21.
    PERFORM pg_advisory_xact_lock(hashtextextended(v_tenant::text, 42));

    v_start := v_date + v_time;
    v_end   := v_start + make_interval(mins => v_duration);

    -- Mesas físicas de la nueva reserva.
    SELECT array_agg(DISTINCT d) INTO v_desks FROM (
      SELECT v_table_id AS d WHERE v_table_id IS NOT NULL
      UNION
      SELECT gm.table_id FROM table_group_members gm WHERE gm.group_id = v_group_id
    ) x;

    IF EXISTS (
      SELECT 1
      FROM reservations r
      WHERE r.tenant_id = v_tenant
        AND r.status NOT IN ('cancelled', 'no_show', 'completed')
        -- Acota por fecha (720 min como máximo cruza un día) y compara
        -- instantes completos, sin vuelta a las 00:00.
        AND r.date BETWEEN v_date - 1 AND v_date + 1
        AND v_start < r.date + r.time + make_interval(mins => r.duration_minutes)
        AND r.date + r.time < v_end
        AND (
          r.table_id = ANY (v_desks)
          OR EXISTS (SELECT 1 FROM table_group_members gm
                     WHERE gm.group_id = r.group_id AND gm.table_id = ANY (v_desks))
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
    NULLIF(p_data->>'room_id',    '')::uuid,
    v_table_id,
    v_group_id,
    NULLIF(p_data->>'shift_id',   '')::uuid,
    NULLIF(p_data->>'waiter_id',  '')::uuid,
    trim(p_data->>'guest_name'),
    NULLIF(trim(p_data->>'guest_phone'),  ''),
    NULLIF(trim(p_data->>'guest_email'),  ''),
    (p_data->>'party_size')::int,
    v_date,
    v_time,
    v_duration,
    COALESCE(NULLIF(p_data->>'status', ''), 'confirmed'),
    NULLIF(trim(p_data->>'notes'),            ''),
    NULLIF(trim(p_data->>'internal_notes'),   ''),
    COALESCE((p_data->>'send_email')::boolean,     false),
    COALESCE((p_data->>'is_prepayment')::boolean,  false),
    COALESCE(NULLIF(p_data->>'prepayment_amount',  '')::numeric, 0),
    NULLIF(trim(p_data->>'prepayment_reason'), ''),
    COALESCE(NULLIF(p_data->>'payment_status',  ''), 'no_payment_required'),
    NULLIF(p_data->>'payment_method', ''),
    NULLIF(trim(p_data->>'bizum_phone'), ''),
    NULLIF(trim(p_data->>'bizum_name'),  '')
  )
  RETURNING * INTO v_result;

  RETURN to_jsonb(v_result);
END;
$body$
$fn$;
END
$migrate$;

NOTIFY pgrst, 'reload schema';
