-- P0 #25 (issue #36, quinta laguna): service_role sin privilegios en public.
--
-- En una base creada solo desde el repo, service_role tiene únicamente
-- TRUNCATE/REFERENCES/TRIGGER/MAINTAIN (privilegios por defecto de Supabase sin
-- exposición automática) y ningún SELECT/INSERT/UPDATE/DELETE. BYPASSRLS omite
-- las políticas, pero no el privilegio de tabla, así que el cliente admin del
-- servidor falla con 42501:
--   registro de restaurante   src/app/actions/auth.ts:64-150
--   pagos y anticipos         src/app/actions/payments.ts:8/22/87/123
--   webhook de Stripe         src/app/api/webhooks/stripe/route.ts:36
--   facturación               src/app/dashboard/billing/actions.ts:97
-- En el remoto funcionan por los grants clásicos.
--
-- Concede solo a service_role (rol de servidor, nunca expuesto a clientes):
--   tablas de public:      SELECT, INSERT, UPDATE, DELETE
--   secuencias de public:  USAGE, SELECT (nextval/currval; sin UPDATE/setval)
--   objetos futuros:       lo mismo, con ALTER DEFAULT PRIVILEGES, como hace
--                          20261229000000 para anon/authenticated.
-- No concede TRUNCATE/REFERENCES/TRIGGER/MAINTAIN ni setval, y no cambia nada
-- de anon ni de authenticated (G04/G04b de #30 siguen cerrados).
--
-- Idempotente. Guarda en app_private.service_role_grants_20261229_snapshot qué
-- privilegios ya existían. La reversión
-- (supabase/rollbacks/20261229030000_service_role_grants.down.sql) revoca solo
-- los que añadió esta migración: en el remoto, donde ya existen, no quita nada.

CREATE SCHEMA IF NOT EXISTS app_private;
REVOKE ALL ON SCHEMA app_private FROM PUBLIC, anon;

CREATE TABLE IF NOT EXISTS app_private.service_role_grants_20261229_snapshot (
  kind       text NOT NULL,   -- 'table' | 'sequence' | 'default:r' | 'default:S'
  obj        text NOT NULL,   -- relación, o rol dueño de los privilegios por defecto
  privilege  text NOT NULL,
  had_before boolean NOT NULL,
  taken_at   timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (kind, obj, privilege)
);
REVOKE ALL ON app_private.service_role_grants_20261229_snapshot FROM PUBLIC, anon, authenticated, service_role;

DO $grants$
DECLARE
  rel record;
  priv text;
  def_had boolean;
BEGIN
  -- Tablas (incluidas las particionadas) y secuencias existentes en public.
  FOR rel IN
    SELECT c.oid, c.oid::regclass::text AS name, c.relkind, c.relacl
    FROM pg_class AS c
    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p', 'S')
    ORDER BY 2
  LOOP
    FOREACH priv IN ARRAY CASE WHEN rel.relkind = 'S' THEN ARRAY['USAGE', 'SELECT']
                               ELSE ARRAY['SELECT', 'INSERT', 'UPDATE', 'DELETE'] END
    LOOP
      INSERT INTO app_private.service_role_grants_20261229_snapshot(kind, obj, privilege, had_before)
      VALUES (CASE WHEN rel.relkind = 'S' THEN 'sequence' ELSE 'table' END, rel.name, priv,
              EXISTS (SELECT FROM aclexplode(rel.relacl) AS a
                      WHERE a.grantee = 'service_role'::regrole AND a.privilege_type = priv))
      ON CONFLICT DO NOTHING;
      EXECUTE format('GRANT %s ON %s %s TO service_role',
                     priv, CASE WHEN rel.relkind = 'S' THEN 'SEQUENCE' ELSE 'TABLE' END, rel.name);
    END LOOP;
  END LOOP;

  -- Privilegios por defecto del rol que ejecuta las migraciones en public.
  FOR priv IN SELECT unnest(ARRAY['SELECT', 'INSERT', 'UPDATE', 'DELETE']) LOOP
    def_had := EXISTS (
      SELECT FROM pg_default_acl AS d, aclexplode(d.defaclacl) AS a
      WHERE d.defaclrole = current_user::regrole AND d.defaclnamespace = 'public'::regnamespace
        AND d.defaclobjtype = 'r' AND a.grantee = 'service_role'::regrole AND a.privilege_type = priv);
    INSERT INTO app_private.service_role_grants_20261229_snapshot(kind, obj, privilege, had_before)
    VALUES ('default:r', current_user, priv, def_had) ON CONFLICT DO NOTHING;
  END LOOP;
  FOR priv IN SELECT unnest(ARRAY['USAGE', 'SELECT']) LOOP
    def_had := EXISTS (
      SELECT FROM pg_default_acl AS d, aclexplode(d.defaclacl) AS a
      WHERE d.defaclrole = current_user::regrole AND d.defaclnamespace = 'public'::regnamespace
        AND d.defaclobjtype = 'S' AND a.grantee = 'service_role'::regrole AND a.privilege_type = priv);
    INSERT INTO app_private.service_role_grants_20261229_snapshot(kind, obj, privilege, had_before)
    VALUES ('default:S', current_user, priv, def_had) ON CONFLICT DO NOTHING;
  END LOOP;
END
$grants$;

ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO service_role;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO service_role;

NOTIFY pgrst, 'reload schema';
