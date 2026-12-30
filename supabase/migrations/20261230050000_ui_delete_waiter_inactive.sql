-- P0 #25 · decisión del PM: ui_delete_waiter solo borra personal INACTIVO.
--
-- Sustituye (CREATE OR REPLACE, misma firma: conserva grants) la versión de 20261230030000.
--   1. Rol y restaurante primero (ui_settings_editor_tenant: owner/manager activo). Personal de otro
--      restaurante o inexistente: 42501, esté activo o no (no revela su estado).
--   2. Personal activo: 409 waiter_active (PT409). Hay que darlo de baja antes
--      (ui_upsert_waiter is_active=false; es lo que hace "Eliminar" en Android).
--
-- Versión posterior a 20261230040000 para que `supabase migration up` la aplique en bases que ya
-- tienen 0300 y 0400. En la ventana se aplica antes de las puertas (no retira nada y es compatible
-- con los clientes anteriores). Reversión: supabase/rollbacks/20261230050000_ui_delete_waiter_inactive.down.sql
-- devuelve la función de 20261230030000. Idempotente.

CREATE OR REPLACE FUNCTION public.ui_delete_waiter(p_id uuid)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  active boolean;
BEGIN
  SELECT coalesce(w.is_active, true) INTO active
  FROM public.waiters AS w
  WHERE w.id = p_id AND w.tenant_id = tenant
  FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  IF active THEN
    RAISE EXCEPTION 'waiter_active' USING ERRCODE = 'PT409',
      HINT = 'Da de baja al camarero (is_active = false) antes de borrarlo';
  END IF;
  DELETE FROM public.waiters AS w WHERE w.id = p_id AND w.tenant_id = tenant;
  RETURN p_id;
END;
$$;

REVOKE ALL ON FUNCTION public.ui_delete_waiter(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.ui_delete_waiter(uuid) TO authenticated;

NOTIFY pgrst, 'reload schema';
