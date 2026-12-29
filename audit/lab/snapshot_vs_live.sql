-- Diferencias entre la instantánea de la migración y el estado vivo (privilegios efectivos de anon/authenticated/service_role/PUBLIC).
WITH snap_rel AS (
  SELECT s.ident AS obj, a.grantee, a.privilege_type FROM app_private.hardening_20261229_snapshot_reverted s,
    aclexplode(coalesce(ARRAY(SELECT jsonb_array_elements_text(CASE WHEN jsonb_typeof(s.payload->'acl')='array' THEN s.payload->'acl' ELSE '[]' END))::aclitem[], '{}')) a WHERE s.kind='rel'
), live_rel AS (
  SELECT c.oid::regclass::text, a.grantee, a.privilege_type FROM pg_class c, aclexplode(c.relacl) a
  WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('r','p','v','m','S','f')
), snap_fn AS (
  SELECT s.ident, a.grantee, a.privilege_type FROM app_private.hardening_20261229_snapshot_reverted s, pg_proc p,
    aclexplode(CASE WHEN jsonb_typeof(s.payload->'acl')='array' THEN ARRAY(SELECT jsonb_array_elements_text(s.payload->'acl'))::aclitem[] ELSE acldefault('f', p.proowner) END) a
  WHERE s.kind='func' AND p.oid = to_regprocedure(s.ident)
), live_fn AS (
  SELECT p.oid::regprocedure::text, a.grantee, a.privilege_type FROM pg_proc p, aclexplode(coalesce(p.proacl, acldefault('f', p.proowner))) a
  WHERE p.pronamespace='public'::regnamespace AND p.prokind='f'
), roles AS (SELECT unnest(ARRAY[0, 'anon'::regrole::oid, 'authenticated'::regrole::oid, 'service_role'::regrole::oid]) g),
d AS (
  (SELECT 'rel-solo-snapshot' k, * FROM snap_rel WHERE grantee IN (SELECT g FROM roles) EXCEPT SELECT 'rel-solo-snapshot', * FROM live_rel)
  UNION ALL (SELECT 'rel-solo-vivo', * FROM live_rel WHERE grantee IN (SELECT g FROM roles) EXCEPT SELECT 'rel-solo-vivo', * FROM snap_rel)
  UNION ALL (SELECT 'fn-solo-snapshot', * FROM snap_fn WHERE grantee IN (SELECT g FROM roles) EXCEPT SELECT 'fn-solo-snapshot', * FROM live_fn)
  UNION ALL (SELECT 'fn-solo-vivo', * FROM live_fn WHERE grantee IN (SELECT g FROM roles) EXCEPT SELECT 'fn-solo-vivo', * FROM snap_fn)
)
SELECT 'diferencias_acl_vs_instantanea', count(*) FROM d
UNION ALL
SELECT 'diferencias_politicas_vs_instantanea', count(*) FROM (
  (SELECT s.payload->>'schemaname', s.payload->>'tablename', s.payload->>'policyname', s.payload->>'cmd', s.payload->>'qual', s.payload->>'with_check'
   FROM app_private.hardening_20261229_snapshot_reverted s WHERE s.kind='policy'
   EXCEPT SELECT schemaname, tablename, policyname, cmd, qual, with_check FROM pg_policies)
  UNION ALL
  (SELECT schemaname, tablename, policyname, cmd, qual, with_check FROM pg_policies
   WHERE (schemaname='public' AND tablename IN ('tenants','user_profiles','reservations','tables','table_group_members'))
      OR (schemaname='storage' AND tablename='objects' AND policyname LIKE '%room-backgrounds')
   EXCEPT SELECT s.payload->>'schemaname', s.payload->>'tablename', s.payload->>'policyname', s.payload->>'cmd', s.payload->>'qual', s.payload->>'with_check'
   FROM app_private.hardening_20261229_snapshot_reverted s WHERE s.kind='policy')) x
UNION ALL
SELECT 'current_tenant_id_igual_a_instantanea', (pg_get_functiondef('public.current_tenant_id()'::regprocedure) =
  (SELECT payload->>'def' FROM app_private.hardening_20261229_snapshot_reverted WHERE kind='funcdef'))::int;
