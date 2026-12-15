-- Run with psql -v ON_ERROR_STOP=1 against a migrated disposable local database.
BEGIN;
CREATE FUNCTION pg_temp.expect_rejection(target uuid, next_status text, desk uuid DEFAULT NULL)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  PERFORM public.ui_transition_reservation(target, next_status, desk);
  RAISE EXCEPTION 'Unexpected success';
EXCEPTION WHEN insufficient_privilege THEN
  IF SQLERRM <> 'reservation_transition_rejected' THEN RAISE; END IF;
END;
$$;

DO $$
DECLARE
  t uuid;
  u uuid;
  r uuid;
  m uuid;
  s uuid;
  payload jsonb;
  created jsonb;
  fixture record;
  target uuid;
  other_account uuid;
  disabled uuid := gen_random_uuid();
  outsider uuid := gen_random_uuid();
BEGIN
  CREATE TEMP TABLE qa_ids (tenant uuid, account uuid, room uuid, desk uuid, shift uuid);
  FOR i IN 1..2 LOOP
    t := gen_random_uuid();
    u := gen_random_uuid();
    r := gen_random_uuid();
    m := gen_random_uuid();
    s := gen_random_uuid();
    INSERT INTO auth.users(id) VALUES (u);
    INSERT INTO tenants(id, name, slug) VALUES (t, 'Fixture', t::text);
    INSERT INTO user_profiles(id, tenant_id, full_name, role) VALUES (u, t, 'QA', CASE WHEN i = 1 THEN 'waiter' ELSE 'manager' END);
    INSERT INTO rooms(id, tenant_id, name) VALUES (r, t, 'QA');
    INSERT INTO tables(id, room_id, label) VALUES (m, r, 'M1');
    INSERT INTO shifts(id, tenant_id, name, start_time, end_time) VALUES (s, t, 'Lunch', '12:00', '16:00');
    INSERT INTO qa_ids VALUES (t, u, r, m, s);
  END LOOP;

  INSERT INTO auth.users(id) VALUES (disabled), (outsider);
  INSERT INTO user_profiles(id, tenant_id, full_name, role, is_active)
    VALUES (disabled, t, 'Inactive', 'owner', false);
  IF has_function_privilege('anon', 'public.ui_transition_reservation(uuid,text,uuid)', 'EXECUTE')
    OR has_any_column_privilege('authenticated', 'public.reservations', 'UPDATE') THEN
    RAISE EXCEPTION 'Unexpected privileges';
  END IF;
  FOR fixture IN SELECT * FROM qa_ids LOOP
    SELECT account INTO other_account FROM qa_ids WHERE tenant <> fixture.tenant;
    PERFORM set_config('request.jwt.claim.sub', fixture.account::text, true);
    SET LOCAL ROLE authenticated;
    IF (SELECT count(*) FROM rooms) <> 1 OR NOT EXISTS (SELECT FROM rooms WHERE id = fixture.room)
      OR (SELECT count(*) FROM tables) <> 1 OR NOT EXISTS (SELECT FROM tables WHERE id = fixture.desk)
      OR (SELECT count(*) FROM shifts) <> 1 OR NOT EXISTS (SELECT FROM shifts WHERE id = fixture.shift)
      OR EXISTS (SELECT FROM reservations) THEN
      RAISE EXCEPTION 'Unexpected tenant visibility';
    END IF;
    payload := jsonb_build_object('guest_name', 'Synthetic', 'party_size', 2,
      'date', '2030-01-15', 'time', '13:00', 'room_id', fixture.room, 'table_id', fixture.desk);
    created := ui_create_reservation(payload);
    IF jsonb_typeof(created) IS DISTINCT FROM 'object' OR created->>'id' IS NULL
      OR created->>'tenant_id' IS DISTINCT FROM fixture.tenant::text THEN
      RAISE EXCEPTION 'Unexpected RPC contract';
    END IF;
    BEGIN
      PERFORM ui_create_reservation(payload);
      RAISE EXCEPTION 'Duplicate accepted';
    EXCEPTION WHEN raise_exception THEN
      IF SQLERRM <> 'table_conflict' THEN RAISE; END IF;
    END;
    IF (SELECT count(*) FROM reservations) <> 1 THEN RAISE EXCEPTION 'Unexpected reservation count'; END IF;
    target := (created->>'id')::uuid;
    PERFORM pg_temp.expect_rejection(target, 'completed');
    PERFORM pg_temp.expect_rejection(target, 'seated', gen_random_uuid());
    PERFORM pg_temp.expect_rejection(gen_random_uuid(), 'cancelled');
    PERFORM set_config('request.jwt.claim.sub', other_account::text, true);
    PERFORM pg_temp.expect_rejection(target, 'seated');
    PERFORM pg_temp.expect_rejection(target, 'cancelled');
    PERFORM set_config('request.jwt.claim.sub', outsider::text, true);
    PERFORM pg_temp.expect_rejection(target, 'cancelled');
    PERFORM set_config('request.jwt.claim.sub', disabled::text, true);
    PERFORM pg_temp.expect_rejection(target, 'seated');
    PERFORM pg_temp.expect_rejection(target, 'cancelled');
    BEGIN
      PERFORM ui_create_reservation(payload);
      RAISE EXCEPTION 'Inactive staff created a reservation';
    EXCEPTION WHEN raise_exception THEN
      IF SQLERRM <> 'not_authorized' THEN RAISE; END IF;
    END;

    PERFORM set_config('request.jwt.claim.sub', fixture.account::text, true);
    IF ui_transition_reservation(target, 'cancelled') IS DISTINCT FROM target
      THEN RAISE EXCEPTION 'Cancellation not confirmed'; END IF;
    PERFORM pg_temp.expect_rejection(target, 'cancelled');
    PERFORM pg_temp.expect_rejection(target, 'seated');
    created := ui_create_reservation(payload || '{"status":"pending"}'::jsonb);
    target := (created->>'id')::uuid;
    PERFORM ui_transition_reservation(target, 'confirmed');
    IF ui_transition_reservation(target, 'seated', fixture.desk) IS DISTINCT FROM target
      THEN RAISE EXCEPTION 'Seating not confirmed'; END IF;
    PERFORM pg_temp.expect_rejection(target, 'cancelled');
    PERFORM ui_transition_reservation(target, 'completed');
    IF (SELECT count(*) FROM reservations WHERE status = 'completed') <> 1
      OR (SELECT count(*) FROM reservations WHERE status = 'cancelled') <> 1 THEN
      RAISE EXCEPTION 'Wrong persisted states';
    END IF;
    RESET ROLE;
  END LOOP;
END $$;
ROLLBACK;
