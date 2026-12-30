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
INSERT INTO tenants(id,name,slug) VALUES ('00000000-0000-0000-0000-000000000201','Other','other-commitments');
INSERT INTO shifts(id,tenant_id,name,start_time,end_time,is_active)
SELECT ('00000000-0000-0000-0000-00000000030'||n)::uuid,
 CASE WHEN n=2 THEN '00000000-0000-0000-0000-000000000201' ELSE '00000000-0000-0000-0000-000000000101' END::uuid,
 'Shift','10:00','23:59',n<>3 FROM generate_series(1,3) n;
INSERT INTO waiters(id,tenant_id,name,is_active)
SELECT id,tenant_id,'Staff',is_active FROM shifts WHERE name='Shift'
 AND tenant_id IN ('00000000-0000-0000-0000-000000000101','00000000-0000-0000-0000-000000000201');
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
 PERFORM ui_update_reservation((r->>'id')::uuid,'{"party_size":2}');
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
RESET ROLE;
UPDATE user_profiles SET tenant_id='00000000-0000-0000-0000-000000000201'
WHERE id='00000000-0000-0000-0000-000000000103';
DELETE FROM reservations WHERE tenant_id='00000000-0000-0000-0000-000000000101';
UPDATE table_types SET capacity=4 WHERE id='00000000-0000-0000-0000-000000000108';
SET LOCAL request.jwt.claim.sub='00000000-0000-0000-0000-000000000102';
DO $$
DECLARE
 valid uuid:='00000000-0000-0000-0000-000000000301';
 bad uuid;
 field text;
 p jsonb:=jsonb_build_object('guest_name','Initial','date','2037-01-01','time','14:00','party_size',2,
                              'shift_id',valid,'waiter_id',valid);
 r jsonb;
 id_key uuid;
 seen timestamptz;
 ids jsonb:='["00000000-0000-0000-0000-000000000105","00000000-0000-0000-0000-000000000107"]';
 edit jsonb:=jsonb_build_object('room_id','00000000-0000-0000-0000-000000000104','expected_table_ids',ids);
BEGIN
 SET LOCAL ROLE authenticated;
 r:=ui_create_reservation(p);
 id_key:=(r->>'id')::uuid;
 seen:=(r->>'updated_at')::timestamptz;
 FOREACH bad IN ARRAY ARRAY['00000000-0000-0000-0000-000000000302'::uuid,'00000000-0000-0000-0000-000000000303'::uuid] LOOP
   FOREACH field IN ARRAY ARRAY['shift_id','waiter_id'] LOOP
     BEGIN
       PERFORM ui_create_reservation(p||jsonb_build_object(field,bad));
       RAISE EXCEPTION 'invalid reference accepted';
     EXCEPTION WHEN raise_exception THEN IF SQLERRM<>('invalid_'||split_part(field,'_',1)) THEN RAISE; END IF; END;
     -- Edición: de otro restaurante, 42501 (contrato de #49); del mismo pero inactivo, invalid_shift/invalid_waiter.
     BEGIN
       PERFORM ui_update_reservation(id_key,jsonb_build_object('guest_name','Wrong',field,bad));
       RAISE EXCEPTION 'invalid edit';
     EXCEPTION WHEN insufficient_privilege THEN IF bad<>'00000000-0000-0000-0000-000000000302' THEN RAISE; END IF;
               WHEN raise_exception THEN IF SQLERRM<>('invalid_'||split_part(field,'_',1)) THEN RAISE; END IF; END;
   END LOOP;
 END LOOP;
 BEGIN
   PERFORM ui_update_reservation(id_key,edit||'{"party_size":99,"guest_name":"Wrong"}');
   RAISE EXCEPTION 'missing capacity check';
 EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'capacity' THEN RAISE; END IF; END;
 IF (SELECT count(*) FROM table_groups)<>1 OR (SELECT count(*) FROM reservations)<>1 OR
    NOT EXISTS (SELECT FROM reservations WHERE id=id_key AND guest_name='Initial' AND group_id IS NULL)
 THEN RAISE EXCEPTION 'partial operation'; END IF;
 r:=ui_update_reservation(id_key,edit||'{"guest_name":"Updated","party_size":4,"notes":"Note","guest_email":"qa@example.invalid","send_email":true}');
 IF r->>'guest_name'<>'Updated' OR r->'assigned_tables'<>ids OR r->>'assigned_capacity'<>'8' OR r->>'table_id' IS NOT NULL
 THEN RAISE EXCEPTION 'edit failed'; END IF;
 IF ui_create_reservation(p||edit||'{"time":"16:00"}')->>'group_id' IS DISTINCT FROM r->>'group_id'
 THEN RAISE EXCEPTION 'group reuse'; END IF;
 PERFORM set_config('request.jwt.claim.sub','00000000-0000-0000-0000-000000000103',true);
 BEGIN
   PERFORM ui_update_reservation(id_key,'{"guest_name":"Wrong"}');
   RAISE EXCEPTION 'cross tenant edit';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
END $$;
-- Marca de reasignación (#46 sobre main): solo la fijan las RPC de confianza; un cliente no puede.
RESET ROLE;
SET LOCAL request.jwt.claim.sub='00000000-0000-0000-0000-000000000102';
DO $$
DECLARE
 room uuid:='00000000-0000-0000-0000-000000000104';
 t5 uuid:='00000000-0000-0000-0000-000000000105';
 t6 uuid:='00000000-0000-0000-0000-000000000106';
 t7 uuid:='00000000-0000-0000-0000-000000000107';
 bare uuid:='00000000-0000-0000-0000-000000000109';
 a uuid; b uuid; r jsonb;
BEGIN
 DELETE FROM reservations WHERE tenant_id='00000000-0000-0000-0000-000000000101';
 INSERT INTO tables(id,room_id,label) VALUES (bare,room,'sin tipo');
 SET LOCAL ROLE authenticated;
 a:=(ui_create_reservation(jsonb_build_object('guest_name','A','date','2038-01-01','time','20:00','party_size',2,'room_id',room,'table_id',t5))->>'id')::uuid;
 b:=(ui_create_reservation(jsonb_build_object('guest_name','B','date','2038-01-01','time','20:00','party_size',2,'room_id',room,'table_id',t6))->>'id')::uuid;
 -- M1 la RPC de edición reasigna (mesa -> otra mesa libre) y guard_booking la valida.
 r:=ui_update_reservation(a,jsonb_build_object('table_id',t7));
 IF r->'assigned_tables'<>jsonb_build_array(t7) THEN RAISE EXCEPTION 'M1 reasignación por RPC: %',r->'assigned_tables'; END IF;
 -- M2 reasignar encima de otra reserva viva: table_conflict.
 BEGIN PERFORM ui_update_reservation(a,jsonb_build_object('table_id',t6)); RAISE EXCEPTION 'M2 solape aceptado';
 EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'table_conflict' THEN RAISE; END IF; END;
 -- M3 un cliente no puede escribir la marca (sin USAGE en reservation_internal).
 BEGIN INSERT INTO reservation_internal.allocation_edits(reservation_id) VALUES (b); RAISE EXCEPTION 'M3 marca escrita por un cliente';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
 BEGIN PERFORM count(*) FROM reservation_internal.allocation_edits; RAISE EXCEPTION 'M3b marca legible por un cliente';
 EXCEPTION WHEN insufficient_privilege THEN NULL; END;
 -- M4 ni escribiendo directamente en reservations (sin grant tras #50, o bloqueado por guard_booking).
 BEGIN UPDATE reservations SET table_id=t5 WHERE id=b; RAISE EXCEPTION 'M4 reasignación directa aceptada';
 EXCEPTION WHEN insufficient_privilege THEN NULL;
           WHEN raise_exception THEN IF SQLERRM<>'immutable_allocation' THEN RAISE; END IF; END;
 -- M5 un GUC fijado por el cliente no sirve de marca.
 PERFORM set_config('reservation_internal.allocation_edit',b::text,true);
 BEGIN UPDATE reservations SET table_id=t5 WHERE id=b; RAISE EXCEPTION 'M5 GUC aceptado como marca';
 EXCEPTION WHEN insufficient_privilege THEN NULL;
           WHEN raise_exception THEN IF SQLERRM<>'immutable_allocation' THEN RAISE; END IF; END;
 RESET ROLE;
 -- M6 sin marca, ni el propietario de la base reasigna; la marca de OTRA reserva no sirve.
 BEGIN UPDATE reservations SET table_id=t5 WHERE id=b; RAISE EXCEPTION 'M6 reasignación sin marca';
 EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'immutable_allocation' THEN RAISE; END IF; END;
 INSERT INTO reservation_internal.allocation_edits(reservation_id) VALUES (a);
 BEGIN UPDATE reservations SET table_id=t5 WHERE id=b; RAISE EXCEPTION 'M6b marca de otra reserva aceptada';
 EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'immutable_allocation' THEN RAISE; END IF; END;
 DELETE FROM reservation_internal.allocation_edits;
 IF (SELECT table_id FROM reservations WHERE id=b)<>t6 THEN RAISE EXCEPTION 'M4-M6 la reserva B cambió'; END IF;
 -- M7 la RPC no deja marcas tras la transacción de edición.
 IF EXISTS (SELECT FROM reservation_internal.allocation_edits) THEN RAISE EXCEPTION 'M7 marca residual'; END IF;
 -- M8 mesa sin tipo: se reserva sin límite de aforo y se edita.
 SET LOCAL ROLE authenticated;
 r:=ui_create_reservation(jsonb_build_object('guest_name','C','date','2038-01-02','time','20:00','party_size',9,'room_id',room,'table_id',bare));
 IF r->>'assigned_capacity' IS NOT NULL OR r->'assigned_tables'<>jsonb_build_array(bare) THEN RAISE EXCEPTION 'M8 mesa sin tipo: %',r; END IF;
 PERFORM ui_update_reservation((r->>'id')::uuid,'{"party_size":12,"time":"21:00"}');
 -- M9 table_ids en la edición: dos mesas -> grupo; una -> mesa; vacío -> sin mesa.
 r:=ui_update_reservation(b,jsonb_build_object('table_ids',jsonb_build_array(t6,t5)));
 IF r->>'group_id' IS NULL OR r->>'table_id' IS NOT NULL OR r->>'assigned_capacity'<>'8' THEN RAISE EXCEPTION 'M9 grupo: %',r; END IF;
 r:=ui_update_reservation(b,jsonb_build_object('table_ids',jsonb_build_array(t5)));
 IF r->>'table_id'<>t5::text OR r->>'group_id' IS NOT NULL THEN RAISE EXCEPTION 'M9b una mesa: %',r; END IF;
 r:=ui_update_reservation(b,'{"table_ids":[]}');
 IF r->>'table_id' IS NOT NULL OR r->'assigned_tables'<>'[]'::jsonb THEN RAISE EXCEPTION 'M9c sin mesa: %',r; END IF;
 RESET ROLE;
 RAISE NOTICE 'PASS commitments M1-M9 marca de reasignación, mesas sin tipo y table_ids en la edición';
END $$;
ROLLBACK;
