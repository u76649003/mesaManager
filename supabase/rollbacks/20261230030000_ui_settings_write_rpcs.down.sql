-- Reversión de 20261230030000_ui_settings_write_rpcs.sql.
-- Antes hay que revertir 20261230040000 (la puerta): sin estas RPC y sin los grants clásicos,
-- la web nueva no puede guardar ajustes, personal, plano ni importador de layout. Con los grants
-- clásicos del remoto, la web anterior vuelve a funcionar escribiendo directo.
-- No toca datos. Idempotente. Ojo: si antes de la migración authenticated ya tenía SELECT por columna
-- en tenants (no es el caso en el remoto ni en una base nueva), esta reversión lo quitaría.
--
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261230030000';

DROP FUNCTION IF EXISTS public.ui_save_room(uuid, jsonb);
DROP FUNCTION IF EXISTS public.ui_delete_room(uuid);
DROP FUNCTION IF EXISTS public.ui_save_table_type(uuid, jsonb);
DROP FUNCTION IF EXISTS public.ui_save_shift(uuid, jsonb);
DROP FUNCTION IF EXISTS public.ui_delete_shift(uuid);
DROP FUNCTION IF EXISTS public.ui_upsert_waiter(uuid, jsonb);
DROP FUNCTION IF EXISTS public.ui_delete_waiter(uuid);
DROP FUNCTION IF EXISTS public.ui_update_tenant_integrations(jsonb);
-- Columnas de tenants concedidas por la migración (todas salvo los secretos). REVOKE por columna
-- no toca el SELECT de tabla clásico del remoto.
DO $cols$
BEGIN
  IF to_regprocedure('app_private.tenant_public_columns()') IS NOT NULL THEN
    EXECUTE format('REVOKE SELECT (%s) ON public.tenants FROM authenticated', app_private.tenant_public_columns());
  END IF;
END
$cols$;
DROP FUNCTION IF EXISTS app_private.tenant_public_columns();
DROP FUNCTION IF EXISTS app_private.jsonb_only_keys(jsonb, text[]);

NOTIFY pgrst, 'reload schema';
