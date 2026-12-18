BEGIN;
INSERT INTO tenants(id,name,slug) VALUES ('00000000-0000-0000-0000-000000000101','Fixture','fixture-commitments');
INSERT INTO auth.users(id) VALUES ('00000000-0000-0000-0000-000000000102'),('00000000-0000-0000-0000-000000000103');
INSERT INTO user_profiles(id,tenant_id,full_name,role,is_active)
SELECT id,'00000000-0000-0000-0000-000000000101','QA','owner',true FROM auth.users
WHERE id IN ('00000000-0000-0000-0000-000000000102','00000000-0000-0000-0000-000000000103');
INSERT INTO rooms(id,tenant_id,name) VALUES ('00000000-0000-0000-0000-000000000104','00000000-0000-0000-0000-000000000101','R');
INSERT INTO table_types(id,tenant_id,name,shape,capacity)
VALUES ('00000000-0000-0000-0000-000000000108','00000000-0000-0000-0000-000000000101','T','square',4);
INSERT INTO tables(id,room_id,label,table_type_id)
SELECT ('00000000-0000-0000-0000-00000000010'||i)::uuid,'00000000-0000-0000-0000-000000000104',i::text,
 '00000000-0000-0000-0000-000000000108' FROM generate_series(5,7) i;
INSERT INTO table_groups(id,room_id) VALUES ('00000000-0000-0000-0000-000000000156','00000000-0000-0000-0000-000000000104');
INSERT INTO table_group_members(group_id,table_id)
SELECT '00000000-0000-0000-0000-000000000156',id FROM tables
WHERE room_id='00000000-0000-0000-0000-000000000104' AND label IN ('5','6');
SET LOCAL request.jwt.claim.sub='00000000-0000-0000-0000-000000000102';
DO $$
DECLARE
 p jsonb:='{"guest_name":"Fixture","date":"2035-02-01","time":"23:30","party_size":3,"duration_minutes":720,"request_id":"10000000-0000-0000-0000-000000000001"}';
 g uuid:='00000000-0000-0000-0000-000000000156';
 t uuid:='00000000-0000-0000-0000-000000000106';
 extra uuid:='00000000-0000-0000-0000-000000000107';
 r jsonb;
 a jsonb;
 d int;
BEGIN
 SET LOCAL ROLE authenticated;
 r:=ui_create_reservation(p);
 IF r->>'id'<>ui_create_reservation(p)->>'id' THEN RAISE EXCEPTION 'duplicate'; END IF;
 BEGIN
   PERFORM ui_create_reservation(p||'{"party_size":4}');
   RAISE EXCEPTION 'missing mismatch';
 EXCEPTION WHEN SQLSTATE 'PT409' THEN NULL; END;
 PERFORM ui_update_party_size((r->>'id')::uuid,2,(r->>'updated_at')::timestamptz);
 IF NOT EXISTS (SELECT FROM reservations WHERE id=(r->>'id')::uuid AND party_size=2 AND assigned_tables='{}')
 THEN RAISE EXCEPTION 'party changed allocation'; END IF;
 PERFORM set_config('request.jwt.claim.sub','00000000-0000-0000-0000-000000000103',true);
 IF ui_create_reservation(p)->>'id'=r->>'id' THEN RAISE EXCEPTION 'actor leak'; END IF;
 p:=p-'request_id';
 FOREACH d IN ARRAY ARRAY[14,721] LOOP
   BEGIN
     PERFORM ui_create_reservation(p||jsonb_build_object('duration_minutes',d));
     RAISE EXCEPTION 'duration';
   EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'invalid_duration' THEN RAISE; END IF; END;
 END LOOP;
 BEGIN
   PERFORM ui_create_reservation(p||jsonb_build_object('group_id',g,'expected_table_ids',ARRAY[t]));
   RAISE EXCEPTION 'stale group selection';
 EXCEPTION WHEN SQLSTATE 'PT409' THEN NULL; END;
 r:=ui_create_reservation(p||jsonb_build_object('group_id',g));
 BEGIN
   PERFORM ui_create_reservation(p||jsonb_build_object('table_id',t,'date','2035-02-02','time','00:30'));
   RAISE EXCEPTION 'overlap';
 EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'table_conflict' THEN RAISE; END IF; END;
 RESET ROLE;
 INSERT INTO table_group_members VALUES(g,extra);
 UPDATE table_types SET capacity=2 WHERE id='00000000-0000-0000-0000-000000000108';
 SET LOCAL ROLE authenticated;
 IF NOT EXISTS (SELECT FROM reservations WHERE id=(r->>'id')::uuid AND assigned_capacity=8 AND cardinality(assigned_tables)=2)
 THEN RAISE EXCEPTION 'snapshot'; END IF;
 BEGIN
   PERFORM ui_create_reservation(p||jsonb_build_object('table_id',extra));
   RAISE EXCEPTION 'stale capacity';
 EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'capacity' THEN RAISE; END IF; END;
 PERFORM ui_transition_reservation((r->>'id')::uuid,'seated');
 IF (SELECT count(*) FROM tables WHERE current_reservation_id=(r->>'id')::uuid)<>2 THEN RAISE EXCEPTION 'seat snapshot'; END IF;
 a:=p||'{"action":"create_reservation","party_size":2,"duration_minutes":15,"request_id":"10000000-0000-0000-0000-000000000002","date":"2036-01-01"}';
 r:=assistant_execute_reservation(a);
 IF r->>'id'<>assistant_execute_reservation(a)->>'id' THEN RAISE EXCEPTION 'voice duplicate'; END IF;
END $$;
ROLLBACK;
