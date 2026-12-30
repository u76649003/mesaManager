-- §9.4 · Escrituras de ajustes, personal, plano e importador por RPC (20261230030000) y
-- retirada de las escrituras directas de authenticated (20261230040000, puerta).
-- Ejecutar con: psql -X -v ON_ERROR_STOP=1 -f supabase/tests/settings_write_rpcs.sql
-- contra una base local desechable con todas las migraciones del repo. También pasa sobre la
-- base que emula el remoto (grants clásicos) tras la ventana con la puerta aplicada.
-- Modo informe (lista los FAIL sin abortar): -v report=on.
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
  'ta','tb','owner_a','manager_a','waiter_a','owner_b','room_a','room_b','room_hist','type_a','a1','h1',
  'shift_a','waiter_row_a','waiter_row_b','res_hist']) k;

DO $fx$
DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
BEGIN
  INSERT INTO auth.users(id) SELECT (f->>k)::uuid FROM unnest(ARRAY['owner_a','manager_a','waiter_a','owner_b']) k;
  INSERT INTO tenants(id, name, slug) VALUES
    ((f->>'ta')::uuid, 'Ficticio A', 'sw-ficticio-a-' || left(f->>'ta', 8)),
    ((f->>'tb')::uuid, 'Ficticio B', 'sw-ficticio-b-' || left(f->>'tb', 8));
  INSERT INTO user_profiles(id, tenant_id, role, full_name, is_active) VALUES
    ((f->>'owner_a')::uuid, (f->>'ta')::uuid, 'owner', 'Owner A', true),
    ((f->>'manager_a')::uuid, (f->>'ta')::uuid, 'manager', 'Manager A', true),
    ((f->>'waiter_a')::uuid, (f->>'ta')::uuid, 'waiter', 'Camarero A', true),
    ((f->>'owner_b')::uuid, (f->>'tb')::uuid, 'owner', 'Owner B', true);
  INSERT INTO rooms(id, tenant_id, name) VALUES
    ((f->>'room_a')::uuid, (f->>'ta')::uuid, 'Sala A'), ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B'),
    ((f->>'room_hist')::uuid, (f->>'ta')::uuid, 'Sala con historia');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES ((f->>'type_a')::uuid, (f->>'ta')::uuid, 'T4', 'square', 4);
  INSERT INTO tables(id, room_id, label, table_type_id) VALUES
    ((f->>'a1')::uuid, (f->>'room_a')::uuid, 'A1', (f->>'type_a')::uuid),
    ((f->>'h1')::uuid, (f->>'room_hist')::uuid, 'H1', (f->>'type_a')::uuid);
  INSERT INTO shifts(id, tenant_id, name, start_time, end_time) VALUES ((f->>'shift_a')::uuid, (f->>'ta')::uuid, 'Comidas', '13:00', '16:00');
  INSERT INTO waiters(id, tenant_id, name) VALUES
    ((f->>'waiter_row_a')::uuid, (f->>'ta')::uuid, 'Ana'), ((f->>'waiter_row_b')::uuid, (f->>'tb')::uuid, 'Berta');
  INSERT INTO reservations(id, tenant_id, room_id, table_id, guest_name, party_size, date, time, status) VALUES
    ((f->>'res_hist')::uuid, (f->>'ta')::uuid, (f->>'room_hist')::uuid, (f->>'h1')::uuid, 'Cliente Cerrado', 2, current_date - 3, '20:30', 'completed');
END $fx$;

DO $t$
DECLARE
  f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
  oa uuid := (f->>'owner_a')::uuid; ma uuid := (f->>'manager_a')::uuid; wa uuid := (f->>'waiter_a')::uuid;
  ob uuid := (f->>'owner_b')::uuid;
  got text;
  fn text;
  room_new text; type_new text; shift_new text; waiter_new text;
BEGIN
  -- G · Privilegios de las RPC: authenticated sí, anon no.
  FOREACH fn IN ARRAY ARRAY['public.ui_save_room(uuid,jsonb)', 'public.ui_delete_room(uuid)',
    'public.ui_save_table_type(uuid,jsonb)', 'public.ui_save_shift(uuid,jsonb)', 'public.ui_delete_shift(uuid)',
    'public.ui_upsert_waiter(uuid,jsonb)', 'public.ui_delete_waiter(uuid)', 'public.ui_update_tenant_integrations(jsonb)'] LOOP
    PERFORM pg_temp.check_that('G1 ' || fn || ' ejecutable por authenticated y no por anon',
      has_function_privilege('authenticated', fn, 'EXECUTE')::text || '/' || has_function_privilege('anon', fn, 'EXECUTE')::text,
      '^true/false$');
  END LOOP;
  PERFORM pg_temp.check_that('G2 auxiliares de app_private no ejecutables por clientes',
    (has_function_privilege('authenticated', 'app_private.tenant_public_columns()', 'EXECUTE')
     OR has_function_privilege('authenticated', 'app_private.jsonb_only_keys(jsonb,text[])', 'EXECUTE'))::text, '^false$');

  -- N · El camarero no escribe con ninguna RPC (H6): 42501 en todas.
  FOREACH fn IN ARRAY ARRAY[
    $q$SELECT public.ui_save_room(NULL, '{"name":"x"}')::text$q$,
    format($q$SELECT public.ui_save_room(%L, '{"name":"x"}')::text$q$, f->>'room_a'),
    format($q$SELECT public.ui_delete_room(%L)::text$q$, f->>'room_a'),
    $q$SELECT public.ui_save_table_type(NULL, '{"name":"x","shape":"square","capacity":2}')::text$q$,
    format($q$SELECT public.ui_save_table_type(%L, '{"capacity":2}')::text$q$, f->>'type_a'),
    $q$SELECT public.ui_save_shift(NULL, '{"name":"x","start_time":"10:00","end_time":"11:00"}')::text$q$,
    format($q$SELECT public.ui_save_shift(%L, '{"name":"x"}')::text$q$, f->>'shift_a'),
    format($q$SELECT public.ui_delete_shift(%L)::text$q$, f->>'shift_a'),
    $q$SELECT public.ui_upsert_waiter(NULL, '{"name":"x"}')::text$q$,
    format($q$SELECT public.ui_upsert_waiter(%L, '{"is_active":false}')::text$q$, f->>'waiter_row_a'),
    format($q$SELECT public.ui_delete_waiter(%L)::text$q$, f->>'waiter_row_a'),
    $q$SELECT public.ui_update_tenant_integrations('{"assistant_name":"x"}')::text$q$] LOOP
    got := pg_temp.scalar_as('authenticated', wa, fn);
    PERFORM pg_temp.check_that('N1 camarero rechazado: ' || left(fn, 60), got, '^42501');
  END LOOP;
  PERFORM pg_temp.check_that('N1b nada cambió',
    (SELECT count(*)::text FROM waiters WHERE id = (f->>'waiter_row_a')::uuid AND is_active) || '/' ||
    (SELECT count(*)::text FROM shifts WHERE id = (f->>'shift_a')::uuid) || '/' ||
    (SELECT count(*)::text FROM rooms WHERE tenant_id = (f->>'ta')::uuid), '^1/1/2$');

  -- H · Secretos del restaurante (H2): nadie los lee con su sesión; ui_get_settings solo da booleanos.
  UPDATE tenants SET smtp_pass = 'secreto-smtp', stripe_secret_key = 'sk_secreta', gemini_api_key = 'gem-secreta',
                     google_access_token = 'tok-secreto', google_refresh_token = 'ref-secreto', smtp_host = 'smtp.example.test',
                     smtp_user = 'u', stripe_publishable_key = 'pk_publica'
  WHERE id = (f->>'ta')::uuid;
  FOREACH fn IN ARRAY ARRAY['smtp_pass', 'stripe_secret_key', 'gemini_api_key', 'google_access_token', 'google_refresh_token'] LOOP
    PERFORM pg_temp.check_that('H1 sin SELECT de ' || fn || ' para authenticated ni anon',
      (has_column_privilege('authenticated', 'public.tenants', fn, 'SELECT') OR has_column_privilege('anon', 'public.tenants', fn, 'SELECT'))::text, '^false$');
    got := pg_temp.scalar_as('authenticated', oa, format('SELECT %I::text FROM public.tenants LIMIT 1', fn));
    PERFORM pg_temp.check_that('H2 owner no lee ' || fn, got, '^42501');
    got := pg_temp.scalar_as('authenticated', wa, format('SELECT %I::text FROM public.tenants LIMIT 1', fn));
    PERFORM pg_temp.check_that('H3 camarero no lee ' || fn, got, '^42501');
  END LOOP;
  got := pg_temp.scalar_as('authenticated', wa, $q$SELECT count(*)::text FROM (SELECT * FROM public.tenants) s$q$);
  PERFORM pg_temp.check_that('H4 SELECT * sobre tenants rechazado', got, '^42501');
  got := pg_temp.scalar_as('authenticated', wa, $q$SELECT name || '/' || smtp_host || '/' || stripe_publishable_key FROM public.tenants$q$);
  PERFORM pg_temp.check_that('H5 camarero lee las columnas no secretas de su restaurante', got, '^Ficticio A/smtp.example.test/pk_publica$');
  got := pg_temp.scalar_as('authenticated', ob, format($q$SELECT count(*)::text FROM public.tenants WHERE id = %L$q$, f->>'ta'));
  PERFORM pg_temp.check_that('H6 owner B no ve el restaurante A', got, '^0$');
  FOREACH fn IN ARRAY ARRAY[oa::text, wa::text] LOOP
    got := pg_temp.scalar_as('authenticated', fn::uuid, $q$SELECT public.ui_get_settings()::text$q$);
    PERFORM pg_temp.check_that('H7 ui_get_settings: booleanos y ningún secreto en claro',
      CASE WHEN got ~ '(secreto|sk_secreta|gem-secreta|tok-secreto|ref-secreto)' THEN 'FUGA ' || got
           ELSE substring(got from '"smtp_configured": (true|false)') || '/' || substring(got from '"stripe_configured": (true|false)') || '/' ||
                substring(got from '"gemini_configured": (true|false)') END,
      '^true/true/true$');
  END LOOP;
  got := pg_temp.scalar_as('anon', NULL, $q$SELECT public.ui_save_room(NULL, '{"name":"x"}')::text$q$);
  PERFORM pg_temp.check_that('G3 anon no puede llamar', got, '^42501');

  -- D · Escritura directa de authenticated cerrada (base limpia o remoto tras la puerta).
  got := pg_temp.attempt('authenticated', oa, format($q$INSERT INTO public.rooms(tenant_id, name) VALUES (%L, 'directa')$q$, f->>'ta'));
  PERFORM pg_temp.check_that('D1 INSERT directo en rooms', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format($q$UPDATE public.tenants SET smtp_pass = 'x' WHERE id = %L$q$, f->>'ta'));
  PERFORM pg_temp.check_that('D2 UPDATE directo en tenants', got, '^42501');
  got := pg_temp.attempt('authenticated', wa, format($q$INSERT INTO public.waiters(tenant_id, name) VALUES (%L, 'directo')$q$, f->>'ta'));
  PERFORM pg_temp.check_that('D3 INSERT directo en waiters', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format($q$DELETE FROM public.shifts WHERE id = %L$q$, f->>'shift_a'));
  PERFORM pg_temp.check_that('D4 DELETE directo en shifts', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format($q$INSERT INTO public.tables(room_id, label) VALUES (%L, 'X')$q$, f->>'room_a'));
  PERFORM pg_temp.check_that('D5 INSERT directo en tables', got, '^42501');
  got := pg_temp.attempt('authenticated', oa, format($q$UPDATE public.reservations SET guest_name = 'x' WHERE id = %L$q$, f->>'res_hist'));
  PERFORM pg_temp.check_that('D6 UPDATE directo en reservations', got, '^42501');
  PERFORM pg_temp.check_that('D7 authenticated: solo las escrituras de #35 en public',
    (SELECT coalesce(string_agg(c.relname || ':' || p, ',' ORDER BY c.relname, p), '')
      FROM pg_class c, unnest(ARRAY['INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) p
      WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r','p') AND has_table_privilege('authenticated', c.oid, p)),
    '^table_group_members:INSERT,table_groups:DELETE,table_groups:INSERT$');

  -- R · Salas.
  room_new := pg_temp.scalar_as('authenticated', oa,
    $q$SELECT public.ui_save_room(NULL, '{"name":" Terraza ","canvas_width":1200,"canvas_height":800,"background_image_url":"https://x/plano.png","is_active":true}')::text$q$);
  PERFORM pg_temp.check_that('R1 owner A crea sala', room_new, '^[0-9a-f-]{36}$');
  PERFORM pg_temp.check_that('R1b sala en A con nombre limpio, imagen y orden',
    (SELECT tenant_id::text || '/' || name || '/' || background_image_url || '/' || (sort_order > 0)::text FROM rooms WHERE id = room_new::uuid),
    '^' || (f->>'ta') || '/Terraza/https://x/plano.png/true$');
  got := pg_temp.scalar_as('authenticated', ma, format($q$SELECT public.ui_save_room(%L, '{"description":"exterior"}')::text$q$, room_new));
  PERFORM pg_temp.check_that('R2 manager A edita parcialmente', got, room_new);
  PERFORM pg_temp.check_that('R2b el resto se conserva',
    (SELECT name || '/' || description || '/' || canvas_width FROM rooms WHERE id = room_new::uuid), '^Terraza/exterior/1200$');
  got := pg_temp.scalar_as('authenticated', wa, $q$SELECT public.ui_save_room(NULL, '{"name":"No"}')::text$q$);
  PERFORM pg_temp.check_that('R3 camarero no crea salas', got, '^42501');
  got := pg_temp.scalar_as('authenticated', ob, format($q$SELECT public.ui_save_room(%L, '{"name":"Robada"}')::text$q$, room_new));
  PERFORM pg_temp.check_that('R4 owner B no edita la sala de A', got, '^42501');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_save_room(%L, '{"tenant_id":"%s"}')::text$q$, room_new, f->>'tb'));
  PERFORM pg_temp.check_that('R5 clave fuera de la lista (tenant_id)', got, '^22023');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_save_room(%L, '{"canvas_width":"mucho"}')::text$q$, room_new));
  PERFORM pg_temp.check_that('R6 valor inválido', got, '^22023');
  got := pg_temp.scalar_as('authenticated', ob, format($q$SELECT public.ui_delete_room(%L)::text$q$, room_new));
  PERFORM pg_temp.check_that('R7 owner B no borra la sala de A', got, '^42501');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_room(%L)::text$q$, f->>'room_hist'));
  PERFORM pg_temp.check_that('R8 sala con reservas (aunque cerradas): 409', got, '^PT409 room_in_use');
  PERFORM pg_temp.check_that('R8b la sala, su mesa y la reserva siguen',
    (SELECT count(*)::text FROM rooms WHERE id = (f->>'room_hist')::uuid) || '/' ||
    (SELECT count(*)::text FROM tables WHERE id = (f->>'h1')::uuid) || '/' ||
    (SELECT coalesce(room_id::text, 'null') FROM reservations WHERE id = (f->>'res_hist')::uuid), '^1/1/' || (f->>'room_hist'));
  got := pg_temp.scalar_as('authenticated', wa, format($q$SELECT public.ui_delete_room(%L)::text$q$, room_new));
  PERFORM pg_temp.check_that('R9 camarero no borra salas', got, '^42501');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_room(%L)::text$q$, room_new));
  PERFORM pg_temp.check_that('R10 owner A borra su sala vacía', got, room_new);

  -- T · Tipos de mesa y mesas (importador y plano).
  type_new := pg_temp.scalar_as('authenticated', oa,
    $q$SELECT public.ui_save_table_type(NULL, '{"name":"Redonda 6","shape":"circle","capacity":6,"width":100,"height":100,"color":"#8b5cf6"}')::text$q$);
  PERFORM pg_temp.check_that('T1 owner A crea tipo', type_new, '^[0-9a-f-]{36}$');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_save_table_type(%L, '{"capacity":8}')::text$q$, type_new));
  PERFORM pg_temp.check_that('T2 edición parcial', got, type_new);
  PERFORM pg_temp.check_that('T2b capacidad cambiada, forma intacta',
    (SELECT shape || '/' || capacity FROM table_types WHERE id = type_new::uuid), '^circle/8$');
  got := pg_temp.scalar_as('authenticated', oa, $q$SELECT public.ui_save_table_type(NULL, '{"name":"Mala","shape":"triangle","capacity":2}')::text$q$);
  PERFORM pg_temp.check_that('T3 forma inválida', got, '^22023');
  got := pg_temp.scalar_as('authenticated', ob, format($q$SELECT public.ui_save_table_type(%L, '{"capacity":2}')::text$q$, type_new));
  PERFORM pg_temp.check_that('T4 owner B no edita el tipo de A', got, '^42501');
  got := pg_temp.scalar_as('authenticated', oa, format(
    $q$SELECT public.ui_upsert_table(NULL, jsonb_build_object('room_id', %L, 'table_type_id', %L, 'label', 'I1', 'position_x', 300, 'position_y', 200, 'rotation', 90))::text$q$,
    f->>'room_a', type_new));
  PERFORM pg_temp.check_that('T5 importador: mesa nueva por ui_upsert_table', got, '^[0-9a-f-]{36}$');

  -- S · Turnos.
  shift_new := pg_temp.scalar_as('authenticated', oa,
    $q$SELECT public.ui_save_shift(NULL, '{"name":"Cenas","start_time":"20:00","end_time":"23:30","days_of_week":[5,6,7],"color":"#f59e0b"}')::text$q$);
  PERFORM pg_temp.check_that('S1 owner A crea turno', shift_new, '^[0-9a-f-]{36}$');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_save_shift(%L, '{"is_active":false}')::text$q$, shift_new));
  PERFORM pg_temp.check_that('S2 desactivar', got, shift_new);
  PERFORM pg_temp.check_that('S2b resto intacto',
    (SELECT name || '/' || start_time || '/' || array_to_string(days_of_week, ',') || '/' || is_active FROM shifts WHERE id = shift_new::uuid),
    '^Cenas/20:00:00/5,6,7/false$');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_save_shift(%L, '{"days_of_week":[0]}')::text$q$, shift_new));
  PERFORM pg_temp.check_that('S3 día inválido', got, '^22023');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_save_shift(%L, '{"start_time":"25:99"}')::text$q$, shift_new));
  PERFORM pg_temp.check_that('S3b hora inválida', got, '^22023');
  got := pg_temp.scalar_as('authenticated', wa, format($q$SELECT public.ui_delete_shift(%L)::text$q$, shift_new));
  PERFORM pg_temp.check_that('S4 camarero no borra turnos', got, '^42501');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_shift(%L)::text$q$, shift_new));
  PERFORM pg_temp.check_that('S5 owner A borra turno', got, shift_new);

  -- W · Personal: owner y manager (H6: el camarero solo lee; ver N1).
  waiter_new := pg_temp.scalar_as('authenticated', ma,
    $q$SELECT public.ui_upsert_waiter(NULL, '{"name":" Carla ","phone":"600000000","color":"#6366f1"}')::text$q$);
  PERFORM pg_temp.check_that('W1 manager A da de alta personal', waiter_new, '^[0-9a-f-]{36}$');
  PERFORM pg_temp.check_that('W1b en A y con nombre limpio',
    (SELECT tenant_id::text || '/' || name || '/' || is_active FROM waiters WHERE id = waiter_new::uuid), '^' || (f->>'ta') || '/Carla/true$');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_upsert_waiter(%L, '{"is_active":false}')::text$q$, waiter_new));
  PERFORM pg_temp.check_that('W2 baja lógica (Android) por owner', got, waiter_new);
  got := pg_temp.scalar_as('authenticated', wa, $q$SELECT count(*)::text FROM public.waiters$q$);
  PERFORM pg_temp.check_that('W2b el camarero sigue leyendo el personal', got, '^[1-9]');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_upsert_waiter(%L, '{"name":"Robo"}')::text$q$, f->>'waiter_row_b'));
  PERFORM pg_temp.check_that('W3 owner A no edita personal de B', got, '^42501');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_waiter(%L)::text$q$, f->>'waiter_row_b'));
  PERFORM pg_temp.check_that('W4 owner A no borra personal de B', got, '^42501');
  UPDATE waiters SET is_active = false WHERE id = (f->>'waiter_row_b')::uuid;
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_waiter(%L)::text$q$, f->>'waiter_row_b'));
  PERFORM pg_temp.check_that('W4b owner A no borra personal INACTIVO de B', got, '^42501');
  PERFORM pg_temp.check_that('W4c el de B sigue existiendo',
    (SELECT count(*)::text FROM waiters WHERE id = (f->>'waiter_row_b')::uuid), '^1$');
  UPDATE waiters SET is_active = true WHERE id = (f->>'waiter_row_b')::uuid;
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_waiter(%L)::text$q$, f->>'waiter_row_a'));
  PERFORM pg_temp.check_that('W4d owner A no borra personal ACTIVO de A (409)', got, '^PT409.*waiter_active');
  got := pg_temp.scalar_as('authenticated', ma, format($q$SELECT public.ui_delete_waiter(%L)::text$q$, f->>'waiter_row_a'));
  PERFORM pg_temp.check_that('W4e manager A tampoco', got, '^PT409.*waiter_active');
  PERFORM pg_temp.check_that('W4f el activo sigue existiendo y activo',
    (SELECT count(*)::text FROM waiters WHERE id = (f->>'waiter_row_a')::uuid AND is_active), '^1$');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_upsert_waiter(%L, '{"assigned_tables":"A1"}')::text$q$, waiter_new));
  PERFORM pg_temp.check_that('W5 clave fuera de la lista', got, '^22023');
  got := pg_temp.scalar_as('authenticated', oa, format($q$SELECT public.ui_delete_waiter(%L)::text$q$, waiter_new));
  PERFORM pg_temp.check_that('W6 owner A borra personal INACTIVO de A', got, waiter_new);
  PERFORM pg_temp.check_that('W6b ya no existe', (SELECT count(*)::text FROM waiters WHERE id = waiter_new::uuid), '^0$');

  -- I · Ajustes generales e integraciones.
  got := pg_temp.scalar_as('authenticated', oa,
    $q$SELECT public.ui_update_tenant_integrations('{"grace_period_minutes":15,"smtp_host":"smtp.example.test","smtp_port":587,"smtp_user":"u","smtp_pass":"secreto-ficticio","stripe_secret_key":"sk_ficticia","assistant_name":"Lola","assistant_enabled":true,"bizum_phone":"600111222"}')::text$q$);
  PERFORM pg_temp.check_that('I1 owner A guarda ajustes; devuelve el id, no secretos', got, '^' || (f->>'ta') || '$');
  PERFORM pg_temp.check_that('I1b valores guardados',
    (SELECT grace_period_minutes || '/' || smtp_pass || '/' || stripe_secret_key || '/' || assistant_name FROM tenants WHERE id = (f->>'ta')::uuid),
    '^15/secreto-ficticio/sk_ficticia/Lola$');
  got := pg_temp.scalar_as('authenticated', ma, $q$SELECT public.ui_update_tenant_integrations('{"smtp_pass":null,"bizum_phone":""}')::text$q$);
  PERFORM pg_temp.check_that('I2 manager borra valores (null y vacío)', got, '^' || (f->>'ta') || '$');
  PERFORM pg_temp.check_that('I2b borrados; el resto intacto',
    (SELECT coalesce(smtp_pass, 'null') || '/' || coalesce(bizum_phone, 'null') || '/' || smtp_host FROM tenants WHERE id = (f->>'ta')::uuid),
    '^null/null/smtp.example.test$');
  got := pg_temp.scalar_as('authenticated', wa, $q$SELECT public.ui_update_tenant_integrations('{"assistant_name":"Pepe"}')::text$q$);
  PERFORM pg_temp.check_that('I3 camarero no cambia ajustes', got, '^42501');
  got := pg_temp.scalar_as('authenticated', oa, $q$SELECT public.ui_update_tenant_integrations('{"subscription_plan":"pro"}')::text$q$);
  PERFORM pg_temp.check_that('I4 columna fuera de la lista cerrada', got, '^22023');
  got := pg_temp.scalar_as('authenticated', oa, $q$SELECT public.ui_update_tenant_integrations('{"google_access_token":"robado"}')::text$q$);
  PERFORM pg_temp.check_that('I5 tokens de Google: el cliente no puede escribirlos', got, '^22023');
  UPDATE tenants SET google_access_token = 'tok', google_email = 'g@example.test' WHERE id = (f->>'ta')::uuid;
  got := pg_temp.scalar_as('authenticated', oa,
    $q$SELECT public.ui_update_tenant_integrations('{"google_access_token":null,"google_refresh_token":null,"google_token_expiry":null,"google_email":null,"smtp_host":null}')::text$q$);
  PERFORM pg_temp.check_that('I6 desconectar Google', got, '^' || (f->>'ta') || '$');
  PERFORM pg_temp.check_that('I6b tokens borrados',
    (SELECT coalesce(google_access_token, 'null') || '/' || coalesce(google_email, 'null') FROM tenants WHERE id = (f->>'ta')::uuid), '^null/null$');
  got := pg_temp.scalar_as('authenticated', oa, $q$SELECT public.ui_update_tenant_integrations('{"grace_period_minutes":999}')::text$q$);
  PERFORM pg_temp.check_that('I7 periodo de gracia fuera de rango', got, '^22023');
  got := pg_temp.scalar_as('authenticated', oa, $q$SELECT public.ui_update_tenant_integrations('{}')::text$q$);
  PERFORM pg_temp.check_that('I8 sin campos', got, '^22023');
  PERFORM pg_temp.check_that('I9 B intacto',
    (SELECT coalesce(smtp_host, 'null') || '/' || coalesce(assistant_name, 'null') FROM tenants WHERE id = (f->>'tb')::uuid), '^null/null$');
END $t$;

ROLLBACK;
