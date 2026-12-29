-- Reversión de 20261229100000_ui_floor_editor_rpcs.sql.
-- Quita los tres RPC del plano y la función auxiliar. No toca datos: las mesas
-- dadas de baja (is_active = false) y los grupos desactivados siguen así, que es
-- lo que la web ya muestra como eliminado / deshecho.
-- Ojo: sin estos RPC y con 20261216010000_revoke_tables_write aplicada, la web
-- vuelve a no poder mover, editar ni eliminar mesas (403). Revertir también el
-- cliente (useFloorStore) o desplegar la versión anterior de la web.
--
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261229100000';

DROP FUNCTION IF EXISTS public.ui_upsert_table(uuid, jsonb);
DROP FUNCTION IF EXISTS public.ui_delete_table(uuid);
DROP FUNCTION IF EXISTS public.ui_split_group(uuid);
DROP FUNCTION IF EXISTS app_private.reservation_is_live(text, date);

NOTIFY pgrst, 'reload schema';
