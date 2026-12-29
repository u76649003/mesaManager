-- Datos ficticios para postgrest-table-groups.mjs. Variables psql: oa, wa, ob
-- (ids de auth.users creados por signup real en GoTrue). Devuelve FX en JSON.
\set ON_ERROR_STOP 1
CREATE TEMP TABLE fx AS SELECT k, gen_random_uuid() AS v FROM unnest(ARRAY[
  'ta','tb','room_a','room_b','type_a','type_b','a5','a6','a7','a8','b1','b2',
  'grp_a_empty','grp_a_used','grp_b']) k;
DO $seed$
DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
BEGIN
  INSERT INTO tenants(id, name, slug) VALUES
    ((f->>'ta')::uuid, 'Ficticio A', 'qa35-a-' || left(f->>'ta', 8)),
    ((f->>'tb')::uuid, 'Ficticio B', 'qa35-b-' || left(f->>'tb', 8));
  INSERT INTO user_profiles(id, tenant_id, role, full_name, is_active) VALUES
    (current_setting('qa.oa')::uuid, (f->>'ta')::uuid, 'owner', 'Owner A', true),
    (current_setting('qa.wa')::uuid, (f->>'ta')::uuid, 'waiter', 'Camarero A', true),
    (current_setting('qa.ob')::uuid, (f->>'tb')::uuid, 'owner', 'Owner B', true);
  INSERT INTO rooms(id, tenant_id, name) VALUES
    ((f->>'room_a')::uuid, (f->>'ta')::uuid, 'Sala A'), ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES
    ((f->>'type_a')::uuid, (f->>'ta')::uuid, 'T4', 'square', 4), ((f->>'type_b')::uuid, (f->>'tb')::uuid, 'T4', 'square', 4);
  INSERT INTO tables(id, room_id, label, table_type_id)
    SELECT (f->>k)::uuid, (f->>CASE WHEN k LIKE 'a%' THEN 'room_a' ELSE 'room_b' END)::uuid, upper(k),
           (f->>CASE WHEN k LIKE 'a%' THEN 'type_a' ELSE 'type_b' END)::uuid
    FROM unnest(ARRAY['a5','a6','a7','a8','b1','b2']) k;
  INSERT INTO table_groups(id, room_id, label) VALUES
    ((f->>'grp_a_empty')::uuid, (f->>'room_a')::uuid, 'vacío A'),
    ((f->>'grp_a_used')::uuid, (f->>'room_a')::uuid, '6+7'),
    ((f->>'grp_b')::uuid, (f->>'room_b')::uuid, 'B1+B2');
  INSERT INTO table_group_members VALUES
    ((f->>'grp_a_used')::uuid, (f->>'a6')::uuid), ((f->>'grp_a_used')::uuid, (f->>'a7')::uuid),
    ((f->>'grp_b')::uuid, (f->>'b1')::uuid), ((f->>'grp_b')::uuid, (f->>'b2')::uuid);
END $seed$;
SELECT jsonb_object_agg(k, v) FROM fx;
