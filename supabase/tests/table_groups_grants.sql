-- P0 #25 · Unir mesas (table_groups / table_group_members) con los grants del repo.
-- Ejecutar con: psql -X -v ON_ERROR_STOP=1 -f supabase/tests/table_groups_grants.sql
-- contra una base local desechable construida solo con las migraciones del
-- repo. Modo informe (lista los FAIL sin abortar): -v report=on.
-- Antes de 20261229020000 fallan G1–G4 con 42501; después pasan todas.
-- Todo ocurre en una transacción que se revierte; solo datos ficticios.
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
  PERFORM set_config('request.jwt.claims', json_build_object('sub', p_uid, 'role', p_role)::text, true);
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

-- Datos ficticios: restaurantes A y B -----------------------------------------
CREATE TEMP TABLE fx (k text PRIMARY KEY, v uuid);
GRANT SELECT ON fx TO authenticated, anon;
INSERT INTO fx SELECT k, gen_random_uuid() FROM unnest(ARRAY[
  'ta','tb','owner_a','waiter_a','owner_b','stranger','room_a','room_b','type_a','type_b',
  'a5','a6','a7','b1','b2','grp_a_empty','grp_a_used','grp_b','new_a','new_w']) k;

DO $fx$
DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
BEGIN
  INSERT INTO auth.users(id) SELECT (f->>k)::uuid FROM unnest(ARRAY['owner_a','waiter_a','owner_b','stranger']) k;
  INSERT INTO tenants(id, name, slug) VALUES
    ((f->>'ta')::uuid, 'Ficticio A', 'grp-ficticio-a-' || left(f->>'ta', 8)),
    ((f->>'tb')::uuid, 'Ficticio B', 'grp-ficticio-b-' || left(f->>'tb', 8));
  INSERT INTO user_profiles(id, tenant_id, role, full_name, is_active) VALUES
    ((f->>'owner_a')::uuid, (f->>'ta')::uuid, 'owner', 'Owner A', true),
    ((f->>'waiter_a')::uuid, (f->>'ta')::uuid, 'waiter', 'Camarero A', true),
    ((f->>'owner_b')::uuid, (f->>'tb')::uuid, 'owner', 'Owner B', true);
  INSERT INTO rooms(id, tenant_id, name) VALUES
    ((f->>'room_a')::uuid, (f->>'ta')::uuid, 'Sala A'), ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES
    ((f->>'type_a')::uuid, (f->>'ta')::uuid, 'T4', 'square', 4), ((f->>'type_b')::uuid, (f->>'tb')::uuid, 'T4', 'square', 4);
  INSERT INTO tables(id, room_id, label, table_type_id) VALUES
    ((f->>'a5')::uuid, (f->>'room_a')::uuid, 'Mesa 5', (f->>'type_a')::uuid),
    ((f->>'a6')::uuid, (f->>'room_a')::uuid, 'Mesa 6', (f->>'type_a')::uuid),
    ((f->>'a7')::uuid, (f->>'room_a')::uuid, 'Mesa 7', (f->>'type_a')::uuid),
    ((f->>'b1')::uuid, (f->>'room_b')::uuid, 'B1', (f->>'type_b')::uuid),
    ((f->>'b2')::uuid, (f->>'room_b')::uuid, 'B2', (f->>'type_b')::uuid);
  INSERT INTO table_groups(id, room_id, label) VALUES
    ((f->>'grp_a_empty')::uuid, (f->>'room_a')::uuid, 'vacío A'),
    ((f->>'grp_a_used')::uuid, (f->>'room_a')::uuid, '6+7'),
    ((f->>'grp_b')::uuid, (f->>'room_b')::uuid, 'B1+B2');
  INSERT INTO table_group_members VALUES
    ((f->>'grp_a_used')::uuid, (f->>'a6')::uuid), ((f->>'grp_a_used')::uuid, (f->>'a7')::uuid),
    ((f->>'grp_b')::uuid, (f->>'b1')::uuid), ((f->>'grp_b')::uuid, (f->>'b2')::uuid);
END $fx$;

DO $t$
DECLARE
  f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
  oa uuid := (f->>'owner_a')::uuid; wa uuid := (f->>'waiter_a')::uuid;
  ob uuid := (f->>'owner_b')::uuid; st uuid := (f->>'stranger')::uuid;
  got text;
BEGIN
  -- Flujo real de A (mergeTables en web, GroupRepository en Android).
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.table_groups(id, room_id, label, is_active) VALUES (%L, %L, '5+6', true) RETURNING id$q$, f->>'new_a', f->>'room_a'));
  PERFORM pg_temp.check_that('G1 owner A crea grupo en su sala', got, '^ok 1$');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.table_group_members(group_id, table_id) VALUES (%L, %L), (%L, %L)$q$,
    f->>'grp_a_empty', f->>'a5', f->>'grp_a_empty', f->>'a6'));
  PERFORM pg_temp.check_that('G2 owner A añade mesas 5 y 6 a su grupo', got, '^ok 2$');
  got := pg_temp.attempt('authenticated', wa, format(
    $q$INSERT INTO public.table_groups(id, room_id, label) VALUES (%L, %L, '5+7')$q$, f->>'new_w', f->>'room_a'));
  PERFORM pg_temp.check_that('G3 camarero A crea grupo (Android)', got, '^ok 1$');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$DELETE FROM public.table_groups WHERE id = %L$q$, f->>'grp_a_used'));
  PERFORM pg_temp.check_that('G4 owner A separa su grupo (splitGroup)', got, '^ok 1$');
  PERFORM pg_temp.check_that('G5 los miembros del grupo separado se borran en cascada',
    (SELECT count(*)::text FROM table_group_members WHERE group_id = (f->>'grp_a_used')::uuid), '^0$');
  PERFORM pg_temp.check_that('G6 owner A lee su grupo con miembros (embed)',
    pg_temp.scalar_as('authenticated', oa, format(
      $q$SELECT count(*) FROM public.table_groups g JOIN public.table_group_members m ON m.group_id = g.id WHERE g.room_id = %L$q$, f->>'room_a')),
    '^2$');

  -- Cruces con B.
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.table_groups(room_id, label) VALUES (%L, 'intruso')$q$, f->>'room_b'));
  PERFORM pg_temp.check_that('G7 owner A no crea grupo en sala de B', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.table_group_members(group_id, table_id) VALUES (%L, %L)$q$, f->>'grp_a_empty', f->>'b1'));
  PERFORM pg_temp.check_that('G8 owner A no mete mesa de B en su grupo', got, '^(42501|P0001 invalid_member)');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.table_group_members(group_id, table_id) VALUES (%L, %L)$q$, f->>'grp_b', f->>'a7'));
  PERFORM pg_temp.check_that('G9 owner A no mete su mesa en grupo de B', got, '^(42501|P0001 invalid_member)');
  got := pg_temp.attempt('authenticated', oa, format(
    $q$INSERT INTO public.table_group_members(group_id, table_id) VALUES (%L, %L)$q$, f->>'grp_b', f->>'b1'));
  PERFORM pg_temp.check_that('G10 owner A no añade miembros a grupo de B', got, '^(42501|P0001 invalid_member)');
  PERFORM pg_temp.check_that('G11 owner A no ve grupos de B',
    pg_temp.scalar_as('authenticated', oa, format($q$SELECT count(*) FROM public.table_groups WHERE id = %L$q$, f->>'grp_b')), '^0$');
  PERFORM pg_temp.check_that('G12 owner A no ve miembros de B',
    pg_temp.scalar_as('authenticated', oa, format($q$SELECT count(*) FROM public.table_group_members WHERE group_id = %L$q$, f->>'grp_b')), '^0$');
  got := pg_temp.attempt('authenticated', oa, format($q$DELETE FROM public.table_groups WHERE id = %L$q$, f->>'grp_b'));
  PERFORM pg_temp.check_that('G13 owner A no borra grupo de B', got, '^(ok 0|42501)');
  got := pg_temp.attempt('authenticated', oa, format($q$DELETE FROM public.table_group_members WHERE group_id = %L$q$, f->>'grp_b'));
  PERFORM pg_temp.check_that('G14 owner A no borra miembros de B', got, '^(ok 0|42501)');
  got := pg_temp.attempt('authenticated', oa, format($q$UPDATE public.table_groups SET label = 'x' WHERE id = %L$q$, f->>'grp_b'));
  PERFORM pg_temp.check_that('G15 owner A no edita grupo de B', got, '^(ok 0|42501)');
  PERFORM pg_temp.check_that('G16 el grupo de B sigue intacto',
    (SELECT count(*)::text FROM table_group_members m JOIN table_groups g ON g.id = m.group_id
      WHERE g.id = (f->>'grp_b')::uuid AND g.label = 'B1+B2'), '^2$');
  got := pg_temp.attempt('authenticated', ob, format(
    $q$INSERT INTO public.table_group_members(group_id, table_id) VALUES (%L, %L)$q$, f->>'grp_a_empty', f->>'a7'));
  PERFORM pg_temp.check_that('G17 owner B no añade miembros a grupo de A', got, '^(42501|P0001 invalid_member)');
  got := pg_temp.attempt('authenticated', st, format(
    $q$INSERT INTO public.table_groups(room_id, label) VALUES (%L, 'x')$q$, f->>'room_a'));
  PERFORM pg_temp.check_that('G18 usuario sin perfil no crea grupo', got, '^42501');

  -- anon.
  got := pg_temp.attempt('anon', NULL, format($q$INSERT INTO public.table_groups(room_id, label) VALUES (%L, 'x')$q$, f->>'room_a'));
  PERFORM pg_temp.check_that('G19 anon no crea grupos', got, '^42501');
  got := pg_temp.attempt('anon', NULL, format(
    $q$INSERT INTO public.table_group_members(group_id, table_id) VALUES (%L, %L)$q$, f->>'grp_a_empty', f->>'a7'));
  PERFORM pg_temp.check_that('G20 anon no añade miembros', got, '^42501');
  got := pg_temp.attempt('anon', NULL, $q$SELECT 1 FROM public.table_groups LIMIT 1$q$);
  PERFORM pg_temp.check_that('G21 anon no lee grupos', got, '^42501');
  got := pg_temp.attempt('anon', NULL, format($q$DELETE FROM public.table_groups WHERE id = %L$q$, f->>'grp_b'));
  PERFORM pg_temp.check_that('G22 anon no borra grupos', got, '^42501');

  -- Privilegios mínimos: nada de UPDATE ni DELETE directo de miembros.
  PERFORM pg_temp.check_that('G23 authenticated sin UPDATE en table_groups',
    has_table_privilege('authenticated', 'public.table_groups', 'UPDATE')::text, '^false$');
  PERFORM pg_temp.check_that('G24 authenticated sin UPDATE/DELETE en table_group_members',
    (has_table_privilege('authenticated', 'public.table_group_members', 'UPDATE')
     OR has_table_privilege('authenticated', 'public.table_group_members', 'DELETE'))::text, '^false$');
  PERFORM pg_temp.check_that('G25 anon sin privilegios en grupos',
    (SELECT count(*)::text FROM unnest(ARRAY['public.table_groups','public.table_group_members']) t,
       unnest(ARRAY['SELECT','INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) p
     WHERE has_table_privilege('anon', t, p)), '^0$');
END $t$;

ROLLBACK;
\echo 'table_groups_grants: OK'
