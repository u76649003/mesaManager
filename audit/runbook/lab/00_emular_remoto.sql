-- Emula el esquema remoto descrito por el Líder Técnico (msg_b86e46913f3d) sobre una
-- base con las migraciones de origin/main hasta 20261211000000, sin 20260831000000.
-- SUPUESTOS (sin inventario autorizado del remoto; revisar con él antes de la ventana):
--   * waiters.assigned_tables: text NOT NULL DEFAULT '' (tipo «text NOT NULL» según
--     fichas 31/33; el DEFAULT es un supuesto para que las altas sin el campo no fallen).
--   * Privilegios por defecto clásicos de Supabase para postgres en public.
\set ON_ERROR_STOP 1
ALTER TABLE public.waiters ADD COLUMN IF NOT EXISTS assigned_tables text NOT NULL DEFAULT '';

-- Grants clásicos del remoto: arwdDxtm en todas las tablas y rwU en la secuencia.
GRANT ALL ON ALL TABLES IN SCHEMA public TO anon, authenticated, service_role;
GRANT SELECT, UPDATE, USAGE ON SEQUENCE public.reservation_number_seq TO anon, authenticated, service_role;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON TABLES TO anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON SEQUENCES TO anon, authenticated, service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT EXECUTE ON FUNCTIONS TO anon, authenticated, service_role;

-- Historial remoto: solo 8 versiones (01-07 y la entrada sin SQL 20261215121301).
CREATE SCHEMA IF NOT EXISTS supabase_migrations;
CREATE TABLE IF NOT EXISTS supabase_migrations.schema_migrations (version text PRIMARY KEY, statements text[], name text);
INSERT INTO supabase_migrations.schema_migrations(version, name) VALUES
  ('20260630000000','init'), ('20260630000001','fix_tenant_insert_policy'), ('20260630000002','fix_rls_bootstrap'),
  ('20260701000001','storage_room_backgrounds'), ('20260708000000','add_waiters'),
  ('20260708120000','fix_reservation_number_trigger'), ('20260710100000','add_grace_period'),
  ('20261215121301','add_waiter_assigned_tables')
ON CONFLICT DO NOTHING;
NOTIFY pgrst, 'reload schema';
