-- Datos ficticios para QA en navegador.
DO $s$
DECLARE
  uid uuid := (SELECT id FROM auth.users WHERE email = 'encargada@ficticio.test');
  ten uuid := '11111111-1111-4111-8111-111111111111';
  room uuid := '22222222-2222-4222-8222-222222222222';
  room2 uuid := '22222222-2222-4222-8222-333333333333';
  t4 uuid := '33333333-3333-4333-8333-333333333333';
  t2 uuid := '33333333-3333-4333-8333-444444444444';
  sh uuid := '44444444-4444-4444-8444-444444444444';
  g uuid := '55555555-5555-4555-8555-555555555555';
BEGIN
  INSERT INTO tenants(id, name, slug) VALUES (ten, 'Restaurante Ficticio', 'ficticio-qa');
  INSERT INTO user_profiles(id, tenant_id, role, full_name, is_active) VALUES (uid, ten, 'owner', 'Encargada Ficticia', true);
  INSERT INTO rooms(id, tenant_id, name, canvas_width, canvas_height, sort_order) VALUES
    (room, ten, 'Salón QA', 1200, 800, 1), (room2, ten, 'Terraza QA', 1000, 700, 2);
  INSERT INTO table_types(id, tenant_id, name, shape, capacity, width, height, color) VALUES
    (t4, ten, 'Mesa 4 pers.', 'square', 4, 80, 80, '#10b981'),
    (t2, ten, 'Mesa 2 pers.', 'circle', 2, 60, 60, '#3b82f6');
  INSERT INTO tables(id, room_id, table_type_id, label, position_x, position_y, sort_order) VALUES
    ('66666666-6666-4666-8666-000000000001', room, t4, 'M1', 150, 150, 1),
    ('66666666-6666-4666-8666-000000000002', room, t4, 'M2', 350, 150, 2),
    ('66666666-6666-4666-8666-000000000003', room, t4, 'M3', 550, 150, 3),
    ('66666666-6666-4666-8666-000000000004', room, t2, 'M4', 150, 400, 4),
    ('66666666-6666-4666-8666-000000000005', room, t2, 'M5', 350, 400, 5),
    ('66666666-6666-4666-8666-000000000006', room, t4, 'M6', 550, 400, 6),
    ('66666666-6666-4666-8666-000000000007', room2, t4, 'T1', 200, 200, 1);
  INSERT INTO shifts(id, tenant_id, name, start_time, end_time, days_of_week) VALUES
    (sh, ten, 'Cena', '19:00', '23:30', '{1,2,3,4,5,6,7}'),
    ('44444444-4444-4444-8444-555555555555', ten, 'Comida', '13:00', '16:00', '{1,2,3,4,5,6,7}');
  -- Reserva de grupo M2+M3 para editar (F3) a las 20:30.
  INSERT INTO table_groups(id, room_id, label, is_active) VALUES (g, room, 'M2+M3', true);
  INSERT INTO table_group_members VALUES (g, '66666666-6666-4666-8666-000000000002'), (g, '66666666-6666-4666-8666-000000000003');
  INSERT INTO reservations(id, tenant_id, room_id, shift_id, group_id, guest_name, guest_phone, party_size, date, time, duration_minutes, status) VALUES
    ('77777777-7777-4777-8777-000000000001', ten, room, sh, g, 'Cliente Ficticio Grupo', '600000001', 8, current_date, '20:30', 90, 'confirmed');
END $s$;
UPDATE reservations SET party_size = 4 WHERE id = '77777777-7777-4777-8777-000000000001';
-- Unión libre M5+M6 (sin reservas) que el modal sugiere como alternativa.
INSERT INTO table_groups(id, room_id, label, is_active) VALUES ('55555555-5555-4555-8555-666666666666', '22222222-2222-4222-8222-222222222222', 'M5+M6', true);
INSERT INTO table_group_members VALUES ('55555555-5555-4555-8555-666666666666', '66666666-6666-4666-8666-000000000005'), ('55555555-5555-4555-8555-666666666666', '66666666-6666-4666-8666-000000000006');
