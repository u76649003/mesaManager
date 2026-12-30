-- ui_create_reservation: restaurante de sala/mesas/grupo y table_ids (20261230020000).
-- psql -X -v ON_ERROR_STOP=1 -f supabase/tests/create_reservation_tables.sql  (todo en BEGIN…ROLLBACK)
BEGIN;
INSERT INTO tenants(id,name,slug) VALUES
 ('00000000-0000-0000-0000-00000000a001','Fixture A','fixture-tables-a'),
 ('00000000-0000-0000-0000-00000000b001','Fixture B','fixture-tables-b');
INSERT INTO auth.users(id) VALUES ('00000000-0000-0000-0000-00000000a002'),('00000000-0000-0000-0000-00000000b002');
INSERT INTO user_profiles(id,tenant_id,full_name,role,is_active) VALUES
 ('00000000-0000-0000-0000-00000000a002','00000000-0000-0000-0000-00000000a001','QA A','waiter',true),
 ('00000000-0000-0000-0000-00000000b002','00000000-0000-0000-0000-00000000b001','QA B','owner',true);
INSERT INTO rooms(id,tenant_id,name) VALUES
 ('00000000-0000-0000-0000-00000000a010','00000000-0000-0000-0000-00000000a001','Sala A'),
 ('00000000-0000-0000-0000-00000000a020','00000000-0000-0000-0000-00000000a001','Terraza A'),
 ('00000000-0000-0000-0000-00000000b010','00000000-0000-0000-0000-00000000b001','Sala B');
INSERT INTO table_types(id,tenant_id,name,shape,capacity) VALUES
 ('00000000-0000-0000-0000-00000000a030','00000000-0000-0000-0000-00000000a001','T4','square',4),
 ('00000000-0000-0000-0000-00000000b030','00000000-0000-0000-0000-00000000b001','T4','square',4);
INSERT INTO tables(id,room_id,label,table_type_id) VALUES
 ('00000000-0000-0000-0000-00000000a101','00000000-0000-0000-0000-00000000a010','A1','00000000-0000-0000-0000-00000000a030'),
 ('00000000-0000-0000-0000-00000000a102','00000000-0000-0000-0000-00000000a010','A2','00000000-0000-0000-0000-00000000a030'),
 ('00000000-0000-0000-0000-00000000a103','00000000-0000-0000-0000-00000000a010','A3','00000000-0000-0000-0000-00000000a030'),
 ('00000000-0000-0000-0000-00000000a201','00000000-0000-0000-0000-00000000a020','T1','00000000-0000-0000-0000-00000000a030'),
 ('00000000-0000-0000-0000-00000000b101','00000000-0000-0000-0000-00000000b010','B1','00000000-0000-0000-0000-00000000b030'),
 ('00000000-0000-0000-0000-00000000b102','00000000-0000-0000-0000-00000000b010','B2','00000000-0000-0000-0000-00000000b030');
INSERT INTO table_groups(id,room_id,label) VALUES ('00000000-0000-0000-0000-00000000b300','00000000-0000-0000-0000-00000000b010','B1+B2');
INSERT INTO table_group_members(group_id,table_id) VALUES
 ('00000000-0000-0000-0000-00000000b300','00000000-0000-0000-0000-00000000b101'),
 ('00000000-0000-0000-0000-00000000b300','00000000-0000-0000-0000-00000000b102');

SET LOCAL request.jwt.claim.sub='00000000-0000-0000-0000-00000000a002';
DO $$
DECLARE
 base jsonb:='{"guest_name":"Ficticio","date":"2035-03-01","time":"21:00","party_size":2,"duration_minutes":90}';
 ra uuid:='00000000-0000-0000-0000-00000000a010';
 rt uuid:='00000000-0000-0000-0000-00000000a020';
 rb uuid:='00000000-0000-0000-0000-00000000b010';
 a1 uuid:='00000000-0000-0000-0000-00000000a101';
 a2 uuid:='00000000-0000-0000-0000-00000000a102';
 a3 uuid:='00000000-0000-0000-0000-00000000a103';
 t1 uuid:='00000000-0000-0000-0000-00000000a201';
 b1 uuid:='00000000-0000-0000-0000-00000000b101';
 gb uuid:='00000000-0000-0000-0000-00000000b300';
 r jsonb; r2 jsonb; n_res int; n_grp int; c record;
BEGIN
 SET LOCAL ROLE authenticated;
 n_res:=(SELECT count(*) FROM reservations); n_grp:=(SELECT count(*) FROM table_groups);
 -- Casos cruzados entre restaurantes: se rechazan sin dejar filas ni grupos
 FOR c IN SELECT * FROM (VALUES
   ('X1 sala de B',                jsonb_build_object('room_id',rb),                                   'invalid_room'),
   ('X2 sala de B con mesa de A',  jsonb_build_object('room_id',rb,'table_id',a1),                     'invalid_room'),
   ('X3 mesa de B',                jsonb_build_object('room_id',ra,'table_id',b1),                     'invalid_table'),
   ('X4 mesa de B sin sala',       jsonb_build_object('table_id',b1),                                  'invalid_table'),
   ('X5 table_ids A+B',            jsonb_build_object('room_id',ra,'table_ids',jsonb_build_array(a1,b1)), 'invalid_table'),
   ('X6 table_ids solo de B',      jsonb_build_object('table_ids',jsonb_build_array(b1)),              'invalid_table'),
   ('X7 grupo de B',               jsonb_build_object('room_id',ra,'group_id',gb),                     'invalid_group'),
   ('X8 grupo de B sin sala',      jsonb_build_object('group_id',gb),                                  'invalid_group'),
   ('V1 mesas de dos salas de A',  jsonb_build_object('table_ids',jsonb_build_array(a1,t1)),           'invalid_table'),
   ('V2 sala distinta de la mesa', jsonb_build_object('room_id',rt,'table_ids',jsonb_build_array(a1,a2)), 'invalid_table'),
   ('V3 table_id fuera de table_ids', jsonb_build_object('table_id',a3,'table_ids',jsonb_build_array(a1,a2)), 'invalid_table'),
   ('V4 table_ids no es lista',    jsonb_build_object('table_ids','x'),                                'invalid_table')
 ) v(label, extra, expected) LOOP
   BEGIN
     PERFORM ui_create_reservation(base||c.extra);
     RAISE EXCEPTION 'FAIL % aceptada', c.label;
   EXCEPTION WHEN raise_exception THEN
     IF SQLERRM<>c.expected THEN RAISE EXCEPTION 'FAIL %: got [%] expected [%]', c.label, SQLERRM, c.expected; END IF;
   END;
   RAISE NOTICE 'PASS %', c.label;
 END LOOP;
 IF (SELECT count(*) FROM reservations)<>n_res OR (SELECT count(*) FROM table_groups)<>n_grp THEN
   RAISE EXCEPTION 'FAIL los rechazos dejaron filas o grupos';
 END IF;
 RAISE NOTICE 'PASS X9 los rechazos no dejan filas ni grupos';

 -- G1: table_ids con dos mesas y sin grupo previo: crea el grupo y reserva ambas
 r:=ui_create_reservation(base||jsonb_build_object('room_id',ra,'party_size',8,'table_ids',jsonb_build_array(a2,a1)));
 IF (r->>'group_id') IS NULL OR r->>'table_id' IS NOT NULL OR (r->>'room_id')::uuid<>ra
    OR (SELECT assigned_tables FROM reservations WHERE id=(r->>'id')::uuid)<>ARRAY[a1,a2]
    OR (SELECT assigned_capacity FROM reservations WHERE id=(r->>'id')::uuid)<>8
    OR (SELECT count(*) FROM table_group_members WHERE group_id=(r->>'group_id')::uuid)<>2
 THEN RAISE EXCEPTION 'FAIL G1 grupo de dos mesas: %', r; END IF;
 RAISE NOTICE 'PASS G1 table_ids de dos mesas crea el grupo y reserva ambas (8 plazas)';
 -- G2: mismas mesas, otra hora y sin sala: reutiliza el grupo y deduce la sala
 r2:=ui_create_reservation(base||jsonb_build_object('time','13:00','table_ids',jsonb_build_array(a1,a2)));
 IF r2->>'group_id'<>r->>'group_id' OR (r2->>'room_id')::uuid<>ra THEN RAISE EXCEPTION 'FAIL G2 %', r2; END IF;
 RAISE NOTICE 'PASS G2 reutiliza el grupo activo y deduce la sala';
 -- G3: solape con una mesa del grupo
 BEGIN
   PERFORM ui_create_reservation(base||jsonb_build_object('time','21:30','table_ids',jsonb_build_array(a2,a3)));
   RAISE EXCEPTION 'FAIL G3 solape aceptado';
 EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'table_conflict' THEN RAISE EXCEPTION 'FAIL G3 got [%]', SQLERRM; END IF;
 END;
 RAISE NOTICE 'PASS G3 solape de una mesa del grupo -> table_conflict';
 -- G4: capacidad insuficiente para el grupo
 BEGIN
   PERFORM ui_create_reservation(base||jsonb_build_object('time','10:00','party_size',9,'table_ids',jsonb_build_array(a1,a2)));
   RAISE EXCEPTION 'FAIL G4 capacidad aceptada';
 EXCEPTION WHEN raise_exception THEN IF SQLERRM<>'capacity' THEN RAISE EXCEPTION 'FAIL G4 got [%]', SQLERRM; END IF;
 END;
 RAISE NOTICE 'PASS G4 9 personas en 8 plazas -> capacity';
 -- S1: table_ids con una sola mesa equivale a table_id
 r:=ui_create_reservation(base||jsonb_build_object('table_ids',jsonb_build_array(a3)));
 IF (r->>'table_id')::uuid<>a3 OR r->>'group_id' IS NOT NULL OR (r->>'room_id')::uuid<>ra THEN RAISE EXCEPTION 'FAIL S1 %', r; END IF;
 RAISE NOTICE 'PASS S1 una sola mesa en table_ids -> table_id';
 -- S2: compatibilidad: table_id y room_id como antes
 r:=ui_create_reservation(base||jsonb_build_object('time','12:00','room_id',ra,'table_id',a3));
 IF (r->>'table_id')::uuid<>a3 THEN RAISE EXCEPTION 'FAIL S2 %', r; END IF;
 RAISE NOTICE 'PASS S2 table_id + room_id sigue funcionando';
 -- S3: sin mesa ni sala (reserva sin asignar)
 r:=ui_create_reservation(base);
 IF r->>'table_id' IS NOT NULL OR r->>'group_id' IS NOT NULL THEN RAISE EXCEPTION 'FAIL S3 %', r; END IF;
 RAISE NOTICE 'PASS S3 reserva sin mesa';
END $$;

-- B: el restaurante B no ve nada de A y su grupo sigue intacto
RESET ROLE;
SET LOCAL request.jwt.claim.sub='00000000-0000-0000-0000-00000000b002';
DO $$
BEGIN
 SET LOCAL ROLE authenticated;
 IF EXISTS (SELECT FROM reservations WHERE tenant_id='00000000-0000-0000-0000-00000000a001') THEN
   RAISE EXCEPTION 'FAIL B ve reservas de A';
 END IF;
 IF (SELECT count(*) FROM table_group_members WHERE group_id='00000000-0000-0000-0000-00000000b300')<>2 THEN
   RAISE EXCEPTION 'FAIL grupo de B alterado';
 END IF;
 RAISE NOTICE 'PASS B1 B no ve reservas de A y su grupo sigue intacto';
END $$;
ROLLBACK;
