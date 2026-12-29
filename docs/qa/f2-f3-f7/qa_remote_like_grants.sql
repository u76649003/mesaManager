-- SOLO QA LOCAL (no está en el repo): reproduce los grants clásicos de Supabase
-- que tiene el remoto (auto-exposición antigua) para que las migraciones
-- posteriores (revoke_tables_write, hardening) se apliquen sobre la misma ACL.
GRANT ALL ON ALL TABLES IN SCHEMA public TO anon, authenticated, service_role;
GRANT ALL ON ALL SEQUENCES IN SCHEMA public TO anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON TABLES TO anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON SEQUENCES TO anon, authenticated, service_role;
