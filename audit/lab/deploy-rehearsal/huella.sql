-- Huella del ensayo de despliegue: la de supabase/tests/security_fingerprint.sql más
-- ACL de esquemas, triggers y el historial de migraciones. Una línea por componente.
\i supabase/tests/security_fingerprint.sql
SELECT 'schema_acl', md5(string_agg(n.nspname || '=' || coalesce(n.nspacl::text, '-'), ',' ORDER BY n.nspname)), count(*)
FROM pg_namespace n WHERE n.nspname IN ('public', 'app_private', 'storage');
SELECT 'triggers', md5(string_agg(c.relname || '.' || t.tgname || '|' || pg_get_triggerdef(t.oid), ',' ORDER BY c.relname, t.tgname)), count(*)
FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid WHERE c.relnamespace = 'public'::regnamespace AND NOT t.tgisinternal;
SELECT 'history', md5(string_agg(version, ',' ORDER BY version)), count(*) FROM supabase_migrations.schema_migrations;
