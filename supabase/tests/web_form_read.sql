-- Run with psql -v ON_ERROR_STOP=1 against a migrated disposable local database.
-- Checks that authenticated users can read user_profiles, table_groups,
-- table_group_members, waiters, table_types and rooms for their own tenant only,
-- that anon gets no SELECT, and that no INSERT/UPDATE/DELETE was granted
-- beyond the table-group writes of 20261229020000.
BEGIN;
DO $$
DECLARE
  t uuid;
  u uuid;
  r uuid;
  m uuid;
  g uuid;
  w uuid;
  tt uuid;
  fixture record;
  rel text;
  priv text;
BEGIN
  FOREACH rel IN ARRAY ARRAY['user_profiles', 'table_groups', 'table_group_members', 'waiters', 'table_types', 'rooms'] LOOP
    IF NOT has_table_privilege('authenticated', 'public.' || rel, 'SELECT') THEN
      RAISE EXCEPTION 'authenticated lacks SELECT on %', rel;
    END IF;
    IF has_table_privilege('anon', 'public.' || rel, 'SELECT') THEN
      RAISE EXCEPTION 'anon must not read %', rel;
    END IF;
    FOREACH priv IN ARRAY ARRAY['INSERT', 'UPDATE', 'DELETE'] LOOP
      -- Unir y separar mesas escribe directamente (20261229020000): solo
      -- INSERT/DELETE en table_groups e INSERT en table_group_members.
      CONTINUE WHEN (rel, priv) IN (('table_groups', 'INSERT'), ('table_groups', 'DELETE'),
                                     ('table_group_members', 'INSERT'));
      IF has_table_privilege('authenticated', 'public.' || rel, priv) THEN
        RAISE EXCEPTION 'unexpected % on % for authenticated', priv, rel;
      END IF;
    END LOOP;
  END LOOP;

  CREATE TEMP TABLE qa_ids (tenant uuid, account uuid, room uuid, desk uuid, grp uuid, waiter uuid, ttype uuid);
  FOR i IN 1..2 LOOP
    t := gen_random_uuid(); u := gen_random_uuid(); r := gen_random_uuid();
    m := gen_random_uuid(); g := gen_random_uuid(); w := gen_random_uuid(); tt := gen_random_uuid();
    INSERT INTO auth.users(id) VALUES (u);
    INSERT INTO tenants(id, name, slug) VALUES (t, 'Fixture', t::text);
    INSERT INTO user_profiles(id, tenant_id, full_name, role) VALUES (u, t, 'QA', 'waiter');
    INSERT INTO rooms(id, tenant_id, name) VALUES (r, t, 'QA');
    INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES (tt, t, 'QA', 'square', 4);
    INSERT INTO tables(id, room_id, label, table_type_id) VALUES (m, r, 'M1', tt);
    INSERT INTO table_groups(id, room_id, label) VALUES (g, r, 'G1');
    INSERT INTO table_group_members(group_id, table_id) VALUES (g, m);
    INSERT INTO waiters(id, tenant_id, name) VALUES (w, t, 'QA');
    INSERT INTO qa_ids VALUES (t, u, r, m, g, w, tt);
  END LOOP;
  GRANT SELECT ON qa_ids TO authenticated;

  FOR fixture IN SELECT * FROM qa_ids LOOP
    PERFORM set_config('request.jwt.claim.sub', fixture.account::text, true);
    PERFORM set_config('request.jwt.claims', json_build_object('sub', fixture.account, 'role', 'authenticated')::text, true);
    SET LOCAL ROLE authenticated;
    IF (SELECT count(*) FROM user_profiles) <> 1
      OR NOT EXISTS (SELECT FROM user_profiles WHERE id = fixture.account AND tenant_id = fixture.tenant)
      OR (SELECT count(*) FROM table_groups) <> 1
      OR NOT EXISTS (SELECT FROM table_groups WHERE id = fixture.grp)
      OR (SELECT count(*) FROM table_group_members) <> 1
      OR NOT EXISTS (SELECT FROM table_group_members WHERE group_id = fixture.grp AND table_id = fixture.desk)
      OR (SELECT count(*) FROM waiters) <> 1
      OR NOT EXISTS (SELECT FROM waiters WHERE id = fixture.waiter)
      OR (SELECT count(*) FROM table_types) <> 1
      OR NOT EXISTS (SELECT FROM table_types WHERE id = fixture.ttype) THEN
      RAISE EXCEPTION 'tenant-scoped read failed for %', fixture.account;
    END IF;
    RESET ROLE;
  END LOOP;

  -- Authenticated user without a profile sees nothing.
  PERFORM set_config('request.jwt.claim.sub', gen_random_uuid()::text, true);
  SET LOCAL ROLE authenticated;
  IF EXISTS (SELECT FROM user_profiles) OR EXISTS (SELECT FROM table_groups)
    OR EXISTS (SELECT FROM table_group_members) OR EXISTS (SELECT FROM waiters)
    OR EXISTS (SELECT FROM table_types) THEN
    RAISE EXCEPTION 'user without profile can read tenant data';
  END IF;
  RESET ROLE;
END;
$$;
ROLLBACK;
