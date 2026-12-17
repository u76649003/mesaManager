-- AND-006 · Ajustes en la app Android.
-- The Android app replicates the web settings page (dashboard/settings) but must not
-- read tenant secrets (SMTP password, Stripe secret key, Gemini key, Google tokens)
-- and authenticated has no direct write privileges on tenants/shifts/rooms/table_types.
-- These RPCs are the only Android read/write path for settings:
--   * any active staff member of the tenant can read;
--   * only owner/manager can write (same rule as tenant_update_restricted);
--   * secrets are reported as booleans (configured or not), never returned.
-- Destructive operations that cascade (room delete -> tables) are not exposed.

CREATE FUNCTION public.ui_get_settings()
RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  staff record;
  result jsonb;
BEGIN
  SELECT p.tenant_id, p.role INTO staff
  FROM public.user_profiles AS p
  WHERE p.id = auth.uid() AND p.is_active;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;

  SELECT jsonb_build_object(
    'role', staff.role,
    'can_edit', staff.role IN ('owner', 'manager'),
    'tenant_name', t.name,
    'grace_period_minutes', COALESCE(t.grace_period_minutes, 10),
    'assistant_name', t.assistant_name,
    'bizum_phone', t.bizum_phone,
    'bizum_name', t.bizum_name,
    'smtp_configured', t.smtp_host IS NOT NULL AND t.smtp_user IS NOT NULL AND t.smtp_pass IS NOT NULL,
    'google_email', t.google_email,
    'stripe_configured', t.stripe_secret_key IS NOT NULL AND t.stripe_publishable_key IS NOT NULL,
    'gemini_configured', t.gemini_api_key IS NOT NULL
  ) INTO result
  FROM public.tenants AS t
  WHERE t.id = staff.tenant_id;
  RETURN result;
END;
$$;

-- Tenant id of the caller when they may change settings; raises otherwise.
CREATE FUNCTION public.ui_settings_editor_tenant()
RETURNS uuid
LANGUAGE plpgsql STABLE SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid;
BEGIN
  SELECT p.tenant_id INTO tenant
  FROM public.user_profiles AS p
  WHERE p.id = auth.uid() AND p.is_active AND p.role IN ('owner', 'manager');
  IF tenant IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN tenant;
END;
$$;

CREATE FUNCTION public.ui_update_tenant_settings(
  p_grace_period_minutes int,
  p_assistant_name text,
  p_bizum_phone text,
  p_bizum_name text
)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
BEGIN
  IF COALESCE(p_grace_period_minutes, -1) NOT BETWEEN 0 AND 240
     OR char_length(COALESCE(p_assistant_name, '')) > 24 THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;
  UPDATE public.tenants AS t
  SET grace_period_minutes = p_grace_period_minutes,
      assistant_name = NULLIF(btrim(p_assistant_name), ''),
      bizum_phone = NULLIF(btrim(p_bizum_phone), ''),
      bizum_name = NULLIF(btrim(p_bizum_name), '')
  WHERE t.id = tenant;
  RETURN tenant;
END;
$$;

-- Shifts: create (p_id NULL) or update. No delete from the app: reservations keep
-- their shift_id; a shift is retired with p_is_active = false (as in the web form).
CREATE FUNCTION public.ui_upsert_shift(
  p_id uuid,
  p_name text,
  p_start_time time,
  p_end_time time,
  p_days_of_week int[],
  p_is_active boolean
)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  saved uuid;
BEGIN
  IF btrim(COALESCE(p_name, '')) = '' OR p_start_time IS NULL OR p_end_time IS NULL
     OR COALESCE(cardinality(p_days_of_week), 0) = 0
     OR EXISTS (SELECT 1 FROM unnest(p_days_of_week) AS d WHERE d NOT BETWEEN 1 AND 7) THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;
  IF p_id IS NULL THEN
    INSERT INTO public.shifts (tenant_id, name, start_time, end_time, days_of_week, is_active, sort_order)
    VALUES (tenant, btrim(p_name), p_start_time, p_end_time, p_days_of_week, COALESCE(p_is_active, true),
            (SELECT COALESCE(max(s.sort_order), 0) + 1 FROM public.shifts AS s WHERE s.tenant_id = tenant))
    RETURNING id INTO saved;
  ELSE
    UPDATE public.shifts AS s
    SET name = btrim(p_name), start_time = p_start_time, end_time = p_end_time,
        days_of_week = p_days_of_week, is_active = COALESCE(p_is_active, s.is_active)
    WHERE s.id = p_id AND s.tenant_id = tenant
    RETURNING s.id INTO saved;
  END IF;
  IF saved IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN saved;
END;
$$;

-- Rooms: create or edit. Deleting a room cascades to its tables, so it stays web-only.
CREATE FUNCTION public.ui_upsert_room(
  p_id uuid,
  p_name text,
  p_description text,
  p_canvas_width int,
  p_canvas_height int,
  p_background_color text
)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  saved uuid;
BEGIN
  IF btrim(COALESCE(p_name, '')) = ''
     OR COALESCE(p_canvas_width, 0) NOT BETWEEN 200 AND 5000 OR COALESCE(p_canvas_height, 0) NOT BETWEEN 200 AND 5000
     OR COALESCE(p_background_color, '#000000') !~ '^#[0-9A-Fa-f]{6}$' THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;
  IF p_id IS NULL THEN
    INSERT INTO public.rooms (tenant_id, name, description, canvas_width, canvas_height, background_color, sort_order)
    VALUES (tenant, btrim(p_name), NULLIF(btrim(p_description), ''), p_canvas_width, p_canvas_height,
            COALESCE(p_background_color, '#0f172a'),
            (SELECT COALESCE(max(r.sort_order), 0) + 1 FROM public.rooms AS r WHERE r.tenant_id = tenant))
    RETURNING id INTO saved;
  ELSE
    UPDATE public.rooms AS r
    SET name = btrim(p_name), description = NULLIF(btrim(p_description), ''),
        canvas_width = p_canvas_width, canvas_height = p_canvas_height,
        background_color = COALESCE(p_background_color, r.background_color)
    WHERE r.id = p_id AND r.tenant_id = tenant
    RETURNING r.id INTO saved;
  END IF;
  IF saved IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN saved;
END;
$$;

CREATE FUNCTION public.ui_upsert_table_type(
  p_id uuid,
  p_name text,
  p_shape text,
  p_capacity int,
  p_width int,
  p_height int,
  p_color text
)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  saved uuid;
BEGIN
  IF btrim(COALESCE(p_name, '')) = '' OR COALESCE(p_shape, '') NOT IN ('circle', 'square', 'rectangle', 'oval')
     OR COALESCE(p_capacity, 0) NOT BETWEEN 1 AND 50 OR COALESCE(p_width, 0) NOT BETWEEN 20 AND 1000 OR COALESCE(p_height, 0) NOT BETWEEN 20 AND 1000
     OR COALESCE(p_color, '#000000') !~ '^#[0-9A-Fa-f]{6}$' THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;
  IF p_id IS NULL THEN
    INSERT INTO public.table_types (tenant_id, name, shape, capacity, width, height, color)
    VALUES (tenant, btrim(p_name), p_shape, p_capacity, p_width, p_height, COALESCE(p_color, '#3b82f6'))
    RETURNING id INTO saved;
  ELSE
    UPDATE public.table_types AS tt
    SET name = btrim(p_name), shape = p_shape, capacity = p_capacity,
        width = p_width, height = p_height, color = COALESCE(p_color, tt.color)
    WHERE tt.id = p_id AND tt.tenant_id = tenant
    RETURNING tt.id INTO saved;
  END IF;
  IF saved IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN saved;
END;
$$;

-- Deleting a table type only detaches it from tables (ON DELETE SET NULL), as in the web.
CREATE FUNCTION public.ui_delete_table_type(p_id uuid)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
  removed uuid;
BEGIN
  DELETE FROM public.table_types AS tt
  WHERE tt.id = p_id AND tt.tenant_id = tenant
  RETURNING tt.id INTO removed;
  IF removed IS NULL THEN
    RAISE EXCEPTION 'settings_forbidden' USING ERRCODE = '42501';
  END IF;
  RETURN removed;
END;
$$;

REVOKE ALL ON FUNCTION public.ui_get_settings() FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_settings_editor_tenant() FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.ui_update_tenant_settings(int, text, text, text) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_upsert_shift(uuid, text, time, time, int[], boolean) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_upsert_room(uuid, text, text, int, int, text) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_upsert_table_type(uuid, text, text, int, int, int, text) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.ui_delete_table_type(uuid) FROM PUBLIC, anon;

GRANT EXECUTE ON FUNCTION public.ui_get_settings() TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_update_tenant_settings(int, text, text, text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_upsert_shift(uuid, text, time, time, int[], boolean) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_upsert_room(uuid, text, text, int, int, text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_upsert_table_type(uuid, text, text, int, int, int, text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.ui_delete_table_type(uuid) TO authenticated;

NOTIFY pgrst, 'reload schema';
