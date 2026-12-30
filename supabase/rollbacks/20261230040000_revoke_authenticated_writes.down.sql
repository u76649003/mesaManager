-- Reversión de 20261230040000_revoke_authenticated_writes.sql (solo en emergencia).
-- Devuelve a authenticated exactamente los privilegios que la migración retiró, según la
-- instantánea: de tabla, por columna y por defecto, y el SELECT de tenants de authenticated y
-- anon tal como estaba (vuelve a exponer las columnas secretas a quien las tuviera antes).
-- Reabre la escritura directa clásica.
-- Idempotente: si no hay instantánea no hace nada; la instantánea queda como *_reverted.
--
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261230040000';

DO $revert$
DECLARE
  g record;
BEGIN
  IF to_regclass('app_private.authenticated_writes_20261230_snapshot') IS NULL THEN
    RAISE NOTICE 'Sin instantánea de 20261230040000: nada que revertir';
    RETURN;
  END IF;

  -- tenants: fuera el SELECT por columnas que dejó la puerta; lo de antes sale de la instantánea.
  IF EXISTS (SELECT FROM app_private.authenticated_writes_20261230_snapshot WHERE kind = 'done') THEN
    REVOKE SELECT ON public.tenants FROM authenticated, anon;
  END IF;

  FOR g IN SELECT grantee, obj, string_agg(privilege, ', ' ORDER BY privilege) AS privs
           FROM app_private.authenticated_writes_20261230_snapshot
           WHERE kind = 'table' AND to_regclass(obj) IS NOT NULL GROUP BY grantee, obj
  LOOP
    EXECUTE format('GRANT %s ON %s TO %I', g.privs, g.obj, g.grantee);
  END LOOP;

  FOR g IN SELECT s.grantee, s.obj, s.privilege, string_agg(quote_ident(s.col), ', ' ORDER BY s.col) AS cols
           FROM app_private.authenticated_writes_20261230_snapshot AS s
           WHERE s.kind = 'column' AND to_regclass(s.obj) IS NOT NULL
             AND EXISTS (SELECT FROM pg_attribute AS a WHERE a.attrelid = to_regclass(s.obj)
                         AND a.attname = s.col AND NOT a.attisdropped)
           GROUP BY s.grantee, s.obj, s.privilege
  LOOP
    EXECUTE format('GRANT %s (%s) ON %s TO %I', g.privilege, g.cols, g.obj, g.grantee);
  END LOOP;

  FOR g IN SELECT obj, string_agg(privilege, ', ' ORDER BY privilege) AS privs
           FROM app_private.authenticated_writes_20261230_snapshot
           WHERE kind = 'default' GROUP BY obj
  LOOP
    EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE %s IN SCHEMA public GRANT %s ON TABLES TO authenticated',
                   g.obj, g.privs);
  END LOOP;

  DROP TABLE IF EXISTS app_private.authenticated_writes_20261230_snapshot_reverted;
  ALTER TABLE app_private.authenticated_writes_20261230_snapshot RENAME TO authenticated_writes_20261230_snapshot_reverted;
END
$revert$;

NOTIFY pgrst, 'reload schema';
