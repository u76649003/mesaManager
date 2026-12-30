-- Reversión de 20261230050000_ui_delete_waiter_inactive.sql: devuelve ui_delete_waiter tal como la
-- deja 20261230030000 (owner/manager del restaurante; borra activos e inactivos). Idempotente.
-- Si 20261230030000 ya está revertida (la función no existe), no hace nada.
-- Después, si se gestiona con la CLI de Supabase, quitar el registro:
--   DELETE FROM supabase_migrations.schema_migrations WHERE version = '20261230050000';

DO $revert$
BEGIN
  IF to_regprocedure('public.ui_delete_waiter(uuid)') IS NULL THEN
    RAISE NOTICE 'ui_delete_waiter no existe (20261230030000 revertida): nada que revertir';
    RETURN;
  END IF;
  EXECUTE $fn$
CREATE OR REPLACE FUNCTION public.ui_delete_waiter(p_id uuid)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  removed uuid;
BEGIN
  DELETE FROM public.waiters AS w
  WHERE w.id = p_id AND w.tenant_id = tenant
  RETURNING w.id INTO removed;
  IF removed IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN removed;
END;
$$
  $fn$;
  REVOKE ALL ON FUNCTION public.ui_delete_waiter(uuid) FROM PUBLIC, anon;
  GRANT EXECUTE ON FUNCTION public.ui_delete_waiter(uuid) TO authenticated;
END
$revert$;

NOTIFY pgrst, 'reload schema';
