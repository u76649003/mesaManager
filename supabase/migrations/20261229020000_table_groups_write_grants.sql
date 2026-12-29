-- P0 #25 (seguimiento de QA #28 / PR #31): unir mesas falla con 403 (42501)
-- en una base construida solo con las migraciones del repo.
--
-- Causa: ninguna migración concede escritura en table_groups ni en
-- table_group_members a authenticated (20261216100000 solo concede SELECT y el
-- proyecto no expone tablas nuevas automáticamente). Las políticas RLS de
-- escritura existen (groups_all, group_members_insert endurecida en
-- 20261229000000), pero PostgREST corta antes por falta de privilegio. En el
-- remoto funciona por los grants clásicos de Supabase.
--
-- Privilegios mínimos según los flujos reales:
--   table_groups         INSERT  web  src/stores/useFloorStore.ts mergeTables
--                                Android GroupRepository (PR #31)
--                        DELETE  web  src/stores/useFloorStore.ts splitGroup y
--                                deshacer en Android si fallan los miembros
--   table_group_members  INSERT  web  mergeTables; Android (PR #31)
-- SELECT ya está concedido (20261216100000). No se concede UPDATE (ningún
-- flujo lo usa) ni DELETE en table_group_members (los miembros se borran en
-- cascada al borrar el grupo; la acción de la FK no exige privilegio al
-- llamante). Nunca a anon. El RLS sigue decidiendo qué filas.
--
-- Idempotente. Guarda qué privilegios faltaban antes para que la reversión
-- (supabase/rollbacks/20261229020000_table_groups_write_grants.down.sql)
-- revoque solo esos y deje la ACL exactamente como estaba (en el remoto, donde
-- ya existen, la reversión no quita nada).

CREATE SCHEMA IF NOT EXISTS app_private;
REVOKE ALL ON SCHEMA app_private FROM PUBLIC, anon;

CREATE TABLE IF NOT EXISTS app_private.group_grants_20261229_snapshot (
  tbl       regclass NOT NULL,
  privilege text     NOT NULL,
  had_before boolean NOT NULL,
  taken_at  timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tbl, privilege)
);
REVOKE ALL ON app_private.group_grants_20261229_snapshot FROM PUBLIC, anon, authenticated;

DO $grants$
DECLARE
  g record;
BEGIN
  FOR g IN
    SELECT * FROM (VALUES
      ('public.table_groups'::regclass, 'INSERT'),
      ('public.table_groups'::regclass, 'DELETE'),
      ('public.table_group_members'::regclass, 'INSERT')
    ) AS v(tbl, privilege)
  LOOP
    -- Solo el primer aplicado registra el estado previo.
    INSERT INTO app_private.group_grants_20261229_snapshot(tbl, privilege, had_before)
    VALUES (g.tbl, g.privilege,
            EXISTS (SELECT FROM pg_class c, aclexplode(c.relacl) a
                    WHERE c.oid = g.tbl
                      AND a.grantee = 'authenticated'::regrole
                      AND a.privilege_type = g.privilege))
    ON CONFLICT DO NOTHING;

    EXECUTE format('GRANT %s ON %s TO authenticated', g.privilege, g.tbl);
  END LOOP;
END
$grants$;

NOTIFY pgrst, 'reload schema';
