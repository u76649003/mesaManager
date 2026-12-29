-- Emula los privilegios por defecto observados en Supabase CLI 2.108 sin
-- exposición automática de tablas: anon/authenticated reciben solo
-- TRUNCATE/REFERENCES/TRIGGER/MAINTAIN en tablas nuevas y UPDATE en secuencias,
-- nunca SELECT/INSERT/UPDATE/DELETE. Solo para el laboratorio local.
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT TRUNCATE, REFERENCES, TRIGGER, MAINTAIN ON TABLES TO anon, authenticated;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT UPDATE ON SEQUENCES TO anon, authenticated;
-- service_role recibe lo mismo (observado en Supabase local: service_role=Dxtm en
-- tablas creadas por las migraciones, sin SELECT/INSERT/UPDATE/DELETE).
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT TRUNCATE, REFERENCES, TRIGGER, MAINTAIN ON TABLES TO service_role;
