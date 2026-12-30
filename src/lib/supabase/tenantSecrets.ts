import { createClient } from '@/lib/supabase/server';
import { createAdminClient } from '@/lib/supabase/admin';

// Lectura de secretos del restaurante SOLO en servidor (H2): authenticated no puede leer
// smtp_pass, stripe_secret_key, gemini_api_key ni los tokens de Google (20261230040000).
// Se comprueba con la sesión del usuario que pertenece al restaurante (activo y, si se pide,
// owner/manager) y después se lee con service_role. Sin sesión válida devuelve null, como
// antes hacía la RLS: el llamante usa su alternativa (SMTP o clave del entorno, o simulación).
export async function readTenantSecrets<K extends string>(
  tenantId: string | null | undefined,
  columns: readonly K[],
  options: { editorsOnly?: boolean } = {},
): Promise<Record<K, unknown> | null> {
  if (!tenantId) return null;
  const supabase = await createClient();
  const { data: { user } } = await supabase.auth.getUser();
  if (!user) return null;
  const { data: profile } = await supabase
    .from('user_profiles')
    .select('tenant_id, role, is_active')
    .eq('id', user.id)
    .single();
  if (!profile || !profile.is_active || profile.tenant_id !== tenantId) return null;
  if (options.editorsOnly && !['owner', 'manager'].includes(profile.role)) return null;
  const { data } = await createAdminClient()
    .from('tenants')
    .select(columns.join(', '))
    .eq('id', tenantId)
    .single();
  return (data as Record<K, unknown> | null) ?? null;
}
