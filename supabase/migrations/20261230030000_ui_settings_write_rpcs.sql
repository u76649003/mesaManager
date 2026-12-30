-- P0 #25 · §9.4 del runbook (P1): escrituras de ajustes, personal, plano e importador por RPC.
--
-- En el remoto, authenticated conserva los grants clásicos de Supabase (INSERT/UPDATE/DELETE en
-- casi todas las tablas de public). La web y Android aún escriben directo en rooms, table_types,
-- tables, shifts, waiters y tenants. Una base creada solo desde el repo no concede esas
-- escrituras, así que esas pantallas solo funcionan hoy gracias a los grants clásicos.
-- Estas RPC son el único camino de escritura que queda cuando la migración con puerta
-- 20261230040000_revoke_authenticated_writes los retire.
--
-- Patrón de 20261217000000 (ui_settings) y 20261229100000 (plano):
--   * SECURITY DEFINER, search_path vacío, restaurante sacado de user_profiles (auth.uid());
--   * ajustes, plano e importador: owner y manager (ui_settings_editor_tenant), la misma regla
--     que tenant_update_restricted y que las RPC de Android y del plano;
--   * personal (waiters): también owner y manager; el camarero solo lee (H6 de QA);
--   * p_data jsonb con lista cerrada de claves: una clave desconocida es un error (22023), y
--     solo se cambian las claves presentes (escrituras parciales, como ui_upsert_table);
--   * nunca devuelven secretos: devuelven el id guardado.
--
-- Secretos del restaurante (H2 de QA): smtp_pass, stripe_secret_key, gemini_api_key y los tokens de
-- Google no se leen con la sesión del usuario. Aquí se concede a authenticated SELECT por columna
-- sobre el resto de columnas de tenants (aditivo: no cambia nada mientras exista el SELECT de tabla
-- clásico del remoto). La puerta 20261230040000 retira el SELECT de tabla, y desde entonces solo se
-- leen esas columnas. La UI sabe si un secreto está configurado por ui_get_settings (booleanos); los
-- servidores que lo necesitan lo leen con service_role tras comprobar el restaurante.
--
-- Reversión: supabase/rollbacks/20261230030000_ui_settings_write_rpcs.down.sql

-- Rechaza claves fuera de la lista cerrada.
CREATE FUNCTION app_private.jsonb_only_keys(p_data jsonb, p_allowed text[])
RETURNS void
LANGUAGE plpgsql IMMUTABLE
SET search_path = ''
AS $$
BEGIN
  IF jsonb_typeof(p_data) <> 'object'
     OR EXISTS (SELECT 1 FROM jsonb_object_keys(p_data) AS k WHERE k <> ALL (p_allowed)) THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;
END;
$$;
REVOKE ALL ON FUNCTION app_private.jsonb_only_keys(jsonb, text[]) FROM PUBLIC, anon, authenticated;

-- Columnas de tenants que authenticated puede leer: todas salvo los secretos.
CREATE FUNCTION app_private.tenant_public_columns()
RETURNS text
LANGUAGE sql STABLE
SET search_path = ''
AS $$
  SELECT string_agg(quote_ident(a.attname), ', ' ORDER BY a.attnum)
  FROM pg_catalog.pg_attribute AS a
  WHERE a.attrelid = 'public.tenants'::regclass AND a.attnum > 0 AND NOT a.attisdropped
    AND a.attname <> ALL (ARRAY['smtp_pass', 'stripe_secret_key', 'gemini_api_key',
                                'google_access_token', 'google_refresh_token']);
$$;
REVOKE ALL ON FUNCTION app_private.tenant_public_columns() FROM PUBLIC, anon, authenticated;

DO $cols$
BEGIN
  EXECUTE format('GRANT SELECT (%s) ON public.tenants TO authenticated', app_private.tenant_public_columns());
END
$cols$;

-- Salas: alta (p_id NULL) o edición parcial. Web: ajustes, plano e importador de layout.
CREATE FUNCTION public.ui_save_room(p_id uuid, p_data jsonb)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  d jsonb := COALESCE(p_data, '{}'::jsonb);
  saved uuid;
BEGIN
  PERFORM app_private.jsonb_only_keys(d, ARRAY['name', 'description', 'canvas_width', 'canvas_height',
    'background_color', 'background_image_url', 'is_active', 'sort_order']);
  IF (d ? 'name' AND btrim(COALESCE(d->>'name', '')) = '')
     OR (p_id IS NULL AND btrim(COALESCE(d->>'name', '')) = '')
     OR (d ? 'canvas_width' AND COALESCE((d->>'canvas_width')::int, 0) NOT BETWEEN 200 AND 5000)
     OR (d ? 'canvas_height' AND COALESCE((d->>'canvas_height')::int, 0) NOT BETWEEN 200 AND 5000)
     OR (d ? 'background_color' AND COALESCE(d->>'background_color', '') !~ '^#[0-9A-Fa-f]{6}$')
     OR char_length(COALESCE(d->>'background_image_url', '')) > 2048
     OR (d ? 'is_active' AND jsonb_typeof(d->'is_active') <> 'boolean')
     OR (d ? 'sort_order' AND (d->>'sort_order') IS NULL) THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;

  IF p_id IS NULL THEN
    INSERT INTO public.rooms (tenant_id, name, description, canvas_width, canvas_height,
                              background_color, background_image_url, is_active, sort_order)
    VALUES (tenant, btrim(d->>'name'), NULLIF(btrim(d->>'description'), ''),
            COALESCE((d->>'canvas_width')::int, 1200), COALESCE((d->>'canvas_height')::int, 800),
            COALESCE(d->>'background_color', '#0f172a'), NULLIF(d->>'background_image_url', ''),
            COALESCE((d->>'is_active')::boolean, true),
            COALESCE((d->>'sort_order')::int,
                     (SELECT COALESCE(max(r.sort_order), 0) + 1 FROM public.rooms AS r WHERE r.tenant_id = tenant)))
    RETURNING id INTO saved;
  ELSE
    UPDATE public.rooms AS r
    SET name                 = CASE WHEN d ? 'name' THEN btrim(d->>'name') ELSE r.name END,
        description          = CASE WHEN d ? 'description' THEN NULLIF(btrim(d->>'description'), '') ELSE r.description END,
        canvas_width         = CASE WHEN d ? 'canvas_width' THEN (d->>'canvas_width')::int ELSE r.canvas_width END,
        canvas_height        = CASE WHEN d ? 'canvas_height' THEN (d->>'canvas_height')::int ELSE r.canvas_height END,
        background_color     = CASE WHEN d ? 'background_color' THEN d->>'background_color' ELSE r.background_color END,
        background_image_url = CASE WHEN d ? 'background_image_url' THEN NULLIF(d->>'background_image_url', '') ELSE r.background_image_url END,
        is_active            = CASE WHEN d ? 'is_active' THEN (d->>'is_active')::boolean ELSE r.is_active END,
        sort_order           = CASE WHEN d ? 'sort_order' THEN (d->>'sort_order')::int ELSE r.sort_order END
    WHERE r.id = p_id AND r.tenant_id = tenant
    RETURNING r.id INTO saved;
  END IF;
  IF saved IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN saved;
EXCEPTION
  WHEN invalid_text_representation OR numeric_value_out_of_range THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
END;
$$;

-- Borrar una sala borra en cascada sus mesas y uniones. Solo si ninguna reserva (viva o
-- cerrada) apunta a la sala, a sus mesas o a sus uniones: con #54, el SET NULL de la FK sobre
-- reservas ya cerradas lo rechaza guard_booking (immutable_allocation); aquí se devuelve un
-- error claro (409) antes de intentarlo. Una mesa ocupada también lo impide.
CREATE FUNCTION public.ui_delete_room(p_id uuid)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  room uuid;
  desks uuid[];
BEGIN
  SELECT r.id INTO room FROM public.rooms AS r
  WHERE r.id = p_id AND r.tenant_id = tenant
  FOR UPDATE;
  IF room IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  desks := ARRAY(SELECT t.id FROM public.tables AS t WHERE t.room_id = room);
  IF EXISTS (SELECT 1 FROM public.tables AS t WHERE t.room_id = room AND t.status = 'occupied')
     OR EXISTS (
       SELECT 1 FROM public.reservations AS res
       WHERE res.tenant_id = tenant
         AND (res.room_id = room OR res.table_id = ANY (desks) OR res.assigned_tables && desks
              OR res.group_id IN (SELECT g.id FROM public.table_groups AS g WHERE g.room_id = room))) THEN
    RAISE EXCEPTION 'room_in_use' USING ERRCODE = 'PT409';
  END IF;
  DELETE FROM public.rooms AS r WHERE r.id = room;
  RETURN room;
END;
$$;

-- Tipos de mesa: alta o edición parcial (ajustes, plano e importador). Borrar: ui_delete_table_type.
CREATE FUNCTION public.ui_save_table_type(p_id uuid, p_data jsonb)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  d jsonb := COALESCE(p_data, '{}'::jsonb);
  saved uuid;
BEGIN
  PERFORM app_private.jsonb_only_keys(d, ARRAY['name', 'shape', 'capacity', 'width', 'height', 'color', 'icon_key']);
  IF (d ? 'name' AND btrim(COALESCE(d->>'name', '')) = '')
     OR (d ? 'shape' AND COALESCE(d->>'shape', '') NOT IN ('circle', 'square', 'rectangle', 'oval'))
     OR (d ? 'capacity' AND COALESCE((d->>'capacity')::int, 0) NOT BETWEEN 1 AND 50)
     OR (d ? 'width' AND COALESCE((d->>'width')::int, 0) NOT BETWEEN 20 AND 1000)
     OR (d ? 'height' AND COALESCE((d->>'height')::int, 0) NOT BETWEEN 20 AND 1000)
     OR (d ? 'color' AND COALESCE(d->>'color', '') !~ '^#[0-9A-Fa-f]{6}$')
     OR char_length(COALESCE(d->>'icon_key', '')) > 64
     OR (p_id IS NULL AND (btrim(COALESCE(d->>'name', '')) = '' OR NOT d ? 'shape' OR NOT d ? 'capacity')) THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;

  IF p_id IS NULL THEN
    INSERT INTO public.table_types (tenant_id, name, shape, capacity, width, height, color, icon_key)
    VALUES (tenant, btrim(d->>'name'), d->>'shape', (d->>'capacity')::int,
            COALESCE((d->>'width')::int, 80), COALESCE((d->>'height')::int, 80),
            COALESCE(d->>'color', '#3b82f6'), NULLIF(d->>'icon_key', ''))
    RETURNING id INTO saved;
  ELSE
    UPDATE public.table_types AS tt
    SET name     = CASE WHEN d ? 'name' THEN btrim(d->>'name') ELSE tt.name END,
        shape    = CASE WHEN d ? 'shape' THEN d->>'shape' ELSE tt.shape END,
        capacity = CASE WHEN d ? 'capacity' THEN (d->>'capacity')::int ELSE tt.capacity END,
        width    = CASE WHEN d ? 'width' THEN (d->>'width')::int ELSE tt.width END,
        height   = CASE WHEN d ? 'height' THEN (d->>'height')::int ELSE tt.height END,
        color    = CASE WHEN d ? 'color' THEN d->>'color' ELSE tt.color END,
        icon_key = CASE WHEN d ? 'icon_key' THEN NULLIF(d->>'icon_key', '') ELSE tt.icon_key END
    WHERE tt.id = p_id AND tt.tenant_id = tenant
    RETURNING tt.id INTO saved;
  END IF;
  IF saved IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN saved;
EXCEPTION
  WHEN invalid_text_representation OR numeric_value_out_of_range THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
END;
$$;

-- Turnos: alta o edición parcial desde la web (Android usa ui_upsert_shift).
CREATE FUNCTION public.ui_save_shift(p_id uuid, p_data jsonb)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  d jsonb := COALESCE(p_data, '{}'::jsonb);
  days int[];
  saved uuid;
BEGIN
  PERFORM app_private.jsonb_only_keys(d, ARRAY['name', 'start_time', 'end_time', 'days_of_week',
    'color', 'is_active', 'sort_order']);
  IF d ? 'days_of_week' THEN
    IF jsonb_typeof(d->'days_of_week') <> 'array' THEN
      RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
    END IF;
    days := ARRAY(SELECT x::int FROM jsonb_array_elements_text(d->'days_of_week') AS x);
  END IF;
  IF (d ? 'name' AND btrim(COALESCE(d->>'name', '')) = '')
     OR (d ? 'start_time' AND (d->>'start_time') IS NULL)
     OR (d ? 'end_time' AND (d->>'end_time') IS NULL)
     OR (d ? 'days_of_week' AND (cardinality(days) = 0 OR EXISTS (SELECT 1 FROM unnest(days) AS x WHERE x NOT BETWEEN 1 AND 7)))
     OR (d ? 'color' AND COALESCE(d->>'color', '') !~ '^#[0-9A-Fa-f]{6}$')
     OR (d ? 'is_active' AND jsonb_typeof(d->'is_active') <> 'boolean')
     OR (d ? 'sort_order' AND (d->>'sort_order') IS NULL)
     OR (p_id IS NULL AND (btrim(COALESCE(d->>'name', '')) = '' OR NOT d ? 'start_time' OR NOT d ? 'end_time')) THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;

  IF p_id IS NULL THEN
    INSERT INTO public.shifts (tenant_id, name, start_time, end_time, days_of_week, color, is_active, sort_order)
    VALUES (tenant, btrim(d->>'name'), (d->>'start_time')::time, (d->>'end_time')::time,
            COALESCE(days, ARRAY[1, 2, 3, 4, 5, 6, 7]), COALESCE(d->>'color', '#f59e0b'),
            COALESCE((d->>'is_active')::boolean, true),
            COALESCE((d->>'sort_order')::int,
                     (SELECT COALESCE(max(s.sort_order), 0) + 1 FROM public.shifts AS s WHERE s.tenant_id = tenant)))
    RETURNING id INTO saved;
  ELSE
    UPDATE public.shifts AS s
    SET name         = CASE WHEN d ? 'name' THEN btrim(d->>'name') ELSE s.name END,
        start_time   = CASE WHEN d ? 'start_time' THEN (d->>'start_time')::time ELSE s.start_time END,
        end_time     = CASE WHEN d ? 'end_time' THEN (d->>'end_time')::time ELSE s.end_time END,
        days_of_week = CASE WHEN d ? 'days_of_week' THEN days ELSE s.days_of_week END,
        color        = CASE WHEN d ? 'color' THEN d->>'color' ELSE s.color END,
        is_active    = CASE WHEN d ? 'is_active' THEN (d->>'is_active')::boolean ELSE s.is_active END,
        sort_order   = CASE WHEN d ? 'sort_order' THEN (d->>'sort_order')::int ELSE s.sort_order END
    WHERE s.id = p_id AND s.tenant_id = tenant
    RETURNING s.id INTO saved;
  END IF;
  IF saved IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN saved;
EXCEPTION
  WHEN invalid_text_representation OR numeric_value_out_of_range OR invalid_datetime_format
       OR datetime_field_overflow THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
END;
$$;

-- Borrar un turno: las reservas conservan la fila y pierden shift_id (FK ON DELETE SET NULL),
-- como al borrar directo hoy desde la web.
CREATE FUNCTION public.ui_delete_shift(p_id uuid)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  removed uuid;
BEGIN
  DELETE FROM public.shifts AS s
  WHERE s.id = p_id AND s.tenant_id = tenant
  RETURNING s.id INTO removed;
  IF removed IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN removed;
END;
$$;

-- Personal (waiters): alta o edición parcial. Owner y manager (H6: el camarero solo lee).
-- Web /dashboard/staff y Android Equipo (la baja de Android es is_active = false).
CREATE FUNCTION public.ui_upsert_waiter(p_id uuid, p_data jsonb)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  d jsonb := COALESCE(p_data, '{}'::jsonb);
  saved uuid;
BEGIN
  PERFORM app_private.jsonb_only_keys(d, ARRAY['name', 'phone', 'email', 'color', 'is_active']);
  IF (d ? 'name' AND btrim(COALESCE(d->>'name', '')) = '')
     OR (p_id IS NULL AND btrim(COALESCE(d->>'name', '')) = '')
     OR char_length(COALESCE(d->>'name', '')) > 120
     OR char_length(COALESCE(d->>'phone', '')) > 50
     OR char_length(COALESCE(d->>'email', '')) > 254
     OR (d ? 'color' AND COALESCE(d->>'color', '') !~ '^#[0-9A-Fa-f]{6}$')
     OR (d ? 'is_active' AND jsonb_typeof(d->'is_active') <> 'boolean') THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;

  IF p_id IS NULL THEN
    INSERT INTO public.waiters (tenant_id, name, phone, email, color, is_active)
    VALUES (tenant, btrim(d->>'name'), NULLIF(btrim(d->>'phone'), ''), NULLIF(btrim(d->>'email'), ''),
            COALESCE(d->>'color', '#6366f1'), COALESCE((d->>'is_active')::boolean, true))
    RETURNING id INTO saved;
  ELSE
    UPDATE public.waiters AS w
    SET name      = CASE WHEN d ? 'name' THEN btrim(d->>'name') ELSE w.name END,
        phone     = CASE WHEN d ? 'phone' THEN NULLIF(btrim(d->>'phone'), '') ELSE w.phone END,
        email     = CASE WHEN d ? 'email' THEN NULLIF(btrim(d->>'email'), '') ELSE w.email END,
        color     = CASE WHEN d ? 'color' THEN d->>'color' ELSE w.color END,
        is_active = CASE WHEN d ? 'is_active' THEN (d->>'is_active')::boolean ELSE w.is_active END
    WHERE w.id = p_id AND w.tenant_id = tenant
    RETURNING w.id INTO saved;
  END IF;
  IF saved IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN saved;
END;
$$;

-- Borrar un camarero (web): las reservas pierden waiter_id (FK ON DELETE SET NULL).
-- Borrado físico: solo de personal INACTIVO (decisión del PM). Primero se da de baja
-- (ui_upsert_waiter is_active=false; es lo que hace "Eliminar" en Android). Un activo da 409
-- waiter_active. Personal de otro restaurante o inexistente: 42501, esté activo o no.
CREATE FUNCTION public.ui_delete_waiter(p_id uuid)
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

-- Ajustes generales e integraciones del restaurante (web /dashboard/settings y asistente de voz).
-- Owner y manager. Lista cerrada de columnas; null borra el valor. Los tokens de Google solo se
-- pueden borrar (desconectar); los escribe el servidor (callback OAuth) con service_role tras
-- comprobar el restaurante del usuario. Devuelve el id del restaurante, nunca secretos.
CREATE FUNCTION public.ui_update_tenant_integrations(p_data jsonb)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  d jsonb := COALESCE(p_data, '{}'::jsonb);
BEGIN
  PERFORM app_private.jsonb_only_keys(d, ARRAY[
    'grace_period_minutes', 'assistant_name', 'assistant_enabled', 'bizum_phone', 'bizum_name',
    'smtp_host', 'smtp_port', 'smtp_user', 'smtp_pass', 'smtp_from',
    'stripe_secret_key', 'stripe_publishable_key', 'gemini_api_key',
    'google_access_token', 'google_refresh_token', 'google_token_expiry', 'google_email']);
  IF d = '{}'::jsonb
     OR (d ? 'grace_period_minutes' AND COALESCE((d->>'grace_period_minutes')::int, -1) NOT BETWEEN 0 AND 240)
     OR char_length(COALESCE(d->>'assistant_name', '')) > 24
     OR (d ? 'assistant_enabled' AND jsonb_typeof(d->'assistant_enabled') <> 'boolean')
     OR (d ? 'smtp_port' AND d->>'smtp_port' IS NOT NULL AND (d->>'smtp_port')::int NOT BETWEEN 1 AND 65535)
     OR EXISTS (SELECT 1 FROM jsonb_each(d) AS e
                WHERE e.key LIKE 'google\_%' AND jsonb_typeof(e.value) <> 'null')
     OR EXISTS (SELECT 1 FROM jsonb_each_text(d) AS e WHERE char_length(COALESCE(e.value, '')) > 4096) THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;

  UPDATE public.tenants AS t
  SET grace_period_minutes   = CASE WHEN d ? 'grace_period_minutes' THEN (d->>'grace_period_minutes')::int ELSE t.grace_period_minutes END,
      assistant_name         = CASE WHEN d ? 'assistant_name' THEN NULLIF(btrim(d->>'assistant_name'), '') ELSE t.assistant_name END,
      assistant_enabled      = CASE WHEN d ? 'assistant_enabled' THEN COALESCE((d->>'assistant_enabled')::boolean, true) ELSE t.assistant_enabled END,
      bizum_phone            = CASE WHEN d ? 'bizum_phone' THEN NULLIF(btrim(d->>'bizum_phone'), '') ELSE t.bizum_phone END,
      bizum_name             = CASE WHEN d ? 'bizum_name' THEN NULLIF(btrim(d->>'bizum_name'), '') ELSE t.bizum_name END,
      smtp_host              = CASE WHEN d ? 'smtp_host' THEN NULLIF(btrim(d->>'smtp_host'), '') ELSE t.smtp_host END,
      smtp_port              = CASE WHEN d ? 'smtp_port' THEN COALESCE((d->>'smtp_port')::int, 587) ELSE t.smtp_port END,
      smtp_user              = CASE WHEN d ? 'smtp_user' THEN NULLIF(btrim(d->>'smtp_user'), '') ELSE t.smtp_user END,
      smtp_pass              = CASE WHEN d ? 'smtp_pass' THEN NULLIF(d->>'smtp_pass', '') ELSE t.smtp_pass END,
      smtp_from              = CASE WHEN d ? 'smtp_from' THEN NULLIF(btrim(d->>'smtp_from'), '') ELSE t.smtp_from END,
      stripe_secret_key      = CASE WHEN d ? 'stripe_secret_key' THEN NULLIF(btrim(d->>'stripe_secret_key'), '') ELSE t.stripe_secret_key END,
      stripe_publishable_key = CASE WHEN d ? 'stripe_publishable_key' THEN NULLIF(btrim(d->>'stripe_publishable_key'), '') ELSE t.stripe_publishable_key END,
      gemini_api_key         = CASE WHEN d ? 'gemini_api_key' THEN NULLIF(btrim(d->>'gemini_api_key'), '') ELSE t.gemini_api_key END,
      google_access_token    = CASE WHEN d ? 'google_access_token' THEN NULL ELSE t.google_access_token END,
      google_refresh_token   = CASE WHEN d ? 'google_refresh_token' THEN NULL ELSE t.google_refresh_token END,
      google_token_expiry    = CASE WHEN d ? 'google_token_expiry' THEN NULL ELSE t.google_token_expiry END,
      google_email           = CASE WHEN d ? 'google_email' THEN NULL ELSE t.google_email END
  WHERE t.id = tenant;
  RETURN tenant;
EXCEPTION
  WHEN invalid_text_representation OR numeric_value_out_of_range THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
END;
$$;

REVOKE ALL ON FUNCTION public.ui_save_room(uuid, jsonb) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_delete_room(uuid) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_save_table_type(uuid, jsonb) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_save_shift(uuid, jsonb) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_delete_shift(uuid) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_upsert_waiter(uuid, jsonb) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_delete_waiter(uuid) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_update_tenant_integrations(jsonb) FROM PUBLIC, anon;

GRANT EXECUTE ON FUNCTION public.ui_save_room(uuid, jsonb) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_delete_room(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_save_table_type(uuid, jsonb) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_save_shift(uuid, jsonb) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_delete_shift(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_upsert_waiter(uuid, jsonb) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_delete_waiter(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_update_tenant_integrations(jsonb) TO authenticated;

NOTIFY pgrst, 'reload schema';
