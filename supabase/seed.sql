-- ============================================================
-- SEED LOCAL: datos ficticios para QA del issue #27
-- Solo para el entorno local (supabase db reset). Nunca en remoto.
-- Credenciales: owner@demo.es / demo12345 (tenant A)
--               owner2@demo.es / demo12345 (tenant B, aislamiento)
-- ============================================================

-- ── Usuarios de autenticación ────────────────────────────────
INSERT INTO auth.users (
  instance_id, id, aud, role, email, encrypted_password,
  email_confirmed_at, raw_app_meta_data, raw_user_meta_data,
  created_at, updated_at
) VALUES
  ('00000000-0000-0000-0000-000000000000', 'a0000000-0000-4000-8000-000000000001',
   'authenticated', 'authenticated', 'owner@demo.es',
   extensions.crypt('demo12345', extensions.gen_salt('bf')), now(),
   '{"provider":"email","providers":["email"]}',
   '{"sub":"a0000000-0000-4000-8000-000000000001","email":"owner@demo.es","full_name":"Ana Propietaria","provider":"email"}',
   now(), now()),
  ('00000000-0000-0000-0000-000000000000', 'a0000000-0000-4000-8000-000000000002',
   'authenticated', 'authenticated', 'owner2@demo.es',
   extensions.crypt('demo12345', extensions.gen_salt('bf')), now(),
   '{"provider":"email","providers":["email"]}',
   '{"sub":"a0000000-0000-4000-8000-000000000002","email":"owner2@demo.es","full_name":"Bruno Barra","provider":"email"}',
   now(), now());

INSERT INTO auth.identities (
  id, user_id, identity_data, provider, provider_id,
  last_sign_in_at, created_at, updated_at
) VALUES
  (gen_random_uuid(), 'a0000000-0000-4000-8000-000000000001',
   '{"sub":"a0000000-0000-4000-8000-000000000001","email":"owner@demo.es","email_verified":true}',
   'email', 'owner@demo.es', now(), now(), now()),
  (gen_random_uuid(), 'a0000000-0000-4000-8000-000000000002',
   '{"sub":"a0000000-0000-4000-8000-000000000002","email":"owner2@demo.es","email_verified":true}',
   'email', 'owner2@demo.es', now(), now(), now());

-- GoTrue no tolera NULL en las columnas de token: sin esto el login devuelve
-- 500 "Database error querying schema" (web y Android).
UPDATE auth.users SET
  confirmation_token = COALESCE(confirmation_token, ''),
  recovery_token = COALESCE(recovery_token, ''),
  email_change_token_new = COALESCE(email_change_token_new, ''),
  email_change = COALESCE(email_change, ''),
  email_change_token_current = COALESCE(email_change_token_current, ''),
  phone_change = COALESCE(phone_change, ''),
  phone_change_token = COALESCE(phone_change_token, ''),
  reauthentication_token = COALESCE(reauthentication_token, '')
WHERE email IN ('owner@demo.es', 'owner2@demo.es');

-- ── Tenants y perfiles ───────────────────────────────────────
INSERT INTO tenants (id, name, slug, subscription_plan, subscription_status, default_reservation_duration) VALUES
  ('f0000000-0000-4000-8000-00000000000a', 'Restaurante La Sartén', 'la-sarten-demo', 'trial', 'active', 90),
  ('f0000000-0000-4000-8000-00000000000b', 'Café de la Barra', 'cafe-barra-demo', 'trial', 'active', 60);

INSERT INTO user_profiles (id, tenant_id, role, full_name) VALUES
  ('a0000000-0000-4000-8000-000000000001', 'f0000000-0000-4000-8000-00000000000a', 'owner', 'Ana Propietaria'),
  ('a0000000-0000-4000-8000-000000000002', 'f0000000-0000-4000-8000-00000000000b', 'owner', 'Bruno Barra');

-- ── Salones ──────────────────────────────────────────────────
INSERT INTO rooms (id, tenant_id, name, canvas_width, canvas_height, sort_order) VALUES
  ('e0000000-0000-4000-8000-0000000000a1', 'f0000000-0000-4000-8000-00000000000a', 'Salón Principal', 1200, 800, 0),
  ('e0000000-0000-4000-8000-0000000000a2', 'f0000000-0000-4000-8000-00000000000a', 'Terraza', 1200, 800, 1),
  ('e0000000-0000-4000-8000-0000000000a3', 'f0000000-0000-4000-8000-00000000000a', 'Salón Privado', 1200, 800, 2),
  ('e0000000-0000-4000-8000-0000000000b1', 'f0000000-0000-4000-8000-00000000000b', 'Barra', 1200, 800, 0);

-- ── Tipos de mesa (la capacidad vive aquí) ───────────────────
INSERT INTO table_types (id, tenant_id, name, shape, capacity, width, height, color) VALUES
  ('d0000000-0000-4000-8000-000000000002', 'f0000000-0000-4000-8000-00000000000a', '2 plazas', 'circle', 2, 70, 70, '#3b82f6'),
  ('d0000000-0000-4000-8000-000000000004', 'f0000000-0000-4000-8000-00000000000a', '4 plazas', 'square', 4, 90, 90, '#8b5cf6'),
  ('d0000000-0000-4000-8000-000000000006', 'f0000000-0000-4000-8000-00000000000a', '6 plazas', 'rectangle', 6, 130, 80, '#10b981'),
  ('d0000000-0000-4000-8000-000000000008', 'f0000000-0000-4000-8000-00000000000a', '8 plazas', 'rectangle', 8, 160, 80, '#f59e0b'),
  ('d0000000-0000-4000-8000-0000000000b2', 'f0000000-0000-4000-8000-00000000000b', '2 plazas', 'circle', 2, 70, 70, '#3b82f6');

-- ── Mesas tenant A ───────────────────────────────────────────
-- Salón Principal: M1-M4 (2pax), M5-M10 (4pax), M11-M12 (6pax), M13-M14 (8paz)
INSERT INTO tables (id, room_id, table_type_id, label, position_x, position_y, sort_order)
SELECT gen_random_uuid(),
       'e0000000-0000-4000-8000-0000000000a1',
       CASE WHEN n <= 4 THEN 'd0000000-0000-4000-8000-000000000002'
            WHEN n <= 10 THEN 'd0000000-0000-4000-8000-000000000004'
            WHEN n <= 12 THEN 'd0000000-0000-4000-8000-000000000006'
            ELSE 'd0000000-0000-4000-8000-000000000008' END::uuid,
       'M' || n,
       90 + ((n - 1) % 7) * 160,
       CASE WHEN n <= 7 THEN 150 ELSE 450 END,
       n
FROM generate_series(1, 14) AS n;

-- Terraza: T1-T4 (2paz), T5-T8 (4paz), T9-T10 (6paz)
INSERT INTO tables (id, room_id, table_type_id, label, position_x, position_y, sort_order)
SELECT gen_random_uuid(),
       'e0000000-0000-4000-8000-0000000000a2',
       CASE WHEN n <= 4 THEN 'd0000000-0000-4000-8000-000000000002'
            WHEN n <= 8 THEN 'd0000000-0000-4000-8000-000000000004'
            ELSE 'd0000000-0000-4000-8000-000000000006' END::uuid,
       'T' || n,
       100 + ((n - 1) % 5) * 220,
       CASE WHEN n <= 5 THEN 150 ELSE 450 END,
       n
FROM generate_series(1, 10) AS n;

-- Salón Privado: P1-P6 (6paz)
INSERT INTO tables (id, room_id, table_type_id, label, position_x, position_y, sort_order)
SELECT gen_random_uuid(),
       'e0000000-0000-4000-8000-0000000000a3',
       'd0000000-0000-4000-8000-000000000006',
       'P' || n,
       200 + ((n - 1) % 3) * 320,
       CASE WHEN n <= 3 THEN 200 ELSE 500 END,
       n
FROM generate_series(1, 6) AS n;

-- Tenant B: 2 mesas en la barra
INSERT INTO tables (id, room_id, table_type_id, label, position_x, position_y, sort_order)
SELECT gen_random_uuid(),
       'e0000000-0000-4000-8000-0000000000b1',
       'd0000000-0000-4000-8000-0000000000b2',
       'B' || n, 200 + (n - 1) * 300, 300, n
FROM generate_series(1, 2) AS n;

-- ── Grupos de mesas (reservas de grupo: solo group_id) ───────
INSERT INTO table_groups (id, room_id, label) VALUES
  ('c0000000-0000-4000-8000-0000000000a1', 'e0000000-0000-4000-8000-0000000000a1', 'Grupo Familiar'),
  ('c0000000-0000-4000-8000-0000000000a2', 'e0000000-0000-4000-8000-0000000000a1', 'Banquete Esquina'),
  ('c0000000-0000-4000-8000-0000000000a3', 'e0000000-0000-4000-8000-0000000000a2', 'Mesa Larga Terraza'),
  ('c0000000-0000-4000-8000-0000000000a4', 'e0000000-0000-4000-8000-0000000000a3', 'Privado Completo');

INSERT INTO table_group_members (group_id, table_id)
SELECT 'c0000000-0000-4000-8000-0000000000a1', id FROM tables
WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label IN ('M5', 'M6', 'M7', 'M8');

INSERT INTO table_group_members (group_id, table_id)
SELECT 'c0000000-0000-4000-8000-0000000000a2', id FROM tables
WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label IN ('M13', 'M14');

INSERT INTO table_group_members (group_id, table_id)
SELECT 'c0000000-0000-4000-8000-0000000000a3', id FROM tables
WHERE room_id = 'e0000000-0000-4000-8000-0000000000a2' AND label IN ('T5', 'T6', 'T7', 'T8');

INSERT INTO table_group_members (group_id, table_id)
SELECT 'c0000000-0000-4000-8000-0000000000a4', id FROM tables
WHERE room_id = 'e0000000-0000-4000-8000-0000000000a3' AND label IN ('P1', 'P2', 'P3', 'P4');

-- ── Turnos tenant A ──────────────────────────────────────────
-- Domingo (7) sin ningún turno activo → día cerrado en Agenda/Plano.
INSERT INTO shifts (id, tenant_id, name, start_time, end_time, days_of_week, color, is_active, sort_order) VALUES
  ('b0000000-0000-4000-8000-0000000000a1', 'f0000000-0000-4000-8000-00000000000a',
   'Mediodía', '13:00', '16:30', '{1,2,3,4,5}', '#f59e0b', true, 0),
  ('b0000000-0000-4000-8000-0000000000a2', 'f0000000-0000-4000-8000-00000000000a',
   'Noche', '20:00', '00:00', '{1,2,3,4,5,6}', '#6366f1', true, 1),
  ('b0000000-0000-4000-8000-0000000000a3', 'f0000000-0000-4000-8000-00000000000a',
   'Brunch', '11:00', '15:00', '{6}', '#10b981', true, 2),
  ('b0000000-0000-4000-8000-0000000000a4', 'f0000000-0000-4000-8000-00000000000a',
   'Tarde (inactivo)', '17:00', '19:30', '{1,2,3,4,5}', '#94a3b8', false, 3);

-- Turno tenant B (siempre abierto)
INSERT INTO shifts (id, tenant_id, name, start_time, end_time, days_of_week, color, is_active, sort_order) VALUES
  ('b0000000-0000-4000-8000-0000000000b1', 'f0000000-0000-4000-8000-00000000000b',
   'Todo el día', '09:00', '23:00', '{1,2,3,4,5,6,7}', '#6366f1', true, 0);

-- ── Camareros tenant A (uno inactivo) ────────────────────────
INSERT INTO waiters (id, tenant_id, name, is_active) VALUES
  ('90000000-0000-4000-8000-0000000000a1', 'f0000000-0000-4000-8000-00000000000a', 'Lucía Activa', true),
  ('90000000-0000-4000-8000-0000000000a2', 'f0000000-0000-4000-8000-00000000000a', 'Marco Baja', false);

-- ── Reservas ficticias ───────────────────────────────────────
-- Sábado 2027-01-09: solapes 13:00/13:30/14:00, anticipo pendiente,
-- reserva de grupo (solo group_id), cancelada y una 'seated'.
INSERT INTO reservations (
  id, tenant_id, room_id, shift_id, table_id, group_id, reservation_number,
  guest_name, guest_phone, party_size, date, time, duration_minutes,
  status, notes, waiter_id, is_prepayment, payment_status, payment_method
) VALUES
  ('80000000-0000-4000-8000-000000000001', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a1', 'b0000000-0000-4000-8000-0000000000a1',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label = 'M5'),
   NULL, 'QA-1001', 'Familia García', '600111222', 4, '2027-01-09', '13:00', 90,
   'confirmed', 'Solape 13:00-14:30', '90000000-0000-4000-8000-0000000000a1',
   false, 'no_payment_required', 'online'),
  ('80000000-0000-4000-8000-000000000002', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a1', 'b0000000-0000-4000-8000-0000000000a1',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label = 'M6'),
   NULL, 'QA-1002', 'Los Ruiz', NULL, 2, '2027-01-09', '13:30', 60,
   'confirmed', 'Solapa con QA-1001', NULL, false, 'no_payment_required', 'online'),
  ('80000000-0000-4000-8000-000000000003', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a1', 'b0000000-0000-4000-8000-0000000000a1',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label = 'M11'),
   NULL, 'QA-1003', 'Comité Fin de Año', NULL, 6, '2027-01-09', '14:00', 90,
   'confirmed', NULL, '90000000-0000-4000-8000-0000000000a1',
   false, 'no_payment_required', 'online'),
  ('80000000-0000-4000-8000-000000000004', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a2', 'b0000000-0000-4000-8000-0000000000a2',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a2' AND label = 'T5'),
   NULL, 'QA-1004', 'Ana Pérez', NULL, 4, '2027-01-09', '20:00', 120,
   'seated', 'Ocupada en el plano', NULL, false, 'no_payment_required', 'online'),
  ('80000000-0000-4000-8000-000000000005', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a1', 'b0000000-0000-4000-8000-0000000000a2',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label = 'M13'),
   NULL, 'QA-1005', 'Pedro Anticipo', NULL, 8, '2027-01-09', '20:30', 90,
   'pending', 'Anticipo pendiente: no debe bloquear mesa', NULL,
   true, 'pending', 'bizum'),
  ('80000000-0000-4000-8000-000000000006', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a1', 'b0000000-0000-4000-8000-0000000000a2',
   NULL, 'c0000000-0000-4000-8000-0000000000a1', 'QA-1006', 'Boda Íñigo', NULL, 12,
   '2027-01-09', '20:00', 150, 'confirmed', 'Reserva de grupo (M5-M8)', NULL,
   false, 'no_payment_required', 'online'),
  ('80000000-0000-4000-8000-000000000007', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a2', 'b0000000-0000-4000-8000-0000000000a1',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a2' AND label = 'T2'),
   NULL, 'QA-1007', 'Cancelada QA', NULL, 2, '2027-01-09', '13:00', 90,
   'cancelled', 'No debe bloquear T2', NULL, false, 'no_payment_required', 'online'),
  -- Hoy (2026-12-29, martes): la vista por defecto no está vacía.
  ('80000000-0000-4000-8000-000000000008', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a1', 'b0000000-0000-4000-8000-0000000000a1',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label = 'M7'),
   NULL, 'QA-1008', 'Mesa de Hoy', NULL, 2, '2026-12-29', '13:00', 90,
   'confirmed', NULL, NULL, false, 'no_payment_required', 'online'),
  ('80000000-0000-4000-8000-000000000009', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a2', 'b0000000-0000-4000-8000-0000000000a2',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a2' AND label = 'T3'),
   NULL, 'QA-1009', 'Cena de Hoy', NULL, 2, '2026-12-29', '21:00', 90,
   'confirmed', NULL, NULL, false, 'no_payment_required', 'online'),
  -- Viernes 2027-01-08 para enriquecer la vista semanal.
  ('80000000-0000-4000-8000-000000000010', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a1', 'b0000000-0000-4000-8000-0000000000a2',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label = 'M9'),
   NULL, 'QA-1010', 'Viernes QA', NULL, 4, '2027-01-08', '21:00', 90,
   'confirmed', NULL, NULL, false, 'no_payment_required', 'online'),
  -- Reserva asignada al camarero inactivo (Marco Baja): la Agenda Android
  -- debe mostrar "Camarero: Marco Baja (inactivo)" (issue #27, P3).
  ('80000000-0000-4000-8000-000000000011', 'f0000000-0000-4000-8000-00000000000a',
   'e0000000-0000-4000-8000-0000000000a1', 'b0000000-0000-4000-8000-0000000000a1',
   (SELECT id FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000a1' AND label = 'M2'),
   NULL, 'QA-1011', 'Camarero Inactivo QA', NULL, 2, '2027-01-08', '13:00', 90,
   'confirmed', 'Asignada a un camarero dado de baja', '90000000-0000-4000-8000-0000000000a2',
   false, 'no_payment_required', 'online');

-- Reserva tenant B (no debe aparecer jamás en el tenant A).
INSERT INTO reservations (
  tenant_id, room_id, shift_id, table_id, reservation_number,
  guest_name, party_size, date, time, duration_minutes, status
)
SELECT 'f0000000-0000-4000-8000-00000000000b',
       'e0000000-0000-4000-8000-0000000000b1',
       'b0000000-0000-4000-8000-0000000000b1',
       id, 'QB-2001', 'Cliente Barra', 2, '2027-01-09', '19:00', 60, 'confirmed'
FROM tables WHERE room_id = 'e0000000-0000-4000-8000-0000000000b1' LIMIT 1;
