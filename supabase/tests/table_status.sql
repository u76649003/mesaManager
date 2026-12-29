-- Run with psql -v ON_ERROR_STOP=1 against a migrated disposable local database.
-- Covers ui_set_table_status: privileges, roles, tenant isolation, transitions
-- and the seated-reservation guard. Everything is rolled back.
BEGIN;
CREATE FUNCTION pg_temp.expect_table_rejection(desk uuid, next_status text,
  reason text DEFAULT 'table_transition_rejected')
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  PERFORM public.ui_set_table_status(desk, next_status);
  RAISE EXCEPTION 'Unexpected success for % -> %', desk, next_status;
EXCEPTION WHEN insufficient_privilege THEN
  IF SQLERRM <> reason THEN RAISE; END IF;
END;
$$;

CREATE FUNCTION pg_temp.desk_state(desk uuid) RETURNS text LANGUAGE sql AS $$
  SELECT status || ':' || (occupied_since IS NOT NULL) || ':' || (current_reservation_id IS NOT NULL)
  FROM public.tables WHERE id = desk
$$;

DO $$
DECLARE
  t uuid; u uuid; r uuid; m uuid;
  fixture record;
  other_desk uuid;
  booking uuid;
  unknown_role uuid := gen_random_uuid();
  disabled uuid := gen_random_uuid();
  outsider uuid := gen_random_uuid();
  status_before text;
  roles text[] := ARRAY['waiter', 'manager', 'owner'];
BEGIN
  IF has_function_privilege('anon', 'public.ui_set_table_status(uuid,text)', 'EXECUTE')
    OR NOT has_function_privilege('authenticated', 'public.ui_set_table_status(uuid,text)', 'EXECUTE')
    OR has_any_column_privilege('authenticated', 'public.tables', 'UPDATE')
    OR has_any_column_privilege('anon', 'public.tables', 'UPDATE') THEN
    RAISE EXCEPTION 'Unexpected privileges';
  END IF;

  CREATE TEMP TABLE qa_ids (tenant uuid, account uuid, room uuid, desk uuid);
  FOR i IN 1..3 LOOP
    t := gen_random_uuid(); u := gen_random_uuid(); r := gen_random_uuid(); m := gen_random_uuid();
    INSERT INTO auth.users(id) VALUES (u);
    INSERT INTO tenants(id, name, slug) VALUES (t, 'Fixture', t::text);
    INSERT INTO user_profiles(id, tenant_id, full_name, role) VALUES (u, t, 'QA', roles[i]);
    INSERT INTO rooms(id, tenant_id, name) VALUES (r, t, 'QA');
    INSERT INTO table_types(id,tenant_id,name,shape,capacity) VALUES (m,t,'Fixture','square',4);
    INSERT INTO tables(id, room_id, label, table_type_id) VALUES (m, r, 'M1', m);
    INSERT INTO qa_ids VALUES (t, u, r, m);
  END LOOP;

  -- Disallowed callers in the first tenant: inactive owner, a role outside the
  -- staff list (constraint relaxed only inside this rolled-back transaction)
  -- and an authenticated user without profile.
  SELECT * INTO fixture FROM qa_ids LIMIT 1;
  ALTER TABLE user_profiles DROP CONSTRAINT user_profiles_role_check;
  INSERT INTO auth.users(id) VALUES (disabled), (unknown_role), (outsider);
  INSERT INTO user_profiles(id, tenant_id, full_name, role, is_active)
    VALUES (disabled, fixture.tenant, 'Inactive', 'owner', false),
           (unknown_role, fixture.tenant, 'Kitchen', 'kitchen', true);

  FOR fixture IN SELECT * FROM qa_ids LOOP
    SELECT desk INTO other_desk FROM qa_ids WHERE tenant <> fixture.tenant LIMIT 1;

    -- Rejected callers leave the table untouched.
    FOREACH u IN ARRAY ARRAY[disabled, unknown_role, outsider] LOOP
      PERFORM set_config('request.jwt.claim.sub', u::text, true);
      SET LOCAL ROLE authenticated;
      PERFORM pg_temp.expect_table_rejection(fixture.desk, 'occupied');
      RESET ROLE;
    END LOOP;
    -- anon cannot call it at all.
    SET LOCAL ROLE anon;
    BEGIN
      PERFORM public.ui_set_table_status(fixture.desk, 'occupied');
      RAISE EXCEPTION 'anon executed the RPC';
    EXCEPTION WHEN insufficient_privilege THEN
      IF SQLERRM NOT LIKE 'permission denied for function%' THEN RAISE; END IF;
    END;
    RESET ROLE;
    IF pg_temp.desk_state(fixture.desk) <> 'available:false:false' THEN
      RAISE EXCEPTION 'Rejected caller changed the table';
    END IF;

    PERFORM set_config('request.jwt.claim.sub', fixture.account::text, true);
    SET LOCAL ROLE authenticated;
    -- Direct UPDATE stays forbidden.
    BEGIN
      UPDATE tables SET status = 'available' WHERE id = fixture.desk;
      RAISE EXCEPTION 'Direct UPDATE allowed';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;
    -- Other tenant, unknown id, unknown status and invalid transitions.
    RESET ROLE;
    status_before := pg_temp.desk_state(other_desk);
    SET LOCAL ROLE authenticated;
    PERFORM pg_temp.expect_table_rejection(other_desk, 'occupied');
    PERFORM pg_temp.expect_table_rejection(gen_random_uuid(), 'occupied');
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'bogus');
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'available');
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'cleaning');
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'blocked');
    RESET ROLE;
    IF pg_temp.desk_state(other_desk) <> status_before THEN
      RAISE EXCEPTION 'Cross-tenant change';
    END IF;
    SET LOCAL ROLE authenticated;

    -- Walk-in cycle: Ocupar, Limpiar, Liberar, and Liberar straight from occupied.
    IF ui_set_table_status(fixture.desk, 'occupied') IS DISTINCT FROM fixture.desk
      OR pg_temp.desk_state(fixture.desk) <> 'occupied:true:false' THEN
      RAISE EXCEPTION 'Ocupar not applied';
    END IF;
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'occupied');
    PERFORM ui_set_table_status(fixture.desk, 'cleaning');
    IF pg_temp.desk_state(fixture.desk) <> 'cleaning:false:false' THEN
      RAISE EXCEPTION 'Limpiar not applied';
    END IF;
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'occupied');
    PERFORM ui_set_table_status(fixture.desk, 'available');
    IF pg_temp.desk_state(fixture.desk) <> 'available:false:false' THEN
      RAISE EXCEPTION 'Liberar from cleaning not applied';
    END IF;
    PERFORM ui_set_table_status(fixture.desk, 'occupied');
    PERFORM ui_set_table_status(fixture.desk, 'available');
    IF pg_temp.desk_state(fixture.desk) <> 'available:false:false' THEN
      RAISE EXCEPTION 'Liberar from occupied not applied';
    END IF;

    -- A table seated through a reservation cannot be released manually.
    booking := (ui_create_reservation(jsonb_build_object('guest_name', 'Synthetic',
      'party_size', 2, 'date', '2030-01-15', 'time', '13:00',
      'room_id', fixture.room, 'table_id', fixture.desk))->>'id')::uuid;
    PERFORM ui_transition_reservation(booking, 'seated', fixture.desk);
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'available', 'table_has_seated_reservation');
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'cleaning', 'table_has_seated_reservation');
    IF pg_temp.desk_state(fixture.desk) <> 'occupied:true:true' THEN
      RAISE EXCEPTION 'Seated table released';
    END IF;
    -- Completing the reservation is the release path; then Liberar works.
    PERFORM ui_transition_reservation(booking, 'completed');
    PERFORM ui_set_table_status(fixture.desk, 'available');
    IF pg_temp.desk_state(fixture.desk) <> 'available:false:false' THEN
      RAISE EXCEPTION 'Release after completion failed';
    END IF;

    -- Same guard when only reservations.table_id links the seated booking.
    RESET ROLE;
    UPDATE reservations SET status = 'seated' WHERE id = booking;
    UPDATE tables SET status = 'occupied', occupied_since = now() WHERE id = fixture.desk;
    SET LOCAL ROLE authenticated;
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'available', 'table_has_seated_reservation');
    RESET ROLE;
    UPDATE reservations SET status = 'completed' WHERE id = booking;
    -- Ocupar is refused while a table still points at a reservation.
    UPDATE tables SET status = 'available', occupied_since = NULL, current_reservation_id = booking
      WHERE id = fixture.desk;
    SET LOCAL ROLE authenticated;
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'occupied');
    RESET ROLE;
    -- Blocked and inactive tables are out of reach.
    UPDATE tables SET status = 'blocked', current_reservation_id = NULL WHERE id = fixture.desk;
    SET LOCAL ROLE authenticated;
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'available');
    RESET ROLE;
    UPDATE tables SET status = 'occupied', is_active = false WHERE id = fixture.desk;
    SET LOCAL ROLE authenticated;
    PERFORM pg_temp.expect_table_rejection(fixture.desk, 'available');
    RESET ROLE;
    UPDATE tables SET status = 'available', is_active = true WHERE id = fixture.desk;
  END LOOP;
  RAISE NOTICE 'table_status: all checks passed for waiter, manager and owner';
END $$;
ROLLBACK;
