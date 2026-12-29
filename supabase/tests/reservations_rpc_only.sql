-- Reservas solo por RPC: ui_delete_reservation, y alta, edición y borrado
-- sin ningún grant de escritura directa en public.reservations.
-- Ejecutar con: psql -X -v ON_ERROR_STOP=1 -f supabase/tests/reservations_rpc_only.sql
-- contra una base local desechable con todas las migraciones del repo.
-- Modo informe (lista los FAIL sin abortar): -v report=on.
-- Sin 20261229130000 fallan con 42883 (función inexistente).
-- Revoca INSERT, UPDATE y DELETE en reservations a authenticated y anon dentro
-- de la transacción. Todo se revierte al final; solo datos ficticios.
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

CREATE FUNCTION pg_temp.del(p_uid uuid, p_id text)
RETURNS text LANGUAGE sql AS $$
  SELECT pg_temp.scalar_as('authenticated', p_uid,
    format($q$SELECT public.ui_delete_reservation(%L)::text$q$, p_id));
$$;

-- Sin escritura directa en reservations.
REVOKE INSERT, UPDATE, DELETE ON public.reservations FROM authenticated, anon;

-- Datos ficticios: restaurantes A y B -----------------------------------------
CREATE TEMP TABLE fx (k text PRIMARY KEY, v uuid);
GRANT SELECT ON fx TO authenticated, anon;
INSERT INTO fx SELECT k, gen_random_uuid() FROM unnest(ARRAY[
  'ta','tb','owner_a','waiter_a','owner_b','nobody','room_a','room_b','type_a',
  'a1','a2','res_plain','res_seated','res_b','res_logged']) k;

DO $fx$
DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
BEGIN
  INSERT INTO auth.users(id) SELECT (f->>k)::uuid FROM unnest(ARRAY['owner_a','waiter_a','owner_b','nobody']) k;
  INSERT INTO tenants(id, name, slug) VALUES
    ((f->>'ta')::uuid, 'Ficticio A', 'rd-ficticio-a-' || left(f->>'ta', 8)),
    ((f->>'tb')::uuid, 'Ficticio B', 'rd-ficticio-b-' || left(f->>'tb', 8));
  INSERT INTO user_profiles(id, tenant_id, role, full_name, is_active) VALUES
    ((f->>'owner_a')::uuid, (f->>'ta')::uuid, 'owner', 'Owner A', true),
    ((f->>'waiter_a')::uuid, (f->>'ta')::uuid, 'waiter', 'Camarero A', true),
    ((f->>'owner_b')::uuid, (f->>'tb')::uuid, 'owner', 'Owner B', true);
  INSERT INTO rooms(id, tenant_id, name) VALUES
    ((f->>'room_a')::uuid, (f->>'ta')::uuid, 'Sala A'), ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES
    ((f->>'type_a')::uuid, (f->>'ta')::uuid, 'T4', 'square', 4);
  INSERT INTO tables(id, room_id, label, table_type_id) VALUES
    ((f->>'a1')::uuid, (f->>'room_a')::uuid, 'A1', (f->>'type_a')::uuid),
    ((f->>'a2')::uuid, (f->>'room_a')::uuid, 'A2', (f->>'type_a')::uuid);
  INSERT INTO reservations(id, tenant_id, room_id, table_id, guest_name, party_size, date, time, status) VALUES
    ((f->>'res_plain')::uuid,  (f->>'ta')::uuid, (f->>'room_a')::uuid, NULL, 'Cliente Borrar', 2, current_date + 1, '20:00', 'confirmed'),
    ((f->>'res_seated')::uuid, (f->>'ta')::uuid, (f->>'room_a')::uuid, (f->>'a1')::uuid, 'Cliente Sentado', 2, current_date, '20:00', 'seated'),
    ((f->>'res_logged')::uuid, (f->>'ta')::uuid, (f->>'room_a')::uuid, NULL, 'Cliente Con Log', 2, current_date + 1, '21:00', 'confirmed'),
    ((f->>'res_b')::uuid,      (f->>'tb')::uuid, (f->>'room_b')::uuid, NULL, 'Cliente B', 2, current_date + 1, '20:00', 'confirmed');
  UPDATE tables SET status = 'occupied', occupied_since = now(), current_reservation_id = (f->>'res_seated')::uuid
  WHERE id = (f->>'a1')::uuid;
  INSERT INTO reservation_logs(reservation_id, event) VALUES ((f->>'res_logged')::uuid, 'created');
END $fx$;

DO $t$
DECLARE
  f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
  oa uuid := (f->>'owner_a')::uuid; wa uuid := (f->>'waiter_a')::uuid;
  ob uuid := (f->>'owner_b')::uuid; nb uuid := (f->>'nobody')::uuid;
  got text; created text;
BEGIN
  -- Seguridad de la función.
  PERFORM pg_temp.check_that('D0 SECURITY DEFINER con search_path vacío',
    (SELECT p.prosecdef::text || '/' || array_to_string(p.proconfig, ',') FROM pg_proc p
     WHERE p.oid = 'public.ui_delete_reservation(uuid)'::regprocedure), '^true/search_path=""$');
  PERFORM pg_temp.check_that('D0b EXECUTE: authenticated sí, anon no',
    has_function_privilege('authenticated', 'public.ui_delete_reservation(uuid)', 'EXECUTE')::text || '/' ||
    has_function_privilege('anon', 'public.ui_delete_reservation(uuid)', 'EXECUTE')::text, '^true/false$');

  -- La vía directa está cerrada para las tres operaciones.
  got := pg_temp.attempt('authenticated', oa, format($q$DELETE FROM public.reservations WHERE id = %L$q$, f->>'res_plain'));
  PERFORM pg_temp.check_that('D1 DELETE directo: 42501', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.reservations(tenant_id, guest_name, party_size, date, time, status) VALUES (%L, 'X', 2, current_date, '20:00', 'confirmed')$q$, f->>'ta'));
  PERFORM pg_temp.check_that('D1b INSERT directo: 42501', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format($q$UPDATE public.reservations SET notes = 'x' WHERE id = %L$q$, f->>'res_plain'));
  PERFORM pg_temp.check_that('D1c UPDATE directo: 42501', got, '^42501');

  -- Aislamiento y rol.
  got := pg_temp.del(ob, f->>'res_plain');
  PERFORM pg_temp.check_that('D2 owner B no borra reservas de A', got, '^42501');
  got := pg_temp.del(oa, f->>'res_b');
  PERFORM pg_temp.check_that('D2b owner A no borra reservas de B', got, '^42501');
  got := pg_temp.del(nb, f->>'res_plain');
  PERFORM pg_temp.check_that('D3 usuario sin perfil: 42501', got, '^42501');
  got := pg_temp.scalar_as('anon', NULL, format($q$SELECT public.ui_delete_reservation(%L)::text$q$, f->>'res_plain'));
  PERFORM pg_temp.check_that('D4 anon sin EXECUTE', got, '^42501');
  got := pg_temp.del(oa, gen_random_uuid()::text);
  PERFORM pg_temp.check_that('D5 reserva inexistente: 42501', got, '^42501');
  PERFORM pg_temp.check_that('D5b nada borrado todavía',
    (SELECT count(*)::text FROM reservations WHERE id IN ((f->>'res_plain')::uuid, (f->>'res_b')::uuid)), '^2$');

  -- Borrado.
  got := pg_temp.del(oa, f->>'res_plain');
  PERFORM pg_temp.check_that('D6 owner A borra su reserva', got, f->>'res_plain');
  PERFORM pg_temp.check_that('D6b ya no existe',
    (SELECT count(*)::text FROM reservations WHERE id = (f->>'res_plain')::uuid), '^0$');
  got := pg_temp.del(oa, f->>'res_plain');
  PERFORM pg_temp.check_that('D6c borrarla otra vez: 42501', got, '^42501');
  got := pg_temp.del(wa, f->>'res_logged');
  PERFORM pg_temp.check_that('D7 camarero A borra una reserva con historial', got, f->>'res_logged');
  PERFORM pg_temp.check_that('D7b su historial se va con ella (cascade)',
    (SELECT count(*)::text FROM reservation_logs WHERE reservation_id = (f->>'res_logged')::uuid), '^0$');
  got := pg_temp.del(oa, f->>'res_seated');
  PERFORM pg_temp.check_that('D8 borrar una reserva sentada', got, f->>'res_seated');
  PERFORM pg_temp.check_that('D8b su mesa queda en limpieza y sin reserva (antes: occupied sin reserva)',
    (SELECT status || '/' || coalesce(current_reservation_id::text, 'null') || '/' || coalesce(occupied_since::text, 'null')
     FROM tables WHERE id = (f->>'a1')::uuid), '^cleaning/null/null$');
  PERFORM pg_temp.check_that('D8c las demás mesas no cambian',
    (SELECT status FROM tables WHERE id = (f->>'a2')::uuid), '^available$');
  PERFORM pg_temp.check_that('D8d la reserva de B sigue',
    (SELECT count(*)::text FROM reservations WHERE id = (f->>'res_b')::uuid), '^1$');

  -- Ciclo completo solo por RPC, sin grants de escritura (lo que hace la web).
  created := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT public.ui_create_reservation('{"guest_name": "Ciclo RPC", "party_size": 2, "date": "%s", "time": "22:00", "table_id": "%s", "room_id": "%s"}')->>'id'$q$,
    current_date + 5, f->>'a2', f->>'room_a'));
  PERFORM pg_temp.check_that('C1 alta por ui_create_reservation', created, '^[0-9a-f-]{36}$');
  got := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT public.ui_update_reservation(%L, '{"party_size": 3, "time": "22:15"}')->>'party_size'$q$, created));
  PERFORM pg_temp.check_that('C2 edición por ui_update_reservation', got, '^3$');
  got := pg_temp.del(oa, created);
  PERFORM pg_temp.check_that('C3 borrado por ui_delete_reservation', got, created);
  PERFORM pg_temp.check_that('C3b no queda rastro',
    (SELECT count(*)::text FROM reservations WHERE id = created::uuid), '^0$');
END $t$;

ROLLBACK;
