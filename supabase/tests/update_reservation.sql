-- O1 (#43) · Edición de reservas por public.ui_update_reservation.
-- Ejecutar con: psql -X -v ON_ERROR_STOP=1 -f supabase/tests/update_reservation.sql
-- contra una base local desechable con todas las migraciones del repo.
-- Modo informe (lista los FAIL sin abortar): -v report=on.
-- Sin 20261229120000 fallan con 42883 (función inexistente).
-- Revoca UPDATE en reservations a authenticated dentro de la transacción para
-- probar que la edición no depende de ese grant. Todo se revierte al final;
-- solo datos ficticios.
\if :{?report}
  SET p025.report = :'report';
\endif
BEGIN;

CREATE FUNCTION pg_temp.attempt(p_role text, p_uid uuid, p_sql text)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE n bigint;
BEGIN
  PERFORM set_config('request.jwt.claim.sub', COALESCE(p_uid::text, ''), true);
  PERFORM set_config('request.jwt.claims',
    CASE WHEN p_uid IS NULL THEN json_build_object('role', p_role)::text
         ELSE json_build_object('sub', p_uid, 'role', p_role)::text END, true);
  EXECUTE format('SET LOCAL ROLE %I', p_role);
  EXECUTE p_sql;
  GET DIAGNOSTICS n = ROW_COUNT;
  RESET ROLE;
  RETURN 'ok ' || n;
EXCEPTION WHEN OTHERS THEN
  RETURN SQLSTATE || ' ' || SQLERRM;
END $$;

CREATE FUNCTION pg_temp.scalar_as(p_role text, p_uid uuid, p_sql text)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE v text;
BEGIN
  PERFORM set_config('request.jwt.claim.sub', COALESCE(p_uid::text, ''), true);
  PERFORM set_config('request.jwt.claims',
    CASE WHEN p_uid IS NULL THEN json_build_object('role', p_role)::text
         ELSE json_build_object('sub', p_uid, 'role', p_role)::text END, true);
  EXECUTE format('SET LOCAL ROLE %I', p_role);
  EXECUTE p_sql INTO v;
  RESET ROLE;
  RETURN v;
EXCEPTION WHEN OTHERS THEN
  RETURN SQLSTATE || ' ' || SQLERRM;
END $$;

CREATE FUNCTION pg_temp.check_that(p_label text, p_got text, p_pattern text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF p_got IS NULL OR p_got !~ p_pattern THEN
    IF current_setting('p025.report', true) = 'on' THEN
      RAISE NOTICE 'FAIL %  -> got [%] expected /%/', p_label, left(coalesce(p_got, 'NULL'), 90), p_pattern;
      RETURN;
    END IF;
    RAISE EXCEPTION 'FAIL %: got [%] expected /%/', p_label, p_got, p_pattern;
  END IF;
  RAISE NOTICE 'PASS %  -> %', p_label, left(p_got, 90);
END $$;

-- Edita como p_uid y devuelve el id guardado o el error.
CREATE FUNCTION pg_temp.edit(p_uid uuid, p_id text, p_data text)
RETURNS text LANGUAGE sql AS $$
  SELECT pg_temp.scalar_as('authenticated', p_uid,
    format($q$SELECT public.ui_update_reservation(%L, %L::jsonb)->>'id'$q$, p_id, p_data));
$$;

-- Simula el entorno de QA: sin UPDATE directo en reservations.
REVOKE UPDATE ON public.reservations FROM authenticated, anon;

-- Datos ficticios: restaurantes A y B -----------------------------------------
CREATE TEMP TABLE fx (k text PRIMARY KEY, v uuid);
GRANT SELECT ON fx TO authenticated, anon;
INSERT INTO fx SELECT k, gen_random_uuid() FROM unnest(ARRAY[
  'ta','tb','owner_a','waiter_a','owner_b','nobody','room_a','room_b','type_a','type_b',
  'a1','a3','a4','b1','g_live','shift_a','shift_b','waiter_row_a',
  'res_edit','res_other','res_a3','res_b']) k;

DO $fx$
DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
BEGIN
  INSERT INTO auth.users(id) SELECT (f->>k)::uuid FROM unnest(ARRAY['owner_a','waiter_a','owner_b','nobody']) k;
  INSERT INTO tenants(id, name, slug) VALUES
    ((f->>'ta')::uuid, 'Ficticio A', 'ur-ficticio-a-' || left(f->>'ta', 8)),
    ((f->>'tb')::uuid, 'Ficticio B', 'ur-ficticio-b-' || left(f->>'tb', 8));
  INSERT INTO user_profiles(id, tenant_id, role, full_name, is_active) VALUES
    ((f->>'owner_a')::uuid, (f->>'ta')::uuid, 'owner', 'Owner A', true),
    ((f->>'waiter_a')::uuid, (f->>'ta')::uuid, 'waiter', 'Camarero A', true),
    ((f->>'owner_b')::uuid, (f->>'tb')::uuid, 'owner', 'Owner B', true);
  INSERT INTO rooms(id, tenant_id, name) VALUES
    ((f->>'room_a')::uuid, (f->>'ta')::uuid, 'Sala A'), ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES
    ((f->>'type_a')::uuid, (f->>'ta')::uuid, 'T4', 'square', 4), ((f->>'type_b')::uuid, (f->>'tb')::uuid, 'T4', 'square', 4);
  INSERT INTO tables(id, room_id, label, table_type_id) VALUES
    ((f->>'a1')::uuid, (f->>'room_a')::uuid, 'A1', (f->>'type_a')::uuid),
    ((f->>'a3')::uuid, (f->>'room_a')::uuid, 'A3', (f->>'type_a')::uuid),
    ((f->>'a4')::uuid, (f->>'room_a')::uuid, 'A4', (f->>'type_a')::uuid),
    ((f->>'b1')::uuid, (f->>'room_b')::uuid, 'B1', (f->>'type_b')::uuid);
  INSERT INTO table_groups(id, room_id, label) VALUES ((f->>'g_live')::uuid, (f->>'room_a')::uuid, 'A3+A4');
  INSERT INTO table_group_members VALUES
    ((f->>'g_live')::uuid, (f->>'a3')::uuid), ((f->>'g_live')::uuid, (f->>'a4')::uuid);
  INSERT INTO shifts(id, tenant_id, name, start_time, end_time) VALUES
    ((f->>'shift_a')::uuid, (f->>'ta')::uuid, 'Cena A', '20:00', '23:59'),
    ((f->>'shift_b')::uuid, (f->>'tb')::uuid, 'Cena B', '20:00', '23:59');
  INSERT INTO waiters(id, tenant_id, name) VALUES ((f->>'waiter_row_a')::uuid, (f->>'ta')::uuid, 'Camarero fila A');
  INSERT INTO reservations(id, tenant_id, room_id, table_id, group_id, guest_name, guest_phone, party_size, date, time, duration_minutes, status, notes) VALUES
    ((f->>'res_edit')::uuid,  (f->>'ta')::uuid, (f->>'room_a')::uuid, NULL, NULL, 'Cliente Editar', '600000001', 2, current_date + 2, '20:00', 90, 'confirmed', 'nota'),
    ((f->>'res_other')::uuid, (f->>'ta')::uuid, (f->>'room_a')::uuid, (f->>'a1')::uuid, NULL, 'Cliente Mesa', NULL, 2, current_date + 2, '21:00', 90, 'pending', NULL),
    ((f->>'res_a3')::uuid,    (f->>'ta')::uuid, (f->>'room_a')::uuid, (f->>'a3')::uuid, NULL, 'Cliente A3', NULL, 4, current_date + 3, '20:00', 90, 'confirmed', NULL),
    ((f->>'res_b')::uuid,     (f->>'tb')::uuid, (f->>'room_b')::uuid, (f->>'b1')::uuid, NULL, 'Cliente B', NULL, 2, current_date + 2, '21:00', 90, 'confirmed', NULL);
  UPDATE reservations SET payment_status = 'pending', is_prepayment = true, prepayment_amount = 10
  WHERE id = (f->>'res_other')::uuid;
END $fx$;

DO $t$
DECLARE
  f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
  oa uuid := (f->>'owner_a')::uuid; wa uuid := (f->>'waiter_a')::uuid;
  ob uuid := (f->>'owner_b')::uuid; nb uuid := (f->>'nobody')::uuid;
  got text;
BEGIN
  -- Seguridad de la función.
  PERFORM pg_temp.check_that('U0 función SECURITY DEFINER con search_path vacío',
    (SELECT p.prosecdef::text || '/' || array_to_string(p.proconfig, ',') FROM pg_proc p
     WHERE p.oid = 'public.ui_update_reservation(uuid, jsonb)'::regprocedure), '^true/search_path=""$');
  PERFORM pg_temp.check_that('U0b EXECUTE: authenticated sí, anon y PUBLIC no',
    has_function_privilege('authenticated', 'public.ui_update_reservation(uuid, jsonb)', 'EXECUTE')::text || '/' ||
    has_function_privilege('anon', 'public.ui_update_reservation(uuid, jsonb)', 'EXECUTE')::text, '^true/false$');
  got := pg_temp.attempt('authenticated', oa, format($q$UPDATE public.reservations SET notes = 'x' WHERE id = %L$q$, f->>'res_edit'));
  PERFORM pg_temp.check_that('U0c PATCH directo sin grant: 42501 (como en QA)', got, '^42501');

  -- Edición normal (lo que envía ReservationModal).
  got := pg_temp.edit(oa, f->>'res_edit', format(
    '{"guest_name": " Cliente Editado ", "guest_phone": "", "time": "20:30", "party_size": 3, "notes": "  ", "shift_id": "%s", "waiter_id": "%s", "table_id": "", "group_id": null, "room_id": "%s"}',
    f->>'shift_a', f->>'waiter_row_a', f->>'room_a'));
  PERFORM pg_temp.check_that('U1 owner A edita su reserva', got, f->>'res_edit');
  PERFORM pg_temp.check_that('U1b campos guardados, recortados y vacíos a NULL',
    (SELECT guest_name || '/' || coalesce(guest_phone, 'null') || '/' || time || '/' || party_size || '/' || coalesce(notes, 'null')
            || '/' || (shift_id = (f->>'shift_a')::uuid) || '/' || (waiter_id = (f->>'waiter_row_a')::uuid) || '/' || coalesce(table_id::text, 'null')
     FROM reservations WHERE id = (f->>'res_edit')::uuid), '^Cliente Editado/null/20:30:00/3/null/true/true/null$');
  PERFORM pg_temp.check_that('U1c lo que no viene no cambia (fecha, duración, estado)',
    (SELECT (date = current_date + 2)::text || '/' || duration_minutes || '/' || status FROM reservations WHERE id = (f->>'res_edit')::uuid),
    '^true/90/confirmed$');

  got := pg_temp.edit(wa, f->>'res_edit', '{"internal_notes": "alergia"}');
  PERFORM pg_temp.check_that('U2 camarero A también edita', got, f->>'res_edit');

  -- Confirmar pago (dashboard y lista): no cambia mesa ni hora, no choca consigo misma.
  got := pg_temp.edit(oa, f->>'res_other', '{"payment_status": "paid", "status": "confirmed"}');
  PERFORM pg_temp.check_that('U3 confirmar pago de una reserva con mesa', got, f->>'res_other');
  PERFORM pg_temp.check_that('U3b pago y estado guardados',
    (SELECT payment_status || '/' || status || '/' || prepayment_amount FROM reservations WHERE id = (f->>'res_other')::uuid), '^paid/confirmed/10$');

  -- Aislamiento por restaurante y rol.
  got := pg_temp.edit(ob, f->>'res_edit', '{"guest_name": "Hackeado"}');
  PERFORM pg_temp.check_that('U4 owner B no edita reservas de A', got, '^42501');
  got := pg_temp.edit(oa, f->>'res_b', '{"guest_name": "Hackeado"}');
  PERFORM pg_temp.check_that('U4b owner A no edita reservas de B', got, '^42501');
  PERFORM pg_temp.check_that('U4c ambas siguen igual',
    (SELECT string_agg(guest_name, ',' ORDER BY guest_name) FROM reservations WHERE id IN ((f->>'res_edit')::uuid, (f->>'res_b')::uuid)),
    '^Cliente B,Cliente Editado$');
  got := pg_temp.edit(nb, f->>'res_edit', '{"guest_name": "Hackeado"}');
  PERFORM pg_temp.check_that('U5 usuario sin perfil: 42501', got, '^42501');
  got := pg_temp.scalar_as('anon', NULL, format($q$SELECT public.ui_update_reservation(%L, '{}')::text$q$, f->>'res_edit'));
  PERFORM pg_temp.check_that('U6 anon sin EXECUTE', got, '^42501');
  got := pg_temp.edit(oa, gen_random_uuid()::text, '{"guest_name": "X"}');
  PERFORM pg_temp.check_that('U7 reserva inexistente: 42501', got, '^42501');

  -- Referencias de otro restaurante.
  got := pg_temp.edit(oa, f->>'res_edit', format('{"table_id": "%s"}', f->>'b1'));
  PERFORM pg_temp.check_that('U8 no asigna mesa de B', got, '^42501');
  got := pg_temp.edit(oa, f->>'res_edit', format('{"shift_id": "%s"}', f->>'shift_b'));
  PERFORM pg_temp.check_that('U8b no asigna turno de B', got, '^42501');
  got := pg_temp.edit(oa, f->>'res_edit', format('{"room_id": "%s"}', f->>'room_b'));
  PERFORM pg_temp.check_that('U8c no asigna sala de B', got, '^42501');

  -- Columnas fuera de la lista: se ignoran.
  got := pg_temp.edit(oa, f->>'res_edit', format(
    '{"tenant_id": "%s", "reservation_number": "RES-HACK", "seated_at": "2020-01-01T00:00:00Z", "notes": "ok"}', f->>'tb'));
  PERFORM pg_temp.check_that('U9 columnas protegidas ignoradas', got, f->>'res_edit');
  PERFORM pg_temp.check_that('U9b tenant, número y seated_at intactos',
    (SELECT (tenant_id = (f->>'ta')::uuid)::text || '/' || (coalesce(reservation_number, '') <> 'RES-HACK')::text || '/' || coalesce(seated_at::text, 'null') || '/' || notes
     FROM reservations WHERE id = (f->>'res_edit')::uuid), '^true/true/null/ok$');

  -- Solapes: mismo criterio que ui_create_reservation.
  got := pg_temp.edit(oa, f->>'res_edit', format('{"table_id": "%s", "time": "21:30"}', f->>'a1'));
  PERFORM pg_temp.check_that('U10 mover a una mesa ocupada a esa hora: table_conflict', got, 'table_conflict');
  PERFORM pg_temp.check_that('U10b no se ha movido',
    (SELECT coalesce(table_id::text, 'null') || '/' || time FROM reservations WHERE id = (f->>'res_edit')::uuid), '^null/20:30:00$');
  got := pg_temp.edit(oa, f->>'res_edit', format('{"table_id": "%s", "time": "22:30"}', f->>'a1'));
  PERFORM pg_temp.check_that('U11 misma mesa sin solape (22:30): se guarda', got, f->>'res_edit');
  got := pg_temp.edit(oa, f->>'res_edit', '{"duration_minutes": 120}');
  PERFORM pg_temp.check_that('U11b alargar sin chocar con nadie', got, f->>'res_edit');
  got := pg_temp.edit(oa, f->>'res_edit', '{"time": "21:00"}');
  PERFORM pg_temp.check_that('U12 cambiar la hora encima de otra reserva de la mesa', got, 'table_conflict');
  got := pg_temp.edit(oa, f->>'res_edit', format('{"table_id": null, "group_id": "%s", "date": "%s", "time": "20:30"}',
    f->>'g_live', current_date + 3));
  PERFORM pg_temp.check_that('U13 grupo con una mesa ya reservada: table_conflict', got, 'table_conflict');
  got := pg_temp.edit(oa, f->>'res_edit', format('{"table_id": null, "group_id": "%s", "date": "%s", "time": "22:00"}',
    f->>'g_live', current_date + 3));
  PERFORM pg_temp.check_that('U13b mismo grupo sin solape: se guarda', got, f->>'res_edit');
  got := pg_temp.edit(oa, f->>'res_a3', '{"status": "cancelled"}');
  PERFORM pg_temp.check_that('U14 cancelar no comprueba solapes', got, f->>'res_a3');
  got := pg_temp.edit(oa, f->>'res_edit', '{"time": "20:30"}');
  PERFORM pg_temp.check_that('U14b la reserva cancelada ya no bloquea la mesa', got, f->>'res_edit');

  -- Datos no válidos.
  got := pg_temp.edit(oa, f->>'res_edit', '{"guest_name": "   "}');
  PERFORM pg_temp.check_that('U15 nombre vacío', got, '^22023');
  got := pg_temp.edit(oa, f->>'res_edit', '{"party_size": 0}');
  PERFORM pg_temp.check_that('U15b comensales 0', got, '^22023');
  got := pg_temp.edit(oa, f->>'res_edit', '{"time": "25:99"}');
  PERFORM pg_temp.check_that('U15c hora imposible', got, '^22023');
  got := pg_temp.edit(oa, f->>'res_edit', '{"date": "mañana"}');
  PERFORM pg_temp.check_that('U15d fecha no válida', got, '^22023');
  got := pg_temp.edit(oa, f->>'res_edit', '{"duration_minutes": 10}');
  PERFORM pg_temp.check_that('U15e duración fuera de 15-720', got, '^22023');
  got := pg_temp.edit(oa, f->>'res_edit', '{"status": "borrada"}');
  PERFORM pg_temp.check_that('U15f estado desconocido', got, '^22023');
  got := pg_temp.edit(oa, f->>'res_edit', '{"table_id": "no-es-uuid"}');
  PERFORM pg_temp.check_that('U15g uuid no válido', got, '^22023');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_update_reservation(%L, '[1]')::text$q$, f->>'res_edit'));
  PERFORM pg_temp.check_that('U15h p_data que no es objeto', got, '^22023');
  PERFORM pg_temp.check_that('U15i nada de lo anterior cambió la reserva',
    (SELECT guest_name || '/' || party_size || '/' || time || '/' || duration_minutes || '/' || status FROM reservations WHERE id = (f->>'res_edit')::uuid),
    '^Cliente Editado/3/20:30:00/120/confirmed$');
END $t$;

ROLLBACK;
