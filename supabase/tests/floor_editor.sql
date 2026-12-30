-- F2 · Editor del plano y deshacer uniones con revoke_tables_write aplicada.
-- Ejecutar con: psql -X -v ON_ERROR_STOP=1 -f supabase/tests/floor_editor.sql
-- contra una base local desechable con todas las migraciones del repo.
-- Modo informe (lista los FAIL sin abortar): -v report=on.
-- Sin 20261229100000 fallan todas con 42883 (función inexistente).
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
  'ta','tb','owner_a','waiter_a','owner_b','room_a','room_b','type_a','type_b',
  'a1','a2','a3','a4','b1','g_free','g_live','res_live','res_done','res_other']) k;

DO $fx$
DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
BEGIN
  INSERT INTO auth.users(id) SELECT (f->>k)::uuid FROM unnest(ARRAY['owner_a','waiter_a','owner_b']) k;
  INSERT INTO tenants(id, name, slug) VALUES
    ((f->>'ta')::uuid, 'Ficticio A', 'fe-ficticio-a-' || left(f->>'ta', 8)),
    ((f->>'tb')::uuid, 'Ficticio B', 'fe-ficticio-b-' || left(f->>'tb', 8));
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
    ((f->>'a2')::uuid, (f->>'room_a')::uuid, 'A2', (f->>'type_a')::uuid),
    ((f->>'a3')::uuid, (f->>'room_a')::uuid, 'A3', (f->>'type_a')::uuid),
    ((f->>'a4')::uuid, (f->>'room_a')::uuid, 'A4', (f->>'type_a')::uuid),
    ((f->>'b1')::uuid, (f->>'room_b')::uuid, 'B1', (f->>'type_b')::uuid);
  INSERT INTO table_groups(id, room_id, label) VALUES
    ((f->>'g_free')::uuid, (f->>'room_a')::uuid, 'A1+A2'),
    ((f->>'g_live')::uuid, (f->>'room_a')::uuid, 'A3+A4');
  INSERT INTO table_group_members VALUES
    ((f->>'g_free')::uuid, (f->>'a1')::uuid), ((f->>'g_free')::uuid, (f->>'a2')::uuid),
    ((f->>'g_live')::uuid, (f->>'a3')::uuid), ((f->>'g_live')::uuid, (f->>'a4')::uuid);
  INSERT INTO reservations(id, tenant_id, room_id, group_id, table_id, guest_name, party_size, date, time, status) VALUES
    ((f->>'res_done')::uuid, (f->>'ta')::uuid, (f->>'room_a')::uuid, (f->>'g_free')::uuid, NULL, 'Cliente Cerrado', 6, current_date - 1, '20:30', 'completed'),
    ((f->>'res_live')::uuid, (f->>'ta')::uuid, (f->>'room_a')::uuid, (f->>'g_live')::uuid, NULL, 'Cliente Vivo', 6, current_date + 1, '20:30', 'confirmed'),
    ((f->>'res_other')::uuid, (f->>'ta')::uuid, (f->>'room_a')::uuid, NULL, (f->>'a1')::uuid, 'Cliente Mesa', 2, current_date + 2, '21:00', 'confirmed');
END $fx$;

DO $t$
DECLARE
  f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
  oa uuid := (f->>'owner_a')::uuid; wa uuid := (f->>'waiter_a')::uuid; ob uuid := (f->>'owner_b')::uuid;
  got text;
BEGIN
  -- La vía directa sigue cerrada (revoke_tables_write).
  got := pg_temp.attempt('authenticated', oa, format($q$UPDATE public.tables SET position_x = 1 WHERE id = %L$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E0 UPDATE directo en tables sigue revocado', got, '^42501');

  -- Mover / editar.
  got := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT public.ui_upsert_table(%L, '{"position_x": 321.5, "position_y": 123}')$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E1 owner A mueve su mesa', got, f->>'a2');
  PERFORM pg_temp.check_that('E1b posición guardada y resto intacto',
    (SELECT position_x || '/' || position_y || '/' || label FROM tables WHERE id = (f->>'a2')::uuid), '^321.5/123/A2$');
  got := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT public.ui_upsert_table(%L, '{"label": " A2 bis ", "rotation": 90, "status": "occupied"}')$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E2 owner A renombra y gira (status se ignora)', got, f->>'a2');
  PERFORM pg_temp.check_that('E2b label recortado, estado sin cambiar',
    (SELECT label || '/' || rotation || '/' || status FROM tables WHERE id = (f->>'a2')::uuid), '^A2 bis/90/available$');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_upsert_table(%L, '{"label": "  "}')$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E3 label vacío rechazado', got, '^22023');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_upsert_table(%L, '{"table_type_id": "%s"}')$q$, f->>'a2', f->>'type_b'));
  PERFORM pg_temp.check_that('E4 tipo de otro restaurante rechazado', got, '^42501');
  got := pg_temp.scalar_as('authenticated', ob, format($q$SELECT public.ui_upsert_table(%L, '{"position_x": 1}')$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E5 owner B no mueve mesas de A', got, '^42501');
  got := pg_temp.scalar_as('authenticated', wa, format($q$SELECT public.ui_upsert_table(%L, '{"position_x": 1}')$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E6 camarero no edita el plano', got, '^42501');
  got := pg_temp.scalar_as('anon', NULL, format($q$SELECT public.ui_upsert_table(%L, '{"position_x": 1}')$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E7 anon sin EXECUTE', got, '^42501');

  -- Crear.
  got := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT public.ui_upsert_table(NULL, '{"room_id": "%s", "table_type_id": "%s", "label": "A9", "position_x": 50, "position_y": 60}')$q$,
    f->>'room_a', f->>'type_a'));
  PERFORM pg_temp.check_that('E8 owner A crea mesa', got, '^[0-9a-f-]{36}$');
  PERFORM pg_temp.check_that('E8b mesa creada disponible en su sala',
    (SELECT status || '/' || position_x FROM tables WHERE id = got::uuid AND room_id = (f->>'room_a')::uuid), '^available/50$');
  got := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT public.ui_upsert_table(NULL, '{"room_id": "%s", "label": "X"}')$q$, f->>'room_b'));
  PERFORM pg_temp.check_that('E9 no crea mesas en sala ajena', got, '^42501');

  -- Eliminar (baja lógica).
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_table(%L)$q$, f->>'a1'));
  PERFORM pg_temp.check_that('E10 mesa con reserva viva no se elimina', got, '^PT409');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_table(%L)$q$, f->>'a4'));
  PERFORM pg_temp.check_that('E11 mesa de una unión con reserva viva no se elimina', got, '^PT409');
  got := pg_temp.scalar_as('authenticated', ob, format($q$SELECT public.ui_delete_table(%L)$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E12 owner B no elimina mesas de A', got, '^42501');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_table(%L)$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E13 owner A elimina mesa libre', got, f->>'a2');
  PERFORM pg_temp.check_that('E13b baja lógica: la fila sigue, inactiva',
    (SELECT is_active::text FROM tables WHERE id = (f->>'a2')::uuid), '^false$');
  PERFORM pg_temp.check_that('E13c la unión A1+A2 queda desactivada',
    (SELECT is_active::text FROM table_groups WHERE id = (f->>'g_free')::uuid), '^false$');
  PERFORM pg_temp.check_that('E13d la reserva cerrada conserva su group_id',
    (SELECT (group_id = (f->>'g_free')::uuid)::text FROM reservations WHERE id = (f->>'res_done')::uuid), '^true$');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_upsert_table(%L, '{"position_x": 1}')$q$, f->>'a2'));
  PERFORM pg_temp.check_that('E14 una mesa eliminada no se edita', got, '^42501');

  -- Deshacer uniones (splitGroup).
  UPDATE table_groups SET is_active = true WHERE id = (f->>'g_free')::uuid;
  got := pg_temp.scalar_as('authenticated', wa, format($q$SELECT public.ui_split_group(%L)$q$, f->>'g_live'));
  PERFORM pg_temp.check_that('S1 unión con reserva viva: no se deshace', got, '^false$');
  PERFORM pg_temp.check_that('S1b sigue activa y con sus 2 mesas',
    (SELECT g.is_active::text || '/' || count(m.*) FROM table_groups g JOIN table_group_members m ON m.group_id = g.id
     WHERE g.id = (f->>'g_live')::uuid GROUP BY g.is_active), '^true/2$');
  got := pg_temp.scalar_as('authenticated', ob, format($q$SELECT public.ui_split_group(%L)$q$, f->>'g_free'));
  PERFORM pg_temp.check_that('S2 owner B no deshace uniones de A', got, '^42501');
  got := pg_temp.scalar_as('authenticated', wa, format($q$SELECT public.ui_split_group(%L)$q$, f->>'g_free'));
  PERFORM pg_temp.check_that('S3 camarero A deshace unión sin reservas vivas', got, '^true$');
  PERFORM pg_temp.check_that('S3b desactivada; reserva cerrada conserva group_id',
    (SELECT g.is_active::text || '/' || (r.group_id = g.id)::text FROM table_groups g JOIN reservations r ON r.id = (f->>'res_done')::uuid
     WHERE g.id = (f->>'g_free')::uuid), '^false/true$');
  got := pg_temp.scalar_as('authenticated', wa, format($q$SELECT public.ui_split_group(%L)$q$, f->>'g_free'));
  PERFORM pg_temp.check_that('S4 repetir es idempotente', got, '^true$');
  -- Edición de reserva: tras moverla a otra mesa, la unión antigua queda libre.
  -- Con #46 la asignación solo cambia por la RPC de edición (guard_booking bloquea el UPDATE directo
  -- y valida el aforo: 6 personas no caben en A3 sola, así que la edición baja a 4).
  got := pg_temp.scalar_as('authenticated', wa, format($q$SELECT public.ui_update_reservation(%L, '{"group_id": null, "table_id": "%s", "party_size": 4}')->>'table_id'$q$,
    f->>'res_live', f->>'a3'));
  PERFORM pg_temp.check_that('S5a la reserva se mueve a otra mesa por ui_update_reservation', got, f->>'a3');
  got := pg_temp.scalar_as('authenticated', wa, format($q$SELECT public.ui_split_group(%L)$q$, f->>'g_live'));
  PERFORM pg_temp.check_that('S5 la unión antigua se deshace tras guardar la reserva', got, '^true$');
END $t$;

ROLLBACK;
