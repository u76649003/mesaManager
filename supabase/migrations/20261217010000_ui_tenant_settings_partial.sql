-- AND-006 QA C7: partial tenant settings writes.
-- Each Ajustes section only sends its own fields. A NULL argument now means
-- "keep the stored value", so saving the grace period no longer overwrites the
-- Bizum phone (or any other field) with a stale copy held by the app.
-- An empty string still clears a text field, as before.
CREATE OR REPLACE FUNCTION public.ui_update_tenant_settings(
  p_grace_period_minutes int DEFAULT NULL,
  p_assistant_name text DEFAULT NULL,
  p_bizum_phone text DEFAULT NULL,
  p_bizum_name text DEFAULT NULL
)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = ''
AS $$
DECLARE
  tenant uuid := public.ui_settings_editor_tenant();
BEGIN
  IF p_grace_period_minutes IS NULL AND p_assistant_name IS NULL
     AND p_bizum_phone IS NULL AND p_bizum_name IS NULL THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;
  IF (p_grace_period_minutes IS NOT NULL AND p_grace_period_minutes NOT BETWEEN 0 AND 240)
     OR char_length(COALESCE(p_assistant_name, '')) > 24 THEN
    RAISE EXCEPTION 'settings_invalid' USING ERRCODE = '22023';
  END IF;
  UPDATE public.tenants AS t
  SET grace_period_minutes = COALESCE(p_grace_period_minutes, t.grace_period_minutes),
      assistant_name = CASE WHEN p_assistant_name IS NULL THEN t.assistant_name
                            ELSE NULLIF(btrim(p_assistant_name), '') END,
      bizum_phone = CASE WHEN p_bizum_phone IS NULL THEN t.bizum_phone
                         ELSE NULLIF(btrim(p_bizum_phone), '') END,
      bizum_name = CASE WHEN p_bizum_name IS NULL THEN t.bizum_name
                        ELSE NULLIF(btrim(p_bizum_name), '') END
  WHERE t.id = tenant;
  RETURN tenant;
END;
$$;

REVOKE ALL ON FUNCTION public.ui_update_tenant_settings(int, text, text, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.ui_update_tenant_settings(int, text, text, text) TO authenticated;

NOTIFY pgrst, 'reload schema';
