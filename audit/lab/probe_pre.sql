\set ON_ERROR_STOP 0
\echo '--- ACL'
SELECT 'anon_exec_ui_create', has_function_privilege('anon','public.ui_create_reservation(jsonb)','EXECUTE');
SELECT 'anon_exec_assistant', has_function_privilege('anon','public.assistant_execute_reservation(jsonb)','EXECUTE');
SELECT 'anon_exec_current_tenant_id', has_function_privilege('anon','public.current_tenant_id()','EXECUTE');
SELECT 'anon_truncate_reservations', has_table_privilege('anon','public.reservations','TRUNCATE');
SELECT 'auth_update_reservations', has_table_privilege('authenticated','public.reservations','UPDATE');
SELECT 'auth_insert_user_profiles', has_table_privilege('authenticated','public.user_profiles','INSERT');
SELECT 'auth_select_tenants', has_table_privilege('authenticated','public.tenants','SELECT');
SELECT 'auth_insert_tables', has_table_privilege('authenticated','public.tables','INSERT');
\echo '--- P1 escalada: usuario nuevo c1 sin perfil se inserta como owner del restaurante A'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000c1',true);
INSERT INTO user_profiles(id,tenant_id,role,full_name) VALUES ('00000000-0000-0000-0000-0000000000c1','aaaaaaaa-0000-0000-0000-000000000000','owner','Intruso');
SELECT 'c1_ve_secretos_A', count(*) FROM tenants WHERE stripe_secret_key IS NOT NULL;
ROLLBACK;
\echo '--- P2 waiter A se asciende a owner'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a2',true);
UPDATE user_profiles SET role='owner' WHERE id='00000000-0000-0000-0000-0000000000a2';
RESET ROLE; SELECT 'a2_role', role FROM user_profiles WHERE id='00000000-0000-0000-0000-0000000000a2';
ROLLBACK;
\echo '--- P3 waiter A lee secretos del tenant'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a2',true);
SELECT 'a2_lee_stripe_secret', (stripe_secret_key IS NOT NULL) FROM tenants;
ROLLBACK;
\echo '--- P4 anon TRUNCATE (RLS no aplica)'
BEGIN; SET LOCAL ROLE anon; TRUNCATE reservation_logs; RESET ROLE; SELECT 'anon_truncate_ok', true; ROLLBACK;
\echo '--- P5 anon crea tenant'
BEGIN; SET LOCAL ROLE anon; INSERT INTO tenants(name,slug) VALUES ('anon','anon-x'); RESET ROLE; SELECT 'anon_insert_tenant_ok', true; ROLLBACK;
\echo '--- P6 owner A crea reserva con sala y mesa de B (ui_create_reservation)'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a1',true);
SELECT 'cross_room', (ui_create_reservation(jsonb_build_object('guest_name','X','party_size',2,'date','2027-01-10','time','20:00','room_id','bbbbbbbb-1111-0000-0000-000000000000','table_id','bbbbbbbb-3333-0000-0000-000000000001'))->>'room_id');
ROLLBACK;
\echo '--- P7 waiter A marca pago como paid y estado seated desde el alta'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a2',true);
SELECT 'client_status', r->>'status', r->>'payment_status' FROM (SELECT ui_create_reservation(jsonb_build_object('guest_name','X','party_size',2,'date','2027-01-11','time','13:00','status','seated','payment_status','paid','is_prepayment',true,'prepayment_amount',50)) r) s;
ROLLBACK;
\echo '--- P8 waiter A UPDATE directo payment_status=paid (emails.ts / Confirmar pago)'
BEGIN; SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a1',true);
SELECT (ui_create_reservation(jsonb_build_object('guest_name','Y','party_size',2,'date','2027-01-12','time','13:00'))->>'id') AS rid \gset
SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a2',true);
UPDATE reservations SET payment_status='paid', room_id='bbbbbbbb-1111-0000-0000-000000000000' WHERE id=:'rid';
RESET ROLE; SELECT 'direct_update', payment_status, room_id FROM reservations WHERE id=:'rid';
ROLLBACK;
\echo '--- P9 inactivo A sigue leyendo reservas'
BEGIN; UPDATE user_profiles SET is_active=false WHERE id='00000000-0000-0000-0000-0000000000a2';
SET LOCAL ROLE authenticated; SELECT set_config('request.jwt.claim.sub','00000000-0000-0000-0000-0000000000a2',true);
SELECT 'inactive_reads_rooms', count(*) FROM rooms;
SELECT 'inactive_assistant', assistant_execute_reservation('{"action":"create_reservation","guest_name":"Z","party_size":2,"date":"2027-01-13","time":"13:00"}'::jsonb)->>'status';
ROLLBACK;
