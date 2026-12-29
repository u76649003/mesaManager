-- P0 #25 / #28 · ui_create_reservation: solapes de mesas físicas, medianoche y
-- duración 15–720 (defectos reproducidos por la regresión de la PR #31).
-- psql -X -v ON_ERROR_STOP=1 -f supabase/tests/reservation_overlap.sql
-- Modo informe (documentar el estado previo sin abortar): -v report=on
-- Todo dentro de una transacción revertida; solo datos ficticios, dos restaurantes.
\if :{?report}
  SET p025.report = :'report';
\endif
BEGIN;

CREATE FUNCTION pg_temp.book(p_uid uuid, p_data jsonb) RETURNS text
LANGUAGE plpgsql AS $$
DECLARE r jsonb;
BEGIN
  PERFORM set_config('request.jwt.claim.sub', p_uid::text, true);
  PERFORM set_config('request.jwt.claims', json_build_object('sub', p_uid, 'role', 'authenticated')::text, true);
  SET LOCAL ROLE authenticated;
  r := public.ui_create_reservation(p_data);
  RESET ROLE;
  RETURN 'ok ' || (r->>'id');
EXCEPTION WHEN OTHERS THEN
  RETURN SQLERRM;
END $$;

CREATE FUNCTION pg_temp.check_that(p_label text, p_got text, p_pattern text) RETURNS void
LANGUAGE plpgsql AS $$
BEGIN
  IF p_got IS NULL OR p_got !~ p_pattern THEN
    IF current_setting('p025.report', true) = 'on' THEN
      RAISE NOTICE 'FAIL %  -> got [%] expected /%/', p_label, left(coalesce(p_got, 'NULL'), 80), p_pattern;
      RETURN;
    END IF;
    RAISE EXCEPTION 'FAIL %: got [%] expected /%/', p_label, p_got, p_pattern;
  END IF;
  RAISE NOTICE 'PASS %  -> %', p_label, left(p_got, 60);
END $$;

DO $t$
DECLARE
  ta uuid := gen_random_uuid(); tb uuid := gen_random_uuid();
  oa uuid := gen_random_uuid(); ob uuid := gen_random_uuid();
  ra uuid := gen_random_uuid(); rb uuid := gen_random_uuid();
  tta uuid := gen_random_uuid(); ttb uuid := gen_random_uuid();
  m5 uuid := gen_random_uuid(); m6 uuid := gen_random_uuid(); m7 uuid := gen_random_uuid();
  b1 uuid := gen_random_uuid();
  g56 uuid := gen_random_uuid(); g67 uuid := gen_random_uuid();
  d date := DATE '2030-06-14';
  base jsonb;
  ok text := '^ok ';
  conflict text := '^table_conflict$';
  bad_duration text := '^invalid_duration$';
BEGIN
  INSERT INTO auth.users(id) VALUES (oa), (ob);
  INSERT INTO tenants(id, name, slug) VALUES
    (ta, 'Ficticio A', 'solapes-a-' || left(ta::text, 8)), (tb, 'Ficticio B', 'solapes-b-' || left(tb::text, 8));
  INSERT INTO user_profiles(id, tenant_id, role, full_name) VALUES (oa, ta, 'owner', 'Owner A'), (ob, tb, 'owner', 'Owner B');
  INSERT INTO rooms(id, tenant_id, name) VALUES (ra, ta, 'Sala A'), (rb, tb, 'Sala B');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES (tta, ta, 'T4', 'square', 4), (ttb, tb, 'T4', 'square', 4);
  INSERT INTO tables(id, room_id, label, table_type_id) VALUES
    (m5, ra, 'Mesa 5', tta), (m6, ra, 'Mesa 6', tta), (m7, ra, 'Mesa 7', tta), (b1, rb, 'Mesa 6', ttb);
  INSERT INTO table_groups(id, room_id, label) VALUES (g56, ra, 'G56'), (g67, ra, 'G67');
  INSERT INTO table_group_members VALUES (g56, m5), (g56, m6), (g67, m6), (g67, m7);

  base := jsonb_build_object('guest_name', 'Cliente ficticio', 'party_size', 2, 'room_id', ra);

  -- 1. Mesas físicas compartidas entre grupo y mesa suelta, y entre grupos.
  PERFORM pg_temp.check_that('O1 G56 14:00 (90 min)',
    pg_temp.book(oa, base || jsonb_build_object('group_id', g56, 'date', d, 'time', '14:00')), ok);
  PERFORM pg_temp.check_that('O2 mesa 6 14:15 choca con G56 [fallo 1]',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m6, 'date', d, 'time', '14:15')), conflict);
  PERFORM pg_temp.check_that('O3 G67 15:00 comparte mesa 6 con G56 [fallo 1]',
    pg_temp.book(oa, base || jsonb_build_object('group_id', g67, 'date', d, 'time', '15:00')), conflict);
  PERFORM pg_temp.check_that('O4 mesa 7 14:15 es independiente (control)',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m7, 'date', d, 'time', '14:15')), ok);
  PERFORM pg_temp.check_that('O5 G67 15:30 choca con mesa 7 (14:15-15:45)',
    pg_temp.book(oa, base || jsonb_build_object('group_id', g67, 'date', d, 'time', '15:30')), conflict);
  PERFORM pg_temp.check_that('O6 mesa 6 15:30 libre al terminar G56 (semiabierto)',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m6, 'date', d, 'time', '15:30', 'duration_minutes', 60)), ok);

  -- 2. Medianoche.
  PERFORM pg_temp.check_that('O7 mesa 5 23:00 (90 min, termina 00:30)',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m5, 'date', d, 'time', '23:00')), ok);
  PERFORM pg_temp.check_that('O8 mesa 5 23:30 mismo día [fallo 2]',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m5, 'date', d, 'time', '23:30')), conflict);
  PERFORM pg_temp.check_that('O9 mesa 5 00:15 del día siguiente [fallo 2]',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m5, 'date', d + 1, 'time', '00:15')), conflict);
  PERFORM pg_temp.check_that('O10 G56 00:00 del día siguiente (incluye mesa 5) [fallo 2]',
    pg_temp.book(oa, base || jsonb_build_object('group_id', g56, 'date', d + 1, 'time', '00:00')), conflict);
  PERFORM pg_temp.check_that('O11 mesa 5 00:30 del día siguiente (semiabierto)',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m5, 'date', d + 1, 'time', '00:30')), ok);
  PERFORM pg_temp.check_that('O12 mesa 6 22:00 del día anterior hasta 23:15 no choca con nada',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m6, 'date', d - 1, 'time', '22:00', 'duration_minutes', 75)), ok);

  -- 3. Duración 15–720.
  PERFORM pg_temp.check_that('O13 duración 5 [fallo 3]',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m7, 'date', d + 3, 'time', '10:00', 'duration_minutes', 5)), bad_duration);
  PERFORM pg_temp.check_that('O14 duración 1000 [fallo 3]',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m7, 'date', d + 4, 'time', '10:00', 'duration_minutes', 1000)), bad_duration);
  PERFORM pg_temp.check_that('O15 duración 14 [fallo 3]',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m7, 'date', d + 5, 'time', '10:00', 'duration_minutes', 14)), bad_duration);
  PERFORM pg_temp.check_that('O16 duración 721 [fallo 3]',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m7, 'date', d + 6, 'time', '10:00', 'duration_minutes', 721)), bad_duration);
  PERFORM pg_temp.check_that('O17 duración 15 (límite)',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m7, 'date', d + 7, 'time', '10:00', 'duration_minutes', 15)), ok);
  PERFORM pg_temp.check_that('O18 duración 720 (límite)',
    pg_temp.book(oa, base || jsonb_build_object('table_id', m7, 'date', d + 8, 'time', '10:00', 'duration_minutes', 720)), ok);
  PERFORM pg_temp.check_that('O19 sin mesa también valida duración [fallo 3]',
    pg_temp.book(oa, jsonb_build_object('guest_name', 'Sin mesa', 'party_size', 2, 'date', d + 9, 'time', '10:00', 'duration_minutes', 1000)), bad_duration);

  -- Dos restaurantes: B reserva a la misma hora sin falsos conflictos.
  PERFORM pg_temp.check_that('O20 restaurante B 14:15 en su mesa (sin cruce con A)',
    pg_temp.book(ob, jsonb_build_object('guest_name', 'Cliente B', 'party_size', 2, 'room_id', rb, 'table_id', b1, 'date', d, 'time', '14:15')), ok);
  PERFORM pg_temp.check_that('O21 restaurante B 23:30 en su mesa',
    pg_temp.book(ob, jsonb_build_object('guest_name', 'Cliente B', 'party_size', 2, 'room_id', rb, 'table_id', b1, 'date', d, 'time', '23:30')), ok);
END $t$;

ROLLBACK;
\echo 'reservation_overlap: OK'
