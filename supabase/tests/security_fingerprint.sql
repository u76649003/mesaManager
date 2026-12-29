-- Huella de seguridad para comparar estados antes y después de aplicar o
-- revertir 20261229000000_tenant_isolation_hardening.
-- psql -X -At -f supabase/tests/security_fingerprint.sql
-- Privilegios efectivos sin grantor: un GRANT repetido por otro rol no cambia la huella.
WITH rel AS (
  SELECT c.oid::regclass::text AS obj, a.grantee, a.privilege_type
  FROM pg_class c, aclexplode(c.relacl) a
  WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r','p','v','m','S','f')
), fn AS (
  SELECT p.oid::regprocedure::text AS obj, a.grantee, a.privilege_type
  FROM pg_proc p, aclexplode(coalesce(p.proacl, acldefault('f', p.proowner))) a
  WHERE p.pronamespace = 'public'::regnamespace
), dflt AS (
  SELECT d.defaclrole::regrole::text || ':' || d.defaclobjtype::text AS obj, a.grantee, a.privilege_type
  FROM pg_default_acl d, aclexplode(d.defaclacl) a
  WHERE d.defaclnamespace = 'public'::regnamespace
), acl AS (
  SELECT 'rel' k, * FROM rel UNION ALL SELECT 'fn', * FROM fn UNION ALL SELECT 'def', * FROM dflt
)
SELECT 'acl', md5(string_agg(DISTINCT k || '|' || obj || '|' ||
         CASE WHEN grantee = 0 THEN 'PUBLIC' ELSE grantee::regrole::text END || '|' || privilege_type, ',')),
       count(DISTINCT k || obj || grantee || privilege_type)
FROM acl
UNION ALL
SELECT 'policies', md5(string_agg(schemaname || '.' || tablename || '.' || policyname || '|' || permissive || '|' ||
         roles::text || '|' || cmd || '|' || coalesce(qual, '') || '|' || coalesce(with_check, ''), ',' ORDER BY schemaname, tablename, policyname)),
       count(*)
FROM pg_policies WHERE schemaname IN ('public', 'storage')
UNION ALL
SELECT 'functions', md5(string_agg(p.oid::regprocedure::text || '|' || md5(pg_get_functiondef(p.oid)), ',' ORDER BY p.oid::regprocedure::text)),
       count(*)
FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace AND p.prokind = 'f'
UNION ALL
SELECT 'columns', md5(string_agg(table_name || '.' || column_name || ':' || data_type, ',' ORDER BY table_name, column_name)), count(*)
FROM information_schema.columns WHERE table_schema = 'public'
UNION ALL
SELECT 'rows', md5(string_agg(t || '=' || n, ',' ORDER BY t)), sum(n)
FROM (SELECT 'reservations' t, count(*) n FROM public.reservations
      UNION ALL SELECT 'tenants', count(*) FROM public.tenants
      UNION ALL SELECT 'user_profiles', count(*) FROM public.user_profiles) r;
