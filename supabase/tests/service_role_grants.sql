-- P0 #25 · service_role con privilegios explícitos en public (issue #36).
-- Ejecutar con: psql -X -v ON_ERROR_STOP=1 -f supabase/tests/service_role_grants.sql
-- contra una base local desechable construida solo con las migraciones del repo.
-- Modo informe (lista los FAIL sin abortar): -v report=on.
-- Antes de 20261229030000 fallan S1–S14 con 42501; después pasan todas.
-- Todo ocurre en una transacción que se revierte; solo datos ficticios.
\if :{?report}
  SET p025.report = :'report';
\endif
BEGIN;

CREATE FUNCTION pg_temp.as_role(p_role text, p_uid uuid, p_sql text)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE v text;
BEGIN
  PERFORM set_config('request.jwt.claim.sub', COALESCE(p_uid::text, ''), true);
  PERFORM set_config('request.jwt.claims',
    json_build_object('sub', p_uid, 'role', p_role)::text, true);
  EXECUTE format('SET LOCAL ROLE %I', p_role);
  EXECUTE p_sql INTO v;
  RESET ROLE;
  RETURN COALESCE(v, 'ok');
EXCEPTION WHEN OTHERS THEN
  RETURN SQLSTATE || ' ' || SQLERRM;
END $$;

CREATE FUNCTION pg_temp.check_that(p_label text, p_got text, p_pattern text)
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  IF p_got IS NULL OR p_got !~ p_pattern THEN
    IF current_setting('p025.report', true) = 'on' THEN
      RAISE NOTICE 'FAIL %  -> got [%] expected /%/', p_label, left(coalesce(p_got, 'NULL'), 90), p_pattern;
      RETURN;
    END IF;
    RAISE EXCEPTION 'FAIL %: got [%] expected /%/', p_label, p_got, p_pattern;
  END IF;
  RAISE NOTICE 'PASS %  -> %', p_label, left(p_got, 90);
END $$;

-- Datos ficticios: restaurante B ya existe; A lo da de alta el «registro».
CREATE TEMP TABLE fx (k text PRIMARY KEY, v uuid);
GRANT SELECT ON fx TO authenticated, anon, service_role;
INSERT INTO fx SELECT k, gen_random_uuid() FROM unnest(ARRAY[
  'owner_a','owner_b','tb','room_b','desk_b','res_b']) k;

DO $fx$
DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
BEGIN
  INSERT INTO auth.users(id) SELECT (f->>k)::uuid FROM unnest(ARRAY['owner_a','owner_b']) k;
  INSERT INTO tenants(id, name, slug, stripe_customer_id) VALUES
    ((f->>'tb')::uuid, 'Ficticio B', 'sr-ficticio-b-' || left(f->>'tb', 8), 'cus_ficticio_b');
  INSERT INTO user_profiles(id, tenant_id, role, full_name) VALUES ((f->>'owner_b')::uuid, (f->>'tb')::uuid, 'owner', 'Owner B');
  INSERT INTO rooms(id, tenant_id, name) VALUES ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B');
  INSERT INTO tables(id, room_id, label) VALUES ((f->>'desk_b')::uuid, (f->>'room_b')::uuid, 'B1');
  INSERT INTO reservations(id, tenant_id, room_id, table_id, guest_name, party_size, date, time,
                           is_prepayment, prepayment_amount, payment_status, payment_method, status)
    VALUES ((f->>'res_b')::uuid, (f->>'tb')::uuid, (f->>'room_b')::uuid, (f->>'desk_b')::uuid,
            'Cliente B ficticio', 2, '2030-06-14', '20:00', true, 20, 'pending', 'card', 'pending');
END $fx$;

DO $t$
DECLARE
  f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx);
  oa uuid := (f->>'owner_a')::uuid; ob uuid := (f->>'owner_b')::uuid;
  ta text;
  got text;
BEGIN
  -- Registro de restaurante (src/app/actions/auth.ts:64-150) con el cliente admin.
  ta := pg_temp.as_role('service_role', NULL,
    $q$INSERT INTO public.tenants(name, slug, timezone, subscription_plan, subscription_status)
       VALUES ('Ficticio A', 'sr-ficticio-a-' || left(gen_random_uuid()::text, 8), 'Europe/Madrid', 'trial', 'active') RETURNING id::text$q$);
  PERFORM pg_temp.check_that('S1 registro: crea el restaurante', ta, '^[0-9a-f-]{36}$');
  IF ta !~ '^[0-9a-f-]{36}$' THEN
    -- Sin el privilegio el resto del registro no puede seguir; se crea como dueño
    -- para que las demás comprobaciones midan su propio privilegio.
    INSERT INTO tenants(name, slug) VALUES ('Ficticio A', 'sr-ficticio-a-' || left(gen_random_uuid()::text, 8)) RETURNING id::text INTO ta;
  END IF;
  PERFORM pg_temp.check_that('S2 registro: perfil owner',
    pg_temp.as_role('service_role', NULL, format(
      $q$INSERT INTO public.user_profiles(id, tenant_id, role, full_name, is_active) VALUES (%L, %L, 'owner', 'Owner A', true) RETURNING 'ok'$q$, oa, ta)), '^ok$');
  PERFORM pg_temp.check_that('S3 registro: sala, tipos, mesas y turnos',
    pg_temp.as_role('service_role', NULL, format($q$
      WITH r AS (INSERT INTO public.rooms(tenant_id, name, canvas_width, canvas_height, is_active, sort_order)
                 VALUES (%1$L, 'Salón Principal', 1200, 800, true, 1) RETURNING id),
           tt AS (INSERT INTO public.table_types(tenant_id, name, shape, capacity, width, height)
                  VALUES (%1$L, 'Cuadrada 4', 'square', 4, 85, 85), (%1$L, 'Redonda 2', 'circle', 2, 70, 70) RETURNING id),
           d AS (INSERT INTO public.tables(room_id, table_type_id, label, position_x, position_y, status)
                 SELECT r.id, (SELECT min(id::text)::uuid FROM tt), 'M' || g, 80 * g, 80, 'available' FROM r, generate_series(1, 2) g RETURNING id),
           s AS (INSERT INTO public.shifts(tenant_id, name, start_time, end_time, days_of_week, is_active, sort_order)
                 VALUES (%1$L, 'Mediodía', '13:00', '16:30', '{1,2,3,4,5,6,7}', true, 1), (%1$L, 'Noche', '20:00', '00:00', '{1,2,3,4,5,6,7}', true, 2) RETURNING id)
      SELECT (SELECT count(*) FROM r) || '/' || (SELECT count(*) FROM tt) || '/' || (SELECT count(*) FROM d) || '/' || (SELECT count(*) FROM s)$q$, ta)),
    '^1/2/2/2$');
  PERFORM pg_temp.check_that('S4 registro: limpieza del restaurante si falla el perfil (delete)',
    pg_temp.as_role('service_role', NULL,
      $q$WITH d AS (DELETE FROM public.tenants WHERE slug = 'sr-no-existe' RETURNING 1) SELECT count(*)::text FROM d$q$), '^0$');

  -- Pagos (src/app/actions/payments.ts:8/22/87/123).
  PERFORM pg_temp.check_that('S5 pago: lee la reserva con su restaurante',
    pg_temp.as_role('service_role', NULL, format(
      $q$SELECT r.reservation_number::text || ' ' || t.name FROM public.reservations r JOIN public.tenants t ON t.id = r.tenant_id
         WHERE r.id = %L AND r.is_prepayment$q$, f->>'res_b')), '^RES-[0-9-]+ Ficticio B$');
  PERFORM pg_temp.check_that('S6 pago: marca la reserva como pagada (claim)',
    pg_temp.as_role('service_role', NULL, format(
      $q$WITH u AS (UPDATE public.reservations SET payment_status = 'paid', status = 'confirmed', updated_at = now()
                    WHERE id = %L AND tenant_id = %L AND status = 'pending' AND payment_status = 'pending' RETURNING 1)
         SELECT count(*)::text FROM u$q$, f->>'res_b', f->>'tb')), '^1$');

  -- Webhook de Stripe (route.ts:36) por stripe_customer_id y billing (actions.ts:97) por id.
  PERFORM pg_temp.check_that('S7 webhook: actualiza la suscripción solo de B',
    pg_temp.as_role('service_role', NULL,
      $q$WITH u AS (UPDATE public.tenants SET subscription_plan = 'pro', subscription_status = 'active',
                    subscription_ends_at = now() + interval '30 days', stripe_subscription_id = 'sub_ficticio'
                    WHERE stripe_customer_id = 'cus_ficticio_b' RETURNING 1)
         SELECT count(*)::text FROM u$q$), '^1$');
  PERFORM pg_temp.check_that('S8 billing: guarda stripe_customer_id de A',
    pg_temp.as_role('service_role', NULL, format(
      $q$WITH u AS (UPDATE public.tenants SET stripe_customer_id = 'cus_ficticio_a' WHERE id = %L RETURNING 1) SELECT count(*)::text FROM u$q$, ta)), '^1$');
  PERFORM pg_temp.check_that('S9 el webhook no tocó el restaurante A',
    (SELECT subscription_plan FROM tenants WHERE id = ta::uuid), '^trial$');

  -- Privilegios efectivos de service_role.
  PERFORM pg_temp.check_that('S10 service_role con SELECT/INSERT/UPDATE/DELETE en todas las tablas de public',
    (SELECT count(*)::text FROM pg_class c, unnest(ARRAY['SELECT','INSERT','UPDATE','DELETE']) p
      WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r','p') AND NOT has_table_privilege('service_role', c.oid, p)), '^0$');
  PERFORM pg_temp.check_that('S11 service_role con nextval en todas las secuencias',
    (SELECT count(*)::text FROM pg_class c
      WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'S'
        AND NOT (has_sequence_privilege('service_role', c.oid, 'USAGE') AND has_sequence_privilege('service_role', c.oid, 'SELECT'))), '^0$');
  PERFORM pg_temp.check_that('S12 service_role obtiene número de reserva',
    pg_temp.as_role('service_role', NULL, $q$SELECT (nextval('public.reservation_number_seq') > 0)::text$q$), '^true$');
  PERFORM pg_temp.check_that('S13 tablas futuras de public nacen con DML para service_role',
    (SELECT count(*)::text FROM pg_default_acl d, aclexplode(d.defaclacl) a
      WHERE d.defaclnamespace = 'public'::regnamespace AND d.defaclrole = current_user::regrole
        AND d.defaclobjtype = 'r' AND a.grantee = 'service_role'::regrole
        AND a.privilege_type IN ('SELECT','INSERT','UPDATE','DELETE')), '^4$');
  PERFORM pg_temp.check_that('S14 secuencias futuras de public nacen con USAGE/SELECT para service_role',
    (SELECT count(*)::text FROM pg_default_acl d, aclexplode(d.defaclacl) a
      WHERE d.defaclnamespace = 'public'::regnamespace AND d.defaclrole = current_user::regrole
        AND d.defaclobjtype = 'S' AND a.grantee = 'service_role'::regrole
        AND a.privilege_type IN ('USAGE','SELECT')), '^2$');

  -- anon y authenticated no ganan nada.
  PERFORM pg_temp.check_that('S15 anon sigue sin privilegios en tablas y secuencias de public',
    (SELECT count(*)::text FROM pg_class c, unnest(ARRAY['SELECT','INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) p
      WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r','p') AND has_table_privilege('anon', c.oid, p))
    || '/' ||
    (SELECT count(*)::text FROM pg_class c WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'S'
       AND (has_sequence_privilege('anon', c.oid, 'USAGE') OR has_sequence_privilege('anon', c.oid, 'UPDATE'))), '^0/0$');
  PERFORM pg_temp.check_that('S16 authenticated: solo las escrituras de #35, sin TRUNCATE/REFERENCES/TRIGGER',
    (SELECT coalesce(string_agg(c.relname || ':' || p, ',' ORDER BY c.relname, p), '')
      FROM pg_class c, unnest(ARRAY['INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) p
      WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r','p') AND has_table_privilege('authenticated', c.oid, p)),
    '^table_group_members:INSERT,table_groups:DELETE,table_groups:INSERT$');
  PERFORM pg_temp.check_that('S17 authenticated sin setval (G04b de #30)',
    pg_temp.as_role('authenticated', oa, $q$SELECT setval('public.reservation_number_seq', 1)::text$q$), '^42501');
  PERFORM pg_temp.check_that('S18 owner A sigue sin ver el restaurante B',
    pg_temp.as_role('authenticated', oa, format($q$SELECT count(*)::text FROM public.reservations WHERE tenant_id = %L$q$, f->>'tb')), '^0$');
  PERFORM pg_temp.check_that('S19 owner A sigue sin escribir en tenants',
    pg_temp.as_role('authenticated', oa, format($q$UPDATE public.tenants SET subscription_plan = 'pro' WHERE id = %L RETURNING 'x'$q$, f->>'tb')), '^42501');
  PERFORM pg_temp.check_that('S20 el plan de B no lo cambió A',
    (SELECT subscription_plan FROM tenants WHERE id = (f->>'tb')::uuid), '^pro$');
END $t$;

ROLLBACK;
\echo 'service_role_grants: OK'
