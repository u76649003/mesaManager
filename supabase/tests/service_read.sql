-- Run with psql -v ON_ERROR_STOP=1 against a migrated disposable local database.
BEGIN;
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
    INSERT INTO user_profiles(id, tenant_id, full_name, role) VALUES (u, t, 'QA', 'owner');
    INSERT INTO rooms(id, tenant_id, name) VALUES (r, t, 'QA');
    INSERT INTO tables(id, room_id, label) VALUES (m, r, 'M1');
    INSERT INTO shifts(id, tenant_id, name, start_time, end_time) VALUES (s, t, 'Lunch', '12:00', '16:00');
    INSERT INTO qa_ids VALUES (t, u, r, m, s);
  END LOOP;

  FOR fixture IN SELECT * FROM qa_ids LOOP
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
    RESET ROLE;
  END LOOP;
END $$;
ROLLBACK;
