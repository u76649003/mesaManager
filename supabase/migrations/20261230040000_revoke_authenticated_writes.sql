-- P0 #25 · §9.4 del runbook (P1): retirar a authenticated las escrituras directas clásicas.
--
-- PUERTA: como 20261216010000_revoke_tables_write, se aplica al final de la ventana y solo
-- con la web y la app Android nuevas desplegadas (escriben por las RPC de 20261230030000).
-- Una web o un Android anteriores dejarían de poder guardar ajustes, personal, plano e
-- importador de layout.
--
-- El remoto tiene los grants clásicos de Supabase: authenticated con INSERT/UPDATE/DELETE en
-- todas las tablas de public (y por defecto en las futuras). Una base creada solo desde el
-- repo no los tiene. Tras esta migración, el remoto queda como esa base:
--   * authenticated conserva SELECT donde lo tenga (lecturas: fuera de alcance);
--   * escrituras directas: solo las que conceden las migraciones, que quedan explícitas aquí:
--       table_groups         INSERT, DELETE   unir/separar mesas (web y Android, #35)
--       table_group_members  INSERT           unir mesas (web y Android, #35)
--   * sin TRUNCATE/REFERENCES/TRIGGER/MAINTAIN (ya lo hacía #30; se repite por si acaso);
--   * los privilegios por defecto de public dejan de dar escritura a authenticated en tablas nuevas;
--   * tenants (H2): authenticated y anon pierden el SELECT de tabla; authenticated conserva solo
--     el SELECT por columnas de 20261230030000 (todas menos smtp_pass, stripe_secret_key,
--     gemini_api_key y tokens de Google). Va en esta puerta y no en 0300 porque la web anterior
--     hace tenants select('*') y dejaría de cargar Ajustes; la nueva lee columnas y booleanos.
--     anon no lee tenants en ningún flujo.
--
-- Idempotente. Guarda en app_private.authenticated_writes_20261230_snapshot qué privilegios
-- existían antes para que la reversión
-- (supabase/rollbacks/20261230040000_revoke_authenticated_writes.down.sql) devuelva solo esos.

CREATE SCHEMA IF NOT EXISTS app_private;
REVOKE ALL ON SCHEMA app_private FROM PUBLIC, anon;

CREATE TABLE IF NOT EXISTS app_private.authenticated_writes_20261230_snapshot (
  kind      text     NOT NULL,  -- 'table', 'column', 'default' (defaults de un rol) o 'done'
  grantee   text     NOT NULL DEFAULT 'authenticated',  -- authenticated o anon
  obj       text     NOT NULL,  -- tabla (public.nombre) o rol dueño de los defaults
  col       text     NOT NULL DEFAULT '',  -- columna (kind = 'column')
  privilege text     NOT NULL,
  taken_at  timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (kind, grantee, obj, col, privilege)
);
REVOKE ALL ON app_private.authenticated_writes_20261230_snapshot FROM PUBLIC, anon, authenticated;

DO $revoke$
DECLARE
  g record;
  privs text[] := ARRAY['INSERT', 'UPDATE', 'DELETE', 'TRUNCATE', 'REFERENCES', 'TRIGGER'];
BEGIN
  IF EXISTS (SELECT FROM pg_catalog.pg_settings WHERE name = 'server_version_num' AND setting::int >= 170000) THEN
    privs := array_append(privs, 'MAINTAIN');
  END IF;

  -- 1. Instantánea de lo que se va a retirar, solo en la primera aplicación (fila 'done'):
  --    al repetir, el estado ya es el de la puerta y no debe entrar en la instantánea.
  IF NOT EXISTS (SELECT FROM app_private.authenticated_writes_20261230_snapshot WHERE kind = 'done') THEN
    -- Privilegios de tabla de authenticated, salvo los de #35.
    INSERT INTO app_private.authenticated_writes_20261230_snapshot(kind, obj, privilege)
    SELECT 'table', format('public.%I', c.relname), a.privilege_type
    FROM pg_class AS c, aclexplode(c.relacl) AS a
    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p')
      AND a.grantee = 'authenticated'::regrole AND a.privilege_type = ANY (privs)
      AND NOT ((c.oid = 'public.table_groups'::regclass AND a.privilege_type IN ('INSERT', 'DELETE'))
            OR (c.oid = 'public.table_group_members'::regclass AND a.privilege_type = 'INSERT'))
    ON CONFLICT DO NOTHING;
    -- SELECT de tabla sobre tenants de authenticated y anon (H2).
    INSERT INTO app_private.authenticated_writes_20261230_snapshot(kind, grantee, obj, privilege)
    SELECT 'table', a.grantee::regrole::text, 'public.tenants', 'SELECT'
    FROM pg_class AS c, aclexplode(c.relacl) AS a
    WHERE c.oid = 'public.tenants'::regclass AND a.privilege_type = 'SELECT'
      AND a.grantee IN ('authenticated'::regrole, 'anon'::regrole)
    ON CONFLICT DO NOTHING;
    -- Privilegios por columna que el REVOKE de tabla arrastra: los de escritura de authenticated
    -- en cualquier tabla y los SELECT de authenticated y anon en tenants.
    INSERT INTO app_private.authenticated_writes_20261230_snapshot(kind, grantee, obj, col, privilege)
    SELECT 'column', a.grantee::regrole::text, format('public.%I', c.relname), att.attname, a.privilege_type
    FROM pg_class AS c
    JOIN pg_attribute AS att ON att.attrelid = c.oid AND att.attnum > 0 AND NOT att.attisdropped
    CROSS JOIN LATERAL aclexplode(att.attacl) AS a
    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p')
      AND ((a.grantee = 'authenticated'::regrole AND a.privilege_type = ANY (privs))
        OR (c.oid = 'public.tenants'::regclass AND a.privilege_type = 'SELECT'
            AND a.grantee IN ('authenticated'::regrole, 'anon'::regrole)))
    ON CONFLICT DO NOTHING;
  END IF;

  FOR g IN
    SELECT format('public.%I', c.relname) AS tbl FROM pg_class AS c
    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p')
  LOOP
    EXECUTE format('REVOKE %s ON %s FROM authenticated', array_to_string(privs, ', '), g.tbl);
  END LOOP;

  -- Lo que conceden las migraciones (#35) queda explícito.
  GRANT INSERT, DELETE ON public.table_groups TO authenticated;
  GRANT INSERT ON public.table_group_members TO authenticated;

  -- tenants (H2): fuera el SELECT de tabla (arrastra los de columna); authenticated recupera
  -- solo las columnas no secretas.
  REVOKE SELECT ON public.tenants FROM authenticated, anon;
  EXECUTE format('GRANT SELECT (%s) ON public.tenants TO authenticated', app_private.tenant_public_columns());

  -- 2. Privilegios por defecto en public (tablas futuras), para cada rol que los tenga.
  INSERT INTO app_private.authenticated_writes_20261230_snapshot(kind, obj, privilege)
  SELECT 'default', d.defaclrole::regrole::text, a.privilege_type
  FROM pg_default_acl AS d, aclexplode(d.defaclacl) AS a
  WHERE d.defaclnamespace = 'public'::regnamespace AND d.defaclobjtype = 'r'
    AND a.grantee = 'authenticated'::regrole AND a.privilege_type = ANY (privs)
  ON CONFLICT DO NOTHING;

  FOR g IN
    SELECT DISTINCT d.defaclrole::regrole::text AS owner
    FROM pg_default_acl AS d, aclexplode(d.defaclacl) AS a
    WHERE d.defaclnamespace = 'public'::regnamespace AND d.defaclobjtype = 'r'
      AND a.grantee = 'authenticated'::regrole AND a.privilege_type = ANY (privs)
  LOOP
    -- Solo se pueden cambiar los defaults de un rol del que se es miembro. supabase_admin
    -- (reservado) no lo es en el remoto: si falla, se deja como está y se avisa.
    BEGIN
      EXECUTE format('ALTER DEFAULT PRIVILEGES FOR ROLE %s IN SCHEMA public REVOKE %s ON TABLES FROM authenticated',
                     g.owner, array_to_string(privs, ', '));
    EXCEPTION WHEN insufficient_privilege THEN
      DELETE FROM app_private.authenticated_writes_20261230_snapshot WHERE kind = 'default' AND obj = g.owner;
      RAISE NOTICE 'defaults de % sin cambiar (sin permiso)', g.owner;
    END;
  END LOOP;

  INSERT INTO app_private.authenticated_writes_20261230_snapshot(kind, obj, privilege)
  VALUES ('done', '', '') ON CONFLICT DO NOTHING;
END
$revoke$;

NOTIFY pgrst, 'reload schema';
