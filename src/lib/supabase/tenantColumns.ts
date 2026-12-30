// Columnas de public.tenants. Las secretas nunca se leen con la sesión del usuario: tras la puerta
// 20261230040000, authenticated solo tiene SELECT por columna sobre TENANT_PUBLIC_COLUMNS
// (20261230030000). Un select('*') sobre tenants falla con 42501.
// Los servidores que necesitan un secreto lo leen con service_role tras comprobar el restaurante
// (src/lib/supabase/tenantSecrets.ts). La UI solo recibe si están configurados (ui_get_settings).
export const TENANT_SECRET_COLUMNS = [
  'smtp_pass', 'stripe_secret_key', 'gemini_api_key', 'google_access_token', 'google_refresh_token',
] as const;

export const TENANT_PUBLIC_COLUMNS = [
  'id', 'name', 'slug', 'logo_url', 'timezone', 'phone', 'address', 'city', 'country',
  'stripe_customer_id', 'stripe_subscription_id', 'subscription_plan', 'subscription_status', 'subscription_ends_at',
  'default_reservation_duration', 'max_party_size', 'created_at', 'updated_at', 'grace_period_minutes',
  'smtp_host', 'smtp_port', 'smtp_user', 'smtp_from', 'stripe_publishable_key', 'google_token_expiry', 'google_email',
  'assistant_name', 'assistant_enabled', 'bizum_phone', 'bizum_name',
].join(', ');
