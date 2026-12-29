\set ON_ERROR_STOP 0
SELECT 'anon_exec_ui_create', has_function_privilege('anon','public.ui_create_reservation(jsonb)','EXECUTE');
SELECT 'anon_exec_ui_edit', has_function_privilege('anon','public.ui_edit_reservation(uuid,timestamptz,jsonb)','EXECUTE');
SELECT 'auth_select_requests', has_table_privilege('authenticated','reservation_internal.requests','SELECT');
\echo '--- P6b sala/mesa de B desde A'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a1',true) ;
SELECT 'cross_room', (ui_create_reservation(jsonb_build_object('guest_name','X','party_size',2,'date','2027-01-10','time','20:00','room_id','bbbbbbbb-1111-0000-0000-000000000000','table_id','bbbbbbbb-3333-0000-0000-000000000001'))->>'room_id');
ROLLBACK;
\echo '--- P7b status/payment del cliente en alta'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a2',true) ;
SELECT 'client_status', r->>'status', r->>'payment_status' FROM (SELECT ui_create_reservation(jsonb_build_object('guest_name','X','party_size',2,'date','2027-01-11','time','13:00','status','seated','payment_status','paid','table_id','aaaaaaaa-3333-0000-0000-000000000001','room_id','aaaaaaaa-1111-0000-0000-000000000000')) r) s;
ROLLBACK;
\echo '--- R1 mesa sin table_type'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a1',true) ;
SELECT 'untyped_table', ui_create_reservation(jsonb_build_object('guest_name','X','party_size',2,'date','2027-01-11','time','13:00','table_id','aaaaaaaa-3333-0000-0000-000000000002','room_id','aaaaaaaa-1111-0000-0000-000000000000'))->>'id';
ROLLBACK;
\echo '--- R2 borrar tipo de mesa deja reservas futuras sin edición'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a1',true) ;
SELECT (ui_create_reservation(jsonb_build_object('guest_name','X','party_size',2,'date','2027-01-11','time','13:00','table_id','aaaaaaaa-3333-0000-0000-000000000001','room_id','aaaaaaaa-1111-0000-0000-000000000000'))->>'id') AS rid \gset
SELECT 'deleted_type', ui_delete_table_type('aaaaaaaa-2222-0000-0000-000000000000') IS NOT NULL;
SELECT updated_at AS seen FROM reservations WHERE id=:'rid' \gset
SELECT 'edit_after_type_delete', ui_edit_reservation(:'rid', :'seen', '{"time":"14:00"}'::jsonb)->>'time';
ROLLBACK;
\echo '--- R3 idempotencia: misma clave dos veces'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a1',true) ;
SELECT 'k1', ui_create_reservation('{"request_id":"11111111-1111-1111-1111-111111111111","guest_name":"K","party_size":2,"date":"2027-01-14","time":"13:00"}')->>'reservation_number';
SELECT 'k1_retry', ui_create_reservation('{"request_id":"11111111-1111-1111-1111-111111111111","guest_name":"K","party_size":2,"date":"2027-01-14","time":"13:00"}')->>'reservation_number';
SELECT 'k1_changed', ui_create_reservation('{"request_id":"11111111-1111-1111-1111-111111111111","guest_name":"K2","party_size":2,"date":"2027-01-14","time":"13:00"}')->>'reservation_number';
ROLLBACK;
\echo '--- R4 cancelar reserva sentada por voz deja mesa ocupada'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a1',true) ;
SELECT (ui_create_reservation(jsonb_build_object('guest_name','S','party_size',2,'date','2027-01-15','time','13:00','table_id','aaaaaaaa-3333-0000-0000-000000000001','room_id','aaaaaaaa-1111-0000-0000-000000000000'))->>'id') AS sid \gset
SELECT 'seat', ui_transition_reservation(:'sid','seated') IS NOT NULL;
SELECT 'voice_cancel_seated', assistant_execute_reservation(jsonb_build_object('action','cancel_reservation','reservation_id',:'sid'))->>'status';
RESET ROLE; SELECT 'table_after', status, current_reservation_id = :'sid' FROM tables WHERE id='aaaaaaaa-3333-0000-0000-000000000001';
ROLLBACK;
\echo '--- R5 UPDATE directo sigue posible (remote) para payment_status'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a1',true) ;
SELECT (ui_create_reservation(jsonb_build_object('guest_name','Y','party_size',2,'date','2027-01-12','time','13:00'))->>'id') AS rid \gset
SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a2',true) ;
UPDATE reservations SET payment_status='paid', guest_phone='600000000' WHERE id=:'rid';
RESET ROLE; SELECT 'direct_update_pr21', payment_status FROM reservations WHERE id=:'rid';
ROLLBACK;
