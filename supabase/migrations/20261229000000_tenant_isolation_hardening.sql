-- P0 #25 · Aislamiento entre restaurantes: endurecimiento de RLS, RPC y grants.
--
-- Cierra, sin cambiar contratos de cliente:
--   G01 alta libre de perfiles (cualquiera se hacía owner de otro restaurante)
--   G02 alta libre de tenants (también anónima)
--   G03 un perfil podía cambiar su propio role / is_active
--   G04 TRUNCATE / REFERENCES / TRIGGER / MAINTAIN concedidos a anon y authenticated,
--       y setval sobre secuencias (UPDATE) para anon y authenticated
--   G05 EXECUTE de anon (y PUBLIC) sobre funciones SECURITY DEFINER
--   G07 escrituras directas en reservations con referencias de otro restaurante
--   G08 personal inactivo seguía resolviendo current_tenant_id()
--   G10 miembros de grupo / mesas / tipos de otro restaurante por escritura directa
--   G11 subida anónima al bucket room-backgrounds
--   G23 current_tenant_id() sin search_path fijo
--
-- Fuera de alcance a propósito (ver audit/P0-25-sql-audit.md): lectura de secretos
-- de tenants por personal (requiere mover lecturas de servidor a service_role),
-- status/payment_status enviados por cliente en el alta y validación de referencias
-- dentro de ui_create_reservation (cubierto por PR #21, no se duplica).
--
-- Idempotente: puede ejecutarse varias veces. La primera ejecución guarda una
-- instantánea exacta de ACL, políticas y definiciones en
-- app_private.hardening_20261229_snapshot; la reversión
-- (supabase/rollbacks/20261229000000_tenant_isolation_hardening.down.sql)
-- restaura desde ahí, sea cual sea el estado previo real del proyecto.

CREATE SCHEMA IF NOT EXISTS app_private;
REVOKE ALL ON SCHEMA app_private FROM PUBLIC, anon, authenticated;
-- Las políticas evalúan funciones de app_private como el llamante.
GRANT USAGE ON SCHEMA app_private TO authenticated;

CREATE TABLE IF NOT EXISTS app_private.hardening_20261229_snapshot (
  kind     text        NOT NULL,
  ident    text        NOT NULL,
  payload  jsonb       NOT NULL,
  taken_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (kind, ident)
);
REVOKE ALL ON app_private.hardening_20261229_snapshot FROM PUBLIC, anon, authenticated;

-- 1. Instantánea (solo la primera vez).
DO $snapshot$
BEGIN
  IF EXISTS (SELECT FROM app_private.hardening_20261229_snapshot) THEN
    RETURN;
  END IF;

  INSERT INTO app_private.hardening_20261229_snapshot(kind, ident, payload)
  SELECT 'rel', c.oid::regclass::text,
         jsonb_build_object('relkind', c.relkind, 'acl', c.relacl::text[])
  FROM pg_class c
  WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f');

  INSERT INTO app_private.hardening_20261229_snapshot(kind, ident, payload)
  SELECT 'func', p.oid::regprocedure::text, jsonb_build_object('acl', p.proacl::text[])
  FROM pg_proc p
  WHERE p.pronamespace = 'public'::regnamespace AND p.prokind = 'f';

  INSERT INTO app_private.hardening_20261229_snapshot(kind, ident, payload)
  SELECT 'defacl', d.defaclobjtype::text,
         jsonb_build_object('objtype', d.defaclobjtype::text, 'acl', d.defaclacl::text[])
  FROM pg_default_acl d
  WHERE d.defaclrole = current_user::regrole AND d.defaclnamespace = 'public'::regnamespace;

  INSERT INTO app_private.hardening_20261229_snapshot(kind, ident, payload)
  SELECT 'policy', format('%s.%s.%s', pol.schemaname, pol.tablename, pol.policyname),
         jsonb_build_object('schemaname', pol.schemaname, 'tablename', pol.tablename,
           'policyname', pol.policyname, 'permissive', pol.permissive, 'roles', pol.roles::text[],
           'cmd', pol.cmd, 'qual', pol.qual, 'with_check', pol.with_check)
  FROM pg_policies pol
  WHERE (pol.schemaname = 'public'
         AND pol.tablename IN ('tenants', 'user_profiles', 'reservations', 'tables', 'table_group_members'))
     OR (pol.schemaname = 'storage' AND pol.tablename = 'objects'
         AND pol.policyname IN ('Public read room-backgrounds', 'Auth upload room-backgrounds',
                                'Auth update room-backgrounds'));

  INSERT INTO app_private.hardening_20261229_snapshot(kind, ident, payload)
  SELECT 'funcdef', p.oid::regprocedure::text, jsonb_build_object('def', pg_get_functiondef(p.oid))
  FROM pg_proc p
  WHERE p.oid = 'public.current_tenant_id()'::regprocedure;
END
$snapshot$;

-- 2. Helper de tenant: solo personal activo y search_path fijo (G08, G23).
CREATE OR REPLACE FUNCTION public.current_tenant_id()
RETURNS uuid
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
  SELECT p.tenant_id
  FROM public.user_profiles AS p
  WHERE p.id = auth.uid() AND p.is_active
  LIMIT 1;
$$;

-- 3. Pertenencia de referencias al restaurante (G07, G10). Se ejecuta como el
--    llamante: además de la comparación explícita aplica su propia RLS.
CREATE OR REPLACE FUNCTION app_private.reservation_refs_ok(
  p_tenant uuid, p_room uuid, p_table uuid, p_group uuid, p_shift uuid, p_waiter uuid
) RETURNS boolean
LANGUAGE sql
STABLE
SET search_path = ''
AS $$
  SELECT p_tenant IS NOT NULL
    AND (p_room IS NULL OR EXISTS (
      SELECT FROM public.rooms AS r WHERE r.id = p_room AND r.tenant_id = p_tenant))
    AND (p_table IS NULL OR EXISTS (
      SELECT FROM public.tables AS t JOIN public.rooms AS r ON r.id = t.room_id
      WHERE t.id = p_table AND r.tenant_id = p_tenant))
    AND (p_group IS NULL OR EXISTS (
      SELECT FROM public.table_groups AS g JOIN public.rooms AS r ON r.id = g.room_id
      WHERE g.id = p_group AND r.tenant_id = p_tenant))
    AND (p_shift IS NULL OR EXISTS (
      SELECT FROM public.shifts AS s WHERE s.id = p_shift AND s.tenant_id = p_tenant))
    AND (p_waiter IS NULL OR EXISTS (
      SELECT FROM public.waiters AS w WHERE w.id = p_waiter AND w.tenant_id = p_tenant));
$$;

CREATE OR REPLACE FUNCTION app_private.table_refs_ok(p_room uuid, p_type uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SET search_path = ''
AS $$
  SELECT EXISTS (
      SELECT FROM public.rooms AS r WHERE r.id = p_room AND r.tenant_id = public.current_tenant_id())
    AND (p_type IS NULL OR EXISTS (
      SELECT FROM public.table_types AS tt
      WHERE tt.id = p_type AND tt.tenant_id = public.current_tenant_id()));
$$;

CREATE OR REPLACE FUNCTION app_private.group_member_ok(p_group uuid, p_table uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SET search_path = ''
AS $$
  SELECT EXISTS (
    SELECT FROM public.table_groups AS g
    JOIN public.rooms AS r ON r.id = g.room_id
    JOIN public.tables AS t ON t.id = p_table AND t.room_id = g.room_id
    WHERE g.id = p_group AND r.tenant_id = public.current_tenant_id());
$$;

-- Rol y actividad guardados del propio perfil (lee la fila previa a la escritura).
CREATE OR REPLACE FUNCTION app_private.own_profile_unchanged(p_role text, p_active boolean)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = ''
AS $$
  SELECT EXISTS (
    SELECT FROM public.user_profiles AS p
    WHERE p.id = auth.uid() AND p.role = p_role AND p.is_active IS NOT DISTINCT FROM p_active);
$$;

REVOKE ALL ON FUNCTION app_private.own_profile_unchanged(text, boolean) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION app_private.own_profile_unchanged(text, boolean) TO authenticated;
REVOKE ALL ON FUNCTION app_private.reservation_refs_ok(uuid, uuid, uuid, uuid, uuid, uuid) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION app_private.table_refs_ok(uuid, uuid) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION app_private.group_member_ok(uuid, uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION app_private.reservation_refs_ok(uuid, uuid, uuid, uuid, uuid, uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION app_private.table_refs_ok(uuid, uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION app_private.group_member_ok(uuid, uuid) TO authenticated;

-- 4. Políticas.
-- 4.1 Altas de tenants y perfiles: solo el servidor (service_role omite RLS).
--     El registro web ya usa createAdminClient (src/app/actions/auth.ts).
DROP POLICY IF EXISTS tenant_insert_unrestricted ON public.tenants;
DROP POLICY IF EXISTS tenant_insert_public ON public.tenants;
DROP POLICY IF EXISTS users_insert_unrestricted ON public.user_profiles;
DROP POLICY IF EXISTS users_insert_public ON public.user_profiles;
DROP POLICY IF EXISTS users_insert ON public.user_profiles;

-- 4.2 Un perfil solo puede tocarse a sí mismo y sin cambiar de restaurante.
--     Además se retiran las escrituras directas (punto 5); la política queda como
--     segunda barrera si un grant reaparece.
DROP POLICY IF EXISTS users_update ON public.user_profiles;
DROP POLICY IF EXISTS users_update_restricted ON public.user_profiles;
CREATE POLICY users_update_restricted ON public.user_profiles
  FOR UPDATE
  USING (id = auth.uid() AND tenant_id = public.current_tenant_id())
  WITH CHECK (id = auth.uid() AND tenant_id = public.current_tenant_id()
              AND app_private.own_profile_unchanged(role, is_active));

-- 4.3 Reservas por escritura directa: mismas referencias que el restaurante.
DROP POLICY IF EXISTS reservations_insert ON public.reservations;
CREATE POLICY reservations_insert ON public.reservations
  FOR INSERT
  WITH CHECK (
    tenant_id = public.current_tenant_id()
    AND app_private.reservation_refs_ok(tenant_id, room_id, table_id, group_id, shift_id, waiter_id));

DROP POLICY IF EXISTS reservations_update ON public.reservations;
CREATE POLICY reservations_update ON public.reservations
  FOR UPDATE
  USING (tenant_id = public.current_tenant_id())
  WITH CHECK (
    tenant_id = public.current_tenant_id()
    AND app_private.reservation_refs_ok(tenant_id, room_id, table_id, group_id, shift_id, waiter_id));

-- 4.4 Mesas y miembros de grupo.
DROP POLICY IF EXISTS tables_insert ON public.tables;
CREATE POLICY tables_insert ON public.tables
  FOR INSERT
  WITH CHECK (app_private.table_refs_ok(room_id, table_type_id));

DROP POLICY IF EXISTS group_members_insert ON public.table_group_members;
CREATE POLICY group_members_insert ON public.table_group_members
  FOR INSERT
  WITH CHECK (app_private.group_member_ok(group_id, table_id));

-- 4.5 Storage: subir y sustituir fondos solo con sesión.
DROP POLICY IF EXISTS "Auth upload room-backgrounds" ON storage.objects;
CREATE POLICY "Auth upload room-backgrounds" ON storage.objects
  FOR INSERT TO authenticated
  WITH CHECK (bucket_id = 'room-backgrounds');
DROP POLICY IF EXISTS "Auth update room-backgrounds" ON storage.objects;
CREATE POLICY "Auth update room-backgrounds" ON storage.objects
  FOR UPDATE TO authenticated
  USING (bucket_id = 'room-backgrounds')
  WITH CHECK (bucket_id = 'room-backgrounds');

-- 5. Grants de tablas (G01–G04).
REVOKE TRUNCATE, REFERENCES, TRIGGER ON ALL TABLES IN SCHEMA public FROM anon, authenticated;
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM anon;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM anon;
REVOKE INSERT, DELETE ON public.tenants FROM authenticated;
REVOKE INSERT, UPDATE, DELETE ON public.user_profiles FROM authenticated;

-- Secuencias: authenticated conserva nextval (USAGE) pero pierde setval (UPDATE),
-- que permitía retroceder o saltar reservation_number_seq.
GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO authenticated;
REVOKE UPDATE ON ALL SEQUENCES IN SCHEMA public FROM authenticated;

-- Objetos futuros creados por el rol de migraciones en public. Los valores por
-- defecto de Supabase conceden TRUNCATE/REFERENCES/TRIGGER/MAINTAIN y UPDATE de
-- secuencias a anon y authenticated incluso sin exposición automática.
ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE TRUNCATE, REFERENCES, TRIGGER ON TABLES FROM anon, authenticated;
ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON TABLES FROM anon;
ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON SEQUENCES FROM anon;
ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE UPDATE ON SEQUENCES FROM authenticated;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE ON SEQUENCES TO authenticated;
ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE EXECUTE ON FUNCTIONS FROM anon;

-- MAINTAIN (PostgreSQL 17+) permite LOCK TABLE, VACUUM, REINDEX y CLUSTER.
DO $maintain$
BEGIN
  IF current_setting('server_version_num')::int >= 170000 THEN
    EXECUTE 'REVOKE MAINTAIN ON ALL TABLES IN SCHEMA public FROM anon, authenticated';
    EXECUTE 'ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE MAINTAIN ON TABLES FROM anon, authenticated';
  END IF;
END
$maintain$;

-- 6. RPC SECURITY DEFINER (G05): nunca PUBLIC ni anon. Se conserva el acceso
--    que ya tuvieran authenticated y service_role. Reutilizable por migraciones
--    posteriores (p. ej. tras fusionar PR #21): SELECT app_private.enforce_rpc_acl();
CREATE OR REPLACE FUNCTION app_private.enforce_rpc_acl()
RETURNS integer
LANGUAGE plpgsql
SET search_path = ''
AS $$
DECLARE
  fn regprocedure;
  had_auth boolean;
  had_service boolean;
  n integer := 0;
BEGIN
  FOR fn IN
    SELECT p.oid::regprocedure FROM pg_proc AS p
    WHERE p.pronamespace = 'public'::regnamespace AND p.prosecdef AND p.prokind = 'f'
  LOOP
    had_auth := has_function_privilege('authenticated', fn, 'EXECUTE');
    had_service := has_function_privilege('service_role', fn, 'EXECUTE');
    EXECUTE format('REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC, anon', fn);
    IF had_auth THEN EXECUTE format('GRANT EXECUTE ON FUNCTION %s TO authenticated', fn); END IF;
    IF had_service THEN EXECUTE format('GRANT EXECUTE ON FUNCTION %s TO service_role', fn); END IF;
    n := n + 1;
  END LOOP;
  RETURN n;
END;
$$;
REVOKE ALL ON FUNCTION app_private.enforce_rpc_acl() FROM PUBLIC, anon, authenticated;

-- Las políticas llaman a current_tenant_id() como el llamante.
GRANT EXECUTE ON FUNCTION public.current_tenant_id() TO authenticated;
SELECT app_private.enforce_rpc_acl();

NOTIFY pgrst, 'reload schema';
