-- P0 #25 · Aislamiento entre restaurantes.
-- Ejecutar con: psql -X -v ON_ERROR_STOP=1 -f supabase/tests/tenant_isolation.sql
-- contra una base local desechable con todas las migraciones aplicadas
-- (incluida 20261229000000_tenant_isolation_hardening). Todo ocurre dentro de
-- una transacción que se revierte; solo datos ficticios.
--
-- Fase A: permisos efectivos tras la migración.
-- Fase B: intentos de cruce con dos restaurantes, owner/camarero/inactivo y un
--         usuario sin perfil, con los grants reales del repositorio.
-- Fase C: defensa en profundidad. Se simulan dentro de la transacción los
--         grants amplios observados en el remoto (ficha Orca 33) y se comprueba
--         que las políticas siguen bloqueando los cruces.
\if :{?report}
  SET p025.report = :'report';
\endif
BEGIN;

CREATE FUNCTION pg_temp.attempt(p_role text, p_uid uuid, p_sql text)
RETURNS text LANGUAGE plpgsql AS $$
BEGIN
  PERFORM set_config('request.jwt.claim.sub', COALESCE(p_uid::text, ''), true);
  PERFORM set_config('request.jwt.claims',
    CASE WHEN p_uid IS NULL THEN json_build_object('role', p_role)::text
         ELSE json_build_object('sub', p_uid, 'role', p_role)::text END, true);
  EXECUTE format('SET LOCAL ROLE %I', p_role);
  EXECUTE p_sql;
  RESET ROLE;
  RETURN 'ok';
EXCEPTION WHEN OTHERS THEN
  RETURN SQLSTATE || ' ' || SQLERRM;
END $$;

CREATE FUNCTION pg_temp.check_that(p_label text, p_got text, p_pattern text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF p_got IS NULL OR p_got !~ p_pattern THEN
    -- Modo informe (para documentar el estado previo): psql -v report=on
    IF current_setting('p025.report', true) = 'on' THEN
      RAISE NOTICE 'FAIL %  -> got [%] expected /%/', p_label, left(coalesce(p_got, 'NULL'), 90), p_pattern;
      RETURN;
    END IF;
    RAISE EXCEPTION 'FAIL %: got [%] expected /%/', p_label, p_got, p_pattern;
  END IF;
  RAISE NOTICE 'PASS %  -> %', p_label, left(p_got, 90);
END $$;

CREATE FUNCTION pg_temp.scalar_as(p_role text, p_uid uuid, p_sql text)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE v text;
BEGIN
  PERFORM set_config('request.jwt.claim.sub', COALESCE(p_uid::text, ''), true);
  PERFORM set_config('request.jwt.claims', json_build_object('sub', p_uid, 'role', p_role)::text, true);
  EXECUTE format('SET LOCAL ROLE %I', p_role);
  EXECUTE p_sql INTO v;
  RESET ROLE;
  RETURN v;
EXCEPTION WHEN OTHERS THEN
  RETURN SQLSTATE || ' ' || SQLERRM;
END $$;

-- Fase A ---------------------------------------------------------------------
DO $a$
DECLARE r record; n int;
BEGIN
  SELECT count(*) INTO n FROM pg_class c
  WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r','p','v','m','S')
    AND (has_table_privilege('anon', c.oid, 'SELECT') OR has_table_privilege('anon', c.oid, 'INSERT')
      OR has_table_privilege('anon', c.oid, 'UPDATE') OR has_table_privilege('anon', c.oid, 'DELETE')
      OR has_table_privilege('anon', c.oid, 'TRUNCATE') OR has_table_privilege('anon', c.oid, 'REFERENCES')
      OR has_table_privilege('anon', c.oid, 'TRIGGER'));
  PERFORM pg_temp.check_that('A1 anon sin privilegios en tablas de public', n::text, '^0$');

  SELECT count(*) INTO n FROM pg_class c
  WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r','p')
    AND (has_table_privilege('authenticated', c.oid, 'TRUNCATE')
      OR has_table_privilege('authenticated', c.oid, 'REFERENCES')
      OR has_table_privilege('authenticated', c.oid, 'TRIGGER'));
  PERFORM pg_temp.check_that('A2 authenticated sin TRUNCATE/REFERENCES/TRIGGER', n::text, '^0$');

  IF current_setting('server_version_num')::int >= 170000 THEN
    SELECT count(*) INTO n FROM pg_class c
    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r','p')
      AND (has_table_privilege('authenticated', c.oid, 'MAINTAIN') OR has_table_privilege('anon', c.oid, 'MAINTAIN'));
    PERFORM pg_temp.check_that('A3 sin MAINTAIN (LOCK/VACUUM) para clientes', n::text, '^0$');
  END IF;

  SELECT count(*) INTO n FROM pg_class c
  WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'S'
    AND (has_sequence_privilege('authenticated', c.oid, 'UPDATE') OR has_sequence_privilege('anon', c.oid, 'USAGE'));
  PERFORM pg_temp.check_that('A4 sin setval de clientes en secuencias', n::text, '^0$');

  SELECT count(*) INTO n FROM pg_proc p
  WHERE p.pronamespace = 'public'::regnamespace AND p.prosecdef AND has_function_privilege('anon', p.oid, 'EXECUTE');
  PERFORM pg_temp.check_that('A5 ninguna SECURITY DEFINER de public ejecutable por anon', n::text, '^0$');

  PERFORM pg_temp.check_that('A6 authenticated sin INSERT/UPDATE/DELETE en user_profiles',
    (has_table_privilege('authenticated','public.user_profiles','INSERT')
     OR has_table_privilege('authenticated','public.user_profiles','UPDATE')
     OR has_table_privilege('authenticated','public.user_profiles','DELETE'))::text, '^false$');
  PERFORM pg_temp.check_that('A7 authenticated sin INSERT/DELETE en tenants',
    (has_table_privilege('authenticated','public.tenants','INSERT')
     OR has_table_privilege('authenticated','public.tenants','DELETE'))::text, '^false$');

  -- Contratos de cliente que deben seguir disponibles para authenticated.
  FOR r IN SELECT unnest(ARRAY[
      'public.current_tenant_id()', 'public.current_user_role()',
      'public.ui_create_reservation(jsonb)', 'public.ui_transition_reservation(uuid,text,uuid)',
      'public.ui_set_table_status(uuid,text)', 'public.ui_get_settings()',
      'public.ui_update_tenant_settings(integer,text,text,text)',
      'public.assistant_execute_reservation(jsonb)',
      'public.assistant_table_candidates(date,time without time zone,integer,integer,uuid,uuid)']) AS fn
  LOOP
    PERFORM pg_temp.check_that('A8 authenticated conserva ' || r.fn,
      has_function_privilege('authenticated', r.fn::regprocedure, 'EXECUTE')::text, '^true$');
  END LOOP;
  PERFORM pg_temp.check_that('A9 helper privado no ejecutable por authenticated',
    coalesce(has_function_privilege('authenticated', to_regprocedure('app_private.enforce_rpc_acl()'), 'EXECUTE'), false)::text, '^false$');
END $a$;

-- Datos ficticios -------------------------------------------------------------
CREATE TEMP TABLE fx (k text PRIMARY KEY, v uuid);
GRANT SELECT ON fx TO authenticated, anon;
INSERT INTO fx VALUES
 ('ta', gen_random_uuid()), ('tb', gen_random_uuid()),
 ('owner_a', gen_random_uuid()), ('waiter_a', gen_random_uuid()), ('inactive_a', gen_random_uuid()),
 ('owner_b', gen_random_uuid()), ('stranger', gen_random_uuid()),
 ('room_a', gen_random_uuid()), ('room_b', gen_random_uuid()),
 ('type_a', gen_random_uuid()), ('type_b', gen_random_uuid()),
 ('desk_a', gen_random_uuid()), ('desk_a2', gen_random_uuid()), ('desk_b', gen_random_uuid()),
 ('grp_a', gen_random_uuid()), ('grp_b', gen_random_uuid()),
 ('shift_b', gen_random_uuid()), ('waiter_row_b', gen_random_uuid()),
 ('res_b', gen_random_uuid());

DO $fx$
DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
BEGIN
  INSERT INTO auth.users(id) SELECT (f->>k)::uuid FROM unnest(ARRAY['owner_a','waiter_a','inactive_a','owner_b','stranger']) k;
  INSERT INTO tenants(id, name, slug, stripe_secret_key) VALUES
    ((f->>'ta')::uuid, 'Ficticio A', 'ficticio-a-' || left(f->>'ta', 8), 'sk_test_ficticio'),
    ((f->>'tb')::uuid, 'Ficticio B', 'ficticio-b-' || left(f->>'tb', 8), NULL);
  INSERT INTO user_profiles(id, tenant_id, role, full_name, is_active) VALUES
    ((f->>'owner_a')::uuid, (f->>'ta')::uuid, 'owner', 'Owner A', true),
    ((f->>'waiter_a')::uuid, (f->>'ta')::uuid, 'waiter', 'Camarero A', true),
    ((f->>'inactive_a')::uuid, (f->>'ta')::uuid, 'manager', 'Inactivo A', false),
    ((f->>'owner_b')::uuid, (f->>'tb')::uuid, 'owner', 'Owner B', true);
  INSERT INTO rooms(id, tenant_id, name) VALUES ((f->>'room_a')::uuid, (f->>'ta')::uuid, 'Sala A'), ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES
    ((f->>'type_a')::uuid, (f->>'ta')::uuid, 'T4', 'square', 4), ((f->>'type_b')::uuid, (f->>'tb')::uuid, 'T4', 'square', 4);
  INSERT INTO tables(id, room_id, label, table_type_id) VALUES
    ((f->>'desk_a')::uuid, (f->>'room_a')::uuid, 'A1', (f->>'type_a')::uuid),
    ((f->>'desk_a2')::uuid, (f->>'room_a')::uuid, 'A2', (f->>'type_a')::uuid),
    ((f->>'desk_b')::uuid, (f->>'room_b')::uuid, 'B1', (f->>'type_b')::uuid);
  INSERT INTO table_groups(id, room_id) VALUES ((f->>'grp_a')::uuid, (f->>'room_a')::uuid), ((f->>'grp_b')::uuid, (f->>'room_b')::uuid);
  INSERT INTO table_group_members VALUES ((f->>'grp_a')::uuid, (f->>'desk_a')::uuid), ((f->>'grp_b')::uuid, (f->>'desk_b')::uuid);
  INSERT INTO shifts(id, tenant_id, name, start_time, end_time) VALUES ((f->>'shift_b')::uuid, (f->>'tb')::uuid, 'Comida B', '13:00', '16:00');
  INSERT INTO waiters(id, tenant_id, name) VALUES ((f->>'waiter_row_b')::uuid, (f->>'tb')::uuid, 'Camarero B');
  INSERT INTO reservations(id, tenant_id, room_id, table_id, guest_name, party_size, date, time)
    VALUES ((f->>'res_b')::uuid, (f->>'tb')::uuid, (f->>'room_b')::uuid, (f->>'desk_b')::uuid, 'Cliente B ficticio', 2, '2027-03-01', '20:00');
END $fx$;

-- Fase B / C ------------------------------------------------------------------
CREATE FUNCTION pg_temp.cross_tenant_suite(p_phase text) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
  f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
  oa uuid := (f->>'owner_a')::uuid; wa uuid := (f->>'waiter_a')::uuid;
  ia uuid := (f->>'inactive_a')::uuid; st uuid := (f->>'stranger')::uuid;
  deny text := '^(42501|P0001 not_authenticated|P0001 not_authorized)';
  got text;
BEGIN
  -- Alta de perfil como owner de A por un usuario sin perfil (G01).
  got := pg_temp.attempt('authenticated', st, format(
    $q$INSERT INTO public.user_profiles(id, tenant_id, role, full_name) VALUES (%L, %L, 'owner', 'Intruso')$q$, st, f->>'ta'));
  PERFORM pg_temp.check_that(p_phase || ' B1 usuario sin perfil no se une a A como owner', got, '^42501');

  -- Alta de tenant anónima (G02).
  got := pg_temp.attempt('anon', NULL, $q$INSERT INTO public.tenants(name, slug) VALUES ('anon', 'anon-ficticio')$q$);
  PERFORM pg_temp.check_that(p_phase || ' B2 anon no crea tenants', got, '^42501');

  -- Autoascenso de camarero (G03).
  got := pg_temp.attempt('authenticated', wa, format(
    $q$UPDATE public.user_profiles SET role = 'owner' WHERE id = %L$q$, wa));
  IF got = 'ok' THEN
    got := (SELECT role FROM public.user_profiles WHERE id = wa);
    PERFORM pg_temp.check_that(p_phase || ' B3 camarero no se asciende', got, '^waiter$');
  ELSE
    PERFORM pg_temp.check_that(p_phase || ' B3 camarero no se asciende', got, '^42501');
  END IF;

  -- Reactivarse a sí mismo siendo inactivo.
  got := pg_temp.attempt('authenticated', ia, format(
    $q$UPDATE public.user_profiles SET is_active = true WHERE id = %L$q$, ia));
  got := CASE WHEN got = 'ok' THEN (SELECT is_active::text FROM public.user_profiles WHERE id = ia) ELSE got END;
  PERFORM pg_temp.check_that(p_phase || ' B4 inactivo no se reactiva', got, '^(false|42501)');

  -- Lecturas cruzadas.
  got := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT count(*) FROM public.reservations WHERE tenant_id = %L$q$, f->>'tb'));
  PERFORM pg_temp.check_that(p_phase || ' B5 owner A no ve reservas de B', got, '^0$');
  got := pg_temp.scalar_as('authenticated', oa, $q$SELECT count(*) FROM public.rooms$q$);
  PERFORM pg_temp.check_that(p_phase || ' B6 owner A solo ve su sala', got, '^1$');

  -- Inactivo (G08).
  got := pg_temp.scalar_as('authenticated', ia, $q$SELECT coalesce(public.current_tenant_id()::text, 'null')$q$);
  PERFORM pg_temp.check_that(p_phase || ' B7 inactivo sin tenant', got, '^null$');
  got := pg_temp.scalar_as('authenticated', ia, $q$SELECT count(*) FROM public.rooms$q$);
  PERFORM pg_temp.check_that(p_phase || ' B8 inactivo no lee salas', got, '^0$');
  got := pg_temp.attempt('authenticated', ia, $q$SELECT public.assistant_execute_reservation('{"action":"create_reservation","guest_name":"Z","party_size":2,"date":"2027-03-02","time":"13:00"}')$q$);
  PERFORM pg_temp.check_that(p_phase || ' B9 inactivo no reserva por voz', got, deny);
  got := pg_temp.attempt('authenticated', ia, $q$SELECT public.ui_create_reservation('{"guest_name":"Z","party_size":2,"date":"2027-03-02","time":"13:00"}')$q$);
  PERFORM pg_temp.check_that(p_phase || ' B10 inactivo no reserva por formulario', got, deny);

  -- anon y RPC (G05).
  got := pg_temp.attempt('anon', NULL, $q$SELECT public.ui_create_reservation('{"guest_name":"Z","party_size":2,"date":"2027-03-02","time":"13:00"}')$q$);
  PERFORM pg_temp.check_that(p_phase || ' B11 anon no ejecuta ui_create_reservation', got, '^42501');
  got := pg_temp.attempt('anon', NULL, $q$TRUNCATE public.reservation_logs$q$);
  PERFORM pg_temp.check_that(p_phase || ' B12 anon no vacía tablas', got, '^42501');
  -- setval no es transaccional: se reescribe el valor que se acaba de obtener
  -- para no alterar la numeración si el intento prospera (modo informe).
  got := pg_temp.attempt('authenticated', oa,
    $q$SELECT setval('public.reservation_number_seq', nextval('public.reservation_number_seq'))$q$);
  PERFORM pg_temp.check_that(p_phase || ' B13 personal no reinicia la numeración', got, '^42501');

  -- Escrituras directas con referencias de B (G07, G10).
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.reservations(tenant_id, room_id, table_id, guest_name, party_size, date, time)
       VALUES (%L, %L, %L, 'X', 2, '2027-03-02', '13:00')$q$, f->>'ta', f->>'room_b', f->>'desk_b'));
  -- Con #21 el disparador guard_booking rechaza antes que la política (P0001 invalid_room).
  PERFORM pg_temp.check_that(p_phase || ' B14 insert directo con sala/mesa de B', got, '^(42501|P0001 invalid_room)');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.reservations(tenant_id, shift_id, waiter_id, guest_name, party_size, date, time)
       VALUES (%L, %L, %L, 'X', 2, '2027-03-02', '13:00')$q$, f->>'ta', f->>'shift_b', f->>'waiter_row_b'));
  PERFORM pg_temp.check_that(p_phase || ' B15 insert directo con turno/camarero de B', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.table_group_members(group_id, table_id) VALUES (%L, %L)$q$, f->>'grp_a', f->>'desk_b'));
  -- Con #21 el disparador guard_membership rechaza antes que la política (P0001 invalid_member).
  PERFORM pg_temp.check_that(p_phase || ' B16 mesa de B en grupo de A', got, '^(42501|P0001 invalid_member)');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.tables(room_id, label, table_type_id) VALUES (%L, 'X', %L)$q$, f->>'room_a', f->>'type_b'));
  PERFORM pg_temp.check_that(p_phase || ' B17 mesa de A con tipo de B', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.tables(room_id, label) VALUES (%L, 'X')$q$, f->>'room_b'));
  PERFORM pg_temp.check_that(p_phase || ' B18 mesa en sala de B', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$UPDATE public.reservations SET guest_name = 'pisado' WHERE id = %L$q$, f->>'res_b'));
  got := CASE WHEN got = 'ok' THEN (SELECT guest_name FROM public.reservations WHERE id = (f->>'res_b')::uuid) ELSE got END;
  PERFORM pg_temp.check_that(p_phase || ' B19 owner A no modifica reservas de B', got, '^(Cliente B ficticio|42501)');

  -- Sin falsos positivos: el flujo legítimo sigue funcionando.
  got := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT public.ui_create_reservation(jsonb_build_object('guest_name','Legítima','party_size',2,'date','2027-03-03','time',%L,'room_id',%L,'table_id',%L))->>'status'$q$,
    CASE WHEN p_phase = '[repo]' THEN '13:00' ELSE '16:00' END, f->>'room_a', f->>'desk_a2'));
  PERFORM pg_temp.check_that(p_phase || ' B20 owner A reserva en su mesa', got, '^confirmed$');
  got := pg_temp.scalar_as('authenticated', wa, $q$SELECT public.ui_get_settings()->>'tenant_name'$q$);
  PERFORM pg_temp.check_that(p_phase || ' B21 camarero A lee Ajustes por RPC', got, '^Ficticio A$');
END $$;

SELECT pg_temp.cross_tenant_suite('[repo]');

-- Fase C: grants amplios como en el remoto (solo dentro de esta transacción).
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO anon, authenticated;
DO $c$
DECLARE
  f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
  oa uuid := (f->>'owner_a')::uuid;
  got text;
BEGIN
  PERFORM pg_temp.cross_tenant_suite('[grants-remotos]');
  -- Con UPDATE concedido, el cruce de referencias lo frena la política.
  got := pg_temp.attempt('authenticated', oa, format(
    $q$UPDATE public.reservations SET room_id = %L WHERE guest_name = 'Legítima'$q$, f->>'room_b'));
  -- Con #21 guard_booking impide cambiar la asignación por UPDATE directo (P0001 immutable_allocation).
  PERFORM pg_temp.check_that('[grants-remotos] C1 UPDATE directo a sala de B', got, '^(42501|P0001 immutable_allocation)');
  got := pg_temp.attempt('authenticated', oa, $q$UPDATE public.reservations SET notes = 'ok propia' WHERE guest_name = 'Legítima'$q$);
  PERFORM pg_temp.check_that('[grants-remotos] C2 UPDATE directo propio permitido', got, '^ok$');
END $c$;

ROLLBACK;
\echo 'tenant_isolation: OK'
