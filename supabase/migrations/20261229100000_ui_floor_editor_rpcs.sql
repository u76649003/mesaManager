-- F2 (ensayo de la ventana de Supabase): el editor del plano de la web hacía
-- UPDATE y DELETE directos en public.tables, que 20261216010000_revoke_tables_write
-- revoca a authenticated. Con esa migración aplicada mover, renombrar, cambiar
-- de tipo y eliminar mesas devolvían 403 (42501) y el plano volvía a su estado
-- anterior al recargar.
--
-- RPC mínimos (SECURITY DEFINER, search_path vacío, nunca anon):
--   ui_upsert_table(p_id, p_data)  crear (p_id NULL) o editar campos del plano
--                                  (label, position_x, position_y, rotation,
--                                  table_type_id, sort_order). Nunca el estado:
--                                  ese va por ui_set_table_status y
--                                  ui_transition_reservation.
--   ui_delete_table(p_id)          baja lógica (is_active = false). Conserva el
--                                  histórico: un DELETE ponía a NULL table_id en
--                                  las reservas (ON DELETE SET NULL). Rechaza si
--                                  la mesa está ocupada o tiene reservas vivas.
--   ui_split_group(p_group_id)     deshacer una unión: desactiva el grupo en una
--                                  sola sentencia y solo si ninguna reserva viva
--                                  lo usa (devuelve false sin tocar nada en ese
--                                  caso). Las reservas cerradas conservan su
--                                  group_id; antes el DELETE lo ponía a NULL.
--
-- Plano (crear/editar/eliminar mesas): owner y manager, como el resto de ajustes
-- (ui_settings_editor_tenant). Deshacer grupos: también waiter, porque ocurre en
-- servicio al liberar una mesa unida o al cambiar las mesas de una reserva.
-- Reversión: supabase/rollbacks/20261229100000_ui_floor_editor_rpcs.down.sql

-- Reserva que aún necesita sus mesas.
CREATE FUNCTION app_private.reservation_is_live(p_status text, p_date date)
RETURNS boolean
LANGUAGE sql STABLE
SET search_path = ''
AS $$
  SELECT p_status = 'seated'
      OR (p_status IN ('pending', 'confirmed') AND p_date >= (now() AT TIME ZONE 'Europe/Madrid')::date);
$$;
REVOKE ALL ON FUNCTION app_private.reservation_is_live(text, date) FROM PUBLIC, anon, authenticated;

CREATE FUNCTION public.ui_upsert_table(p_id uuid, p_data jsonb)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  d jsonb := COALESCE(p_data, '{}'::jsonb);
  room uuid;
  kind uuid;
  saved uuid;
BEGIN
  IF jsonb_typeof(d) <> 'object'
     OR (d ? 'label' AND btrim(COALESCE(d->>'label', '')) = '')
     OR (d ? 'rotation' AND (d->>'rotation') IS NULL)
     OR (d ? 'position_x' AND (d->>'position_x') IS NULL)
     OR (d ? 'position_y' AND (d->>'position_y') IS NULL) THEN
    RAISE EXCEPTION 'table_invalid' USING ERRCODE = '22023';
  END IF;

  IF d ? 'table_type_id' AND d->>'table_type_id' IS NOT NULL THEN
    SELECT tt.id INTO kind FROM public.table_types AS tt
    WHERE tt.id = (d->>'table_type_id')::uuid AND tt.tenant_id = tenant;
    IF kind IS NULL THEN
      RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
    END IF;
  END IF;

  IF p_id IS NULL THEN
    SELECT r.id INTO room FROM public.rooms AS r
    WHERE r.id = (d->>'room_id')::uuid AND r.tenant_id = tenant;
    IF room IS NULL THEN
      RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
    END IF;
    IF btrim(COALESCE(d->>'label', '')) = '' THEN
      RAISE EXCEPTION 'table_invalid' USING ERRCODE = '22023';
    END IF;
    INSERT INTO public.tables (room_id, table_type_id, label, position_x, position_y, rotation, status, is_active, sort_order)
    VALUES (room, kind, btrim(d->>'label'),
            COALESCE((d->>'position_x')::float, 100), COALESCE((d->>'position_y')::float, 100),
            COALESCE((d->>'rotation')::int, 0), 'available', true,
            COALESCE((d->>'sort_order')::int,
                     (SELECT COALESCE(max(t.sort_order), 0) + 1 FROM public.tables AS t WHERE t.room_id = room)))
    RETURNING id INTO saved;
  ELSE
    UPDATE public.tables AS t
    SET label         = CASE WHEN d ? 'label' THEN btrim(d->>'label') ELSE t.label END,
        position_x    = CASE WHEN d ? 'position_x' THEN (d->>'position_x')::float ELSE t.position_x END,
        position_y    = CASE WHEN d ? 'position_y' THEN (d->>'position_y')::float ELSE t.position_y END,
        rotation      = CASE WHEN d ? 'rotation' THEN (d->>'rotation')::int ELSE t.rotation END,
        table_type_id = CASE WHEN d ? 'table_type_id' THEN kind ELSE t.table_type_id END,
        sort_order    = CASE WHEN d ? 'sort_order' THEN (d->>'sort_order')::int ELSE t.sort_order END
    FROM public.rooms AS r
    WHERE t.id = p_id AND t.is_active AND r.id = t.room_id AND r.tenant_id = tenant
    RETURNING t.id INTO saved;
  END IF;

  IF saved IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN saved;
EXCEPTION
  WHEN invalid_text_representation OR numeric_value_out_of_range THEN
    RAISE EXCEPTION 'table_invalid' USING ERRCODE = '22023';
END;
$$;

CREATE FUNCTION public.ui_delete_table(p_id uuid)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  desk record;
BEGIN
  SELECT t.id, t.status INTO desk
  FROM public.tables AS t
  JOIN public.rooms AS r ON r.id = t.room_id
  WHERE t.id = p_id AND t.is_active AND r.tenant_id = tenant
  FOR UPDATE OF t;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;

  IF desk.status = 'occupied' OR EXISTS (
    SELECT 1 FROM public.reservations AS res
    WHERE res.tenant_id = tenant
      AND app_private.reservation_is_live(res.status, res.date)
      AND (res.table_id = desk.id OR res.group_id IN (
        SELECT m.group_id FROM public.table_group_members AS m
        JOIN public.table_groups AS g ON g.id = m.group_id AND g.is_active
        WHERE m.table_id = desk.id))
  ) THEN
    RAISE EXCEPTION 'table_in_use' USING ERRCODE = 'PT409'; -- HTTP 409 en PostgREST
  END IF;

  -- Una unión sin la mesa ya no describe mesas reales.
  UPDATE public.table_groups AS g SET is_active = false
  WHERE g.is_active AND g.id IN (SELECT m.group_id FROM public.table_group_members AS m WHERE m.table_id = desk.id);

  UPDATE public.tables AS t
  SET is_active = false, status = 'available', occupied_since = NULL, current_reservation_id = NULL
  WHERE t.id = desk.id;
  RETURN desk.id;
END;
$$;

CREATE FUNCTION public.ui_split_group(p_group_id uuid)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  grp record;
BEGIN
  SELECT g.id, g.is_active, r.tenant_id INTO grp
  FROM public.table_groups AS g
  JOIN public.rooms AS r ON r.id = g.room_id
  WHERE g.id = p_group_id
    AND EXISTS (
      SELECT 1 FROM public.user_profiles AS staff
      WHERE staff.id = auth.uid() AND staff.tenant_id = r.tenant_id
        AND staff.is_active AND staff.role IN ('owner', 'manager', 'waiter')
    )
  FOR UPDATE OF g;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'group_forbidden' USING ERRCODE = '42501';
  END IF;
  IF NOT grp.is_active THEN
    RETURN true;
  END IF;

  -- Otra reserva viva usa la unión: se mantiene entera.
  IF EXISTS (
    SELECT 1 FROM public.reservations AS res
    WHERE res.group_id = grp.id AND res.tenant_id = grp.tenant_id
      AND app_private.reservation_is_live(res.status, res.date)
  ) THEN
    RETURN false;
  END IF;

  UPDATE public.table_groups AS g SET is_active = false WHERE g.id = grp.id;
  RETURN true;
END;
$$;

REVOKE ALL ON FUNCTION public.ui_upsert_table(uuid, jsonb) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_delete_table(uuid) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_split_group(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.ui_upsert_table(uuid, jsonb) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_delete_table(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_split_group(uuid) TO authenticated;


NOTIFY pgrst, 'reload schema';
