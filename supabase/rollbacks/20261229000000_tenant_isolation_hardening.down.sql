-- Reversión de supabase/migrations/20261229000000_tenant_isolation_hardening.sql
--
-- NO está en supabase/migrations: no se aplica sola. Ejecutar a mano, en una
-- transacción, solo con aprobación del Líder Técnico:
--   psql "$DB_URL" -X -v ON_ERROR_STOP=1 -1 -f supabase/rollbacks/20261229000000_tenant_isolation_hardening.down.sql
--
-- Restaura exactamente la instantánea tomada en la primera aplicación:
-- definición de current_tenant_id(), políticas de tenants, user_profiles,
-- reservations, tables, table_group_members y las tres de room-backgrounds,
-- ACL de tablas, secuencias y funciones de public para anon, authenticated,
-- service_role y PUBLIC, y los privilegios por defecto del rol de migraciones.
-- No toca filas de negocio. Reabre las brechas G01–G11: es una vuelta atrás de
-- emergencia, no un estado deseable.
--
-- Tras ejecutarla en un proyecto gestionado por la CLI, borrar también la marca
-- de versión para que un `db push` futuro vuelva a aplicar la migración:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261229000000';

SET LOCAL lock_timeout = '5s';

DO $revert$
DECLARE
  s record;
  e record;
  target text;
  who text;
  obj_kw text;
  roles_sql text;
BEGIN
  IF to_regclass('app_private.hardening_20261229_snapshot') IS NULL
     OR NOT EXISTS (SELECT FROM app_private.hardening_20261229_snapshot) THEN
    RAISE EXCEPTION 'hardening_20261229: no hay instantánea, nada que revertir';
  END IF;

  -- 1. Definiciones de función sustituidas.
  FOR s IN SELECT payload FROM app_private.hardening_20261229_snapshot WHERE kind = 'funcdef' LOOP
    EXECUTE s.payload->>'def';
  END LOOP;

  -- 2. Políticas: solo en las tablas que tocó la migración.
  FOR e IN
    SELECT pol.schemaname, pol.tablename, pol.policyname FROM pg_policies AS pol
    WHERE (pol.schemaname = 'public'
           AND pol.tablename IN ('tenants', 'user_profiles', 'reservations', 'tables', 'table_group_members'))
       OR (pol.schemaname = 'storage' AND pol.tablename = 'objects'
           AND pol.policyname IN ('Public read room-backgrounds', 'Auth upload room-backgrounds',
                                  'Auth update room-backgrounds'))
  LOOP
    EXECUTE format('DROP POLICY %I ON %I.%I', e.policyname, e.schemaname, e.tablename);
  END LOOP;
  FOR s IN SELECT payload FROM app_private.hardening_20261229_snapshot WHERE kind = 'policy' LOOP
    SELECT string_agg(CASE WHEN r = 'public' THEN 'PUBLIC' ELSE quote_ident(r) END, ', ')
      INTO roles_sql FROM jsonb_array_elements_text(s.payload->'roles') AS x(r);
    EXECUTE format('CREATE POLICY %I ON %I.%I AS %s FOR %s TO %s%s%s',
      s.payload->>'policyname', s.payload->>'schemaname', s.payload->>'tablename',
      s.payload->>'permissive', s.payload->>'cmd', roles_sql,
      CASE WHEN s.payload->>'qual' IS NOT NULL THEN ' USING (' || (s.payload->>'qual') || ')' ELSE '' END,
      CASE WHEN s.payload->>'with_check' IS NOT NULL THEN ' WITH CHECK (' || (s.payload->>'with_check') || ')' ELSE '' END);
  END LOOP;

  -- 3. ACL de tablas, vistas y secuencias.
  FOR s IN SELECT ident, payload FROM app_private.hardening_20261229_snapshot WHERE kind = 'rel' LOOP
    CONTINUE WHEN to_regclass(s.ident) IS NULL;
    obj_kw := CASE WHEN s.payload->>'relkind' = 'S' THEN 'SEQUENCE ' ELSE 'TABLE ' END;
    EXECUTE format('REVOKE ALL ON %s%s FROM PUBLIC, anon, authenticated, service_role', obj_kw, s.ident);
    FOR e IN
      SELECT a.grantee, a.privilege_type FROM aclexplode(
        COALESCE(ARRAY(SELECT jsonb_array_elements_text(s.payload->'acl'))::aclitem[], '{}'::aclitem[])) AS a
    LOOP
      who := CASE WHEN e.grantee = 0 THEN 'PUBLIC' ELSE quote_ident(e.grantee::regrole::text) END;
      CONTINUE WHEN who NOT IN ('PUBLIC', 'anon', 'authenticated', 'service_role');
      EXECUTE format('GRANT %s ON %s%s TO %s', e.privilege_type, obj_kw, s.ident, who);
    END LOOP;
  END LOOP;

  -- 4. ACL de funciones (NULL = valor por defecto: EXECUTE para PUBLIC).
  FOR s IN SELECT ident, payload FROM app_private.hardening_20261229_snapshot WHERE kind = 'func' LOOP
    CONTINUE WHEN to_regprocedure(s.ident) IS NULL;
    EXECUTE format('REVOKE ALL ON FUNCTION %s FROM PUBLIC, anon, authenticated, service_role', s.ident);
    IF s.payload->'acl' = 'null'::jsonb THEN
      EXECUTE format('GRANT EXECUTE ON FUNCTION %s TO PUBLIC', s.ident);
      CONTINUE;
    END IF;
    FOR e IN
      SELECT a.grantee FROM aclexplode(ARRAY(SELECT jsonb_array_elements_text(s.payload->'acl'))::aclitem[]) AS a
      WHERE a.privilege_type = 'EXECUTE'
    LOOP
      who := CASE WHEN e.grantee = 0 THEN 'PUBLIC' ELSE quote_ident(e.grantee::regrole::text) END;
      CONTINUE WHEN who NOT IN ('PUBLIC', 'anon', 'authenticated', 'service_role');
      EXECUTE format('GRANT EXECUTE ON FUNCTION %s TO %s', s.ident, who);
    END LOOP;
  END LOOP;

  -- 5. Privilegios por defecto del rol de migraciones en public: primero se
  --    retira todo lo de anon/authenticated (también lo que añadió la migración)
  --    y después se vuelve a conceder exactamente lo de la instantánea.
  ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON TABLES FROM anon, authenticated;
  ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON SEQUENCES FROM anon, authenticated;
  ALTER DEFAULT PRIVILEGES IN SCHEMA public REVOKE ALL ON FUNCTIONS FROM anon, authenticated;
  FOR s IN SELECT payload FROM app_private.hardening_20261229_snapshot WHERE kind = 'defacl' LOOP
    target := CASE s.payload->>'objtype' WHEN 'r' THEN 'TABLES' WHEN 'S' THEN 'SEQUENCES'
                                         WHEN 'f' THEN 'FUNCTIONS' WHEN 'T' THEN 'TYPES' END;
    CONTINUE WHEN target IS NULL;
    FOR e IN
      SELECT a.grantee, a.privilege_type FROM aclexplode(
        ARRAY(SELECT jsonb_array_elements_text(s.payload->'acl'))::aclitem[]) AS a
    LOOP
      who := CASE WHEN e.grantee = 0 THEN 'PUBLIC' ELSE quote_ident(e.grantee::regrole::text) END;
      CONTINUE WHEN who NOT IN ('anon', 'authenticated');
      EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT %s ON %s TO %s',
                     e.privilege_type, target, who);
    END LOOP;
  END LOOP;
END
$revert$;

-- 6. Retirar los objetos propios y archivar la instantánea (una nueva aplicación
--    tomará otra instantánea limpia).
DROP FUNCTION IF EXISTS app_private.enforce_rpc_acl();
DROP FUNCTION IF EXISTS app_private.reservation_refs_ok(uuid, uuid, uuid, uuid, uuid, uuid);
DROP FUNCTION IF EXISTS app_private.table_refs_ok(uuid, uuid);
DROP FUNCTION IF EXISTS app_private.group_member_ok(uuid, uuid);
DROP FUNCTION IF EXISTS app_private.own_profile_unchanged(text, boolean);
DROP TABLE IF EXISTS app_private.hardening_20261229_snapshot_reverted;
ALTER TABLE app_private.hardening_20261229_snapshot RENAME TO hardening_20261229_snapshot_reverted;

NOTIFY pgrst, 'reload schema';
