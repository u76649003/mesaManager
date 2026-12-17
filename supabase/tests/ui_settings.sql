-- Run with psql -v ON_ERROR_STOP=1 against a migrated disposable local database.
-- Covers the AND-006 settings RPCs: privileges, roles, tenant isolation, validation
-- and that secrets are never returned. Everything is rolled back.
BEGIN;
CREATE FUNCTION pg_temp.expect_error(stmt text, code text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  EXECUTE stmt;
  RAISE EXCEPTION 'Unexpected success: %', stmt;
EXCEPTION WHEN OTHERS THEN
  IF SQLSTATE <> code THEN RAISE; END IF;
END;
$$;
GRANT EXECUTE ON FUNCTION pg_temp.expect_error(text, text) TO authenticated;

CREATE FUNCTION pg_temp.act_as(account uuid) RETURNS void LANGUAGE sql AS $$
  SELECT set_config('request.jwt.claim.sub', account::text, true)
$$;

DO $$
DECLARE
  t1 uuid := gen_random_uuid(); t2 uuid := gen_random_uuid();
  owner1 uuid := gen_random_uuid(); waiter1 uuid := gen_random_uuid();
  owner2 uuid := gen_random_uuid(); outsider uuid := gen_random_uuid();
  room2 uuid := gen_random_uuid(); shift2 uuid := gen_random_uuid(); type2 uuid := gen_random_uuid();
  got jsonb;
  saved uuid;
  fn text;
BEGIN
  FOREACH fn IN ARRAY ARRAY[
    'public.ui_get_settings()',
    'public.ui_update_tenant_settings(int,text,text,text)',
    'public.ui_upsert_shift(uuid,text,time,time,int[],boolean)',
    'public.ui_upsert_room(uuid,text,text,int,int,text)',
    'public.ui_upsert_table_type(uuid,text,text,int,int,int,text)',
    'public.ui_delete_table_type(uuid)'] LOOP
    IF has_function_privilege('anon', fn, 'EXECUTE')
       OR NOT has_function_privilege('authenticated', fn, 'EXECUTE') THEN
      RAISE EXCEPTION 'Unexpected privileges on %', fn;
    END IF;
  END LOOP;
  IF has_function_privilege('authenticated', 'public.ui_settings_editor_tenant()', 'EXECUTE') THEN
    RAISE EXCEPTION 'helper must not be callable';
  END IF;

  INSERT INTO auth.users(id) VALUES (owner1), (waiter1), (owner2), (outsider);
  INSERT INTO tenants(id, name, slug, smtp_host, smtp_user, smtp_pass, stripe_secret_key, gemini_api_key)
    VALUES (t1, 'Uno', t1::text, 'smtp.gmail.com', 'a@b.es', 'top-secret-pass', 'sk_live_secret', 'AIza-secret'),
           (t2, 'Dos', t2::text, NULL, NULL, NULL, NULL, NULL);
  INSERT INTO user_profiles(id, tenant_id, full_name, role) VALUES
    (owner1, t1, 'Owner', 'owner'), (waiter1, t1, 'Waiter', 'waiter'), (owner2, t2, 'Owner2', 'manager');
  INSERT INTO rooms(id, tenant_id, name) VALUES (room2, t2, 'Sala ajena');
  INSERT INTO shifts(id, tenant_id, name, start_time, end_time) VALUES (shift2, t2, 'Ajeno', '13:00', '16:00');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES (type2, t2, 'Ajena', 'square', 4);

  -- Reads: any active staff, secrets reported as booleans only.
  PERFORM pg_temp.act_as(waiter1);
  SET LOCAL ROLE authenticated;
  got := public.ui_get_settings();
  RESET ROLE;
  IF got->>'role' <> 'waiter' OR (got->>'can_edit')::boolean OR got->>'tenant_name' <> 'Uno'
     OR NOT (got->>'smtp_configured')::boolean OR (got->>'stripe_configured')::boolean
     OR NOT (got->>'gemini_configured')::boolean THEN
    RAISE EXCEPTION 'Unexpected settings %', got;
  END IF;
  IF got::text LIKE '%secret%' OR got::text LIKE '%top-secret%' OR got ? 'smtp_pass' THEN
    RAISE EXCEPTION 'Secrets leaked: %', got;
  END IF;

  -- Waiters and users without profile cannot write or read.
  SET LOCAL ROLE authenticated;
  PERFORM pg_temp.expect_error('SELECT public.ui_update_tenant_settings(5, ''X'', '''', '''')', '42501');
  PERFORM pg_temp.expect_error('SELECT public.ui_upsert_shift(NULL, ''T'', ''13:00'', ''16:00'', ''{1}'', true)', '42501');
  PERFORM pg_temp.expect_error('SELECT public.ui_upsert_room(NULL, ''S'', '''', 1000, 800, ''#000000'')', '42501');
  RESET ROLE;
  PERFORM pg_temp.act_as(outsider);
  SET LOCAL ROLE authenticated;
  PERFORM pg_temp.expect_error('SELECT public.ui_get_settings()', '42501');
  RESET ROLE;

  -- Owner writes its own tenant.
  PERFORM pg_temp.act_as(owner1);
  SET LOCAL ROLE authenticated;
  PERFORM public.ui_update_tenant_settings(15, ' Mara ', '600000000', 'Casa');
  PERFORM pg_temp.expect_error('SELECT public.ui_update_tenant_settings(-1, ''Mara'', '''', '''')', '22023');
  PERFORM pg_temp.expect_error('SELECT public.ui_update_tenant_settings(NULL, NULL, NULL, NULL)', '22023');
  -- QA C7: each section writes only its own fields (NULL keeps the stored value).
  PERFORM public.ui_update_tenant_settings(p_bizum_phone => '699888777', p_bizum_name => 'Casa');
  PERFORM public.ui_update_tenant_settings(p_grace_period_minutes => 15);
  PERFORM public.ui_update_tenant_settings(p_assistant_name => ' Mara ');
  PERFORM pg_temp.expect_error('SELECT public.ui_upsert_shift(NULL, ''T'', ''13:00'', ''16:00'', ''{8}'', true)', '22023');
  PERFORM pg_temp.expect_error('SELECT public.ui_upsert_shift(NULL, ''T'', ''13:00'', ''16:00'', ''{}'', true)', '22023');
  PERFORM pg_temp.expect_error('SELECT public.ui_upsert_room(NULL, ''S'', '''', NULL, 800, ''#000000'')', '22023');
  PERFORM pg_temp.expect_error('SELECT public.ui_upsert_table_type(NULL, ''M'', ''hexagon'', 4, 80, 80, ''#000000'')', '22023');
  PERFORM pg_temp.expect_error('SELECT public.ui_upsert_table_type(NULL, ''M'', ''square'', 4, 80, 80, ''red'')', '22023');
  saved := public.ui_upsert_shift(NULL, 'Comidas', '13:00', '16:30', '{1,2,3}', true);
  PERFORM public.ui_upsert_shift(saved, 'Comidas', '13:30', '16:30', '{1,2,3}', false);
  saved := public.ui_upsert_room(NULL, 'Terraza', 'Fuera', 1000, 800, '#0f172a');
  PERFORM public.ui_upsert_room(saved, 'Terraza 2', '', 1200, 800, '#0f172a');
  saved := public.ui_upsert_table_type(NULL, 'Redonda 6', 'circle', 6, 90, 90, '#3b82f6');
  PERFORM public.ui_delete_table_type(saved);
  -- Other tenant rows are invisible to writes.
  EXECUTE format('SELECT pg_temp.expect_error(%L, %L)',
    format('SELECT public.ui_upsert_shift(%L, ''X'', ''13:00'', ''16:00'', ''{1}'', true)', shift2), '42501');
  EXECUTE format('SELECT pg_temp.expect_error(%L, %L)',
    format('SELECT public.ui_upsert_room(%L, ''X'', '''', 1000, 800, ''#000000'')', room2), '42501');
  EXECUTE format('SELECT pg_temp.expect_error(%L, %L)',
    format('SELECT public.ui_delete_table_type(%L)', type2), '42501');
  got := public.ui_get_settings();
  RESET ROLE;

  IF (got->>'grace_period_minutes')::int <> 15 OR got->>'assistant_name' <> 'Mara'
     OR got->>'bizum_phone' <> '699888777' OR got->>'bizum_name' <> 'Casa' OR NOT (got->>'can_edit')::boolean THEN
    RAISE EXCEPTION 'Tenant update not applied: %', got;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM shifts WHERE tenant_id = t1 AND name = 'Comidas' AND start_time = '13:30' AND NOT is_active)
     OR NOT EXISTS (SELECT 1 FROM rooms WHERE tenant_id = t1 AND name = 'Terraza 2' AND description IS NULL AND canvas_width = 1200)
     OR EXISTS (SELECT 1 FROM table_types WHERE tenant_id = t1)
     OR NOT EXISTS (SELECT 1 FROM shifts WHERE id = shift2 AND name = 'Ajeno')
     OR NOT EXISTS (SELECT 1 FROM rooms WHERE id = room2 AND name = 'Sala ajena')
     OR NOT EXISTS (SELECT 1 FROM table_types WHERE id = type2)
     OR (SELECT smtp_pass FROM tenants WHERE id = t1) <> 'top-secret-pass' THEN
    RAISE EXCEPTION 'Unexpected rows after writes';
  END IF;
END;
$$;
ROLLBACK;
