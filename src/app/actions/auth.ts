'use server';

import { createClient } from '@/lib/supabase/server';
import { createAdminClient } from '@/lib/supabase/admin';
import { TENANT_PUBLIC_COLUMNS } from '@/lib/supabase/tenantColumns';
import { revalidatePath } from 'next/cache';
import { redirect } from 'next/navigation';
import { registerTenantCore, type RegisterResult } from '@/lib/registerTenantCore';
import { loginErrorMessage } from '@/lib/loginErrors';

export async function login(state: any, formData: FormData) {
  const email = formData.get('email') as string;
  const password = formData.get('password') as string;

  if (!email || !password) {
    return { error: 'El correo y la contraseña son requeridos.' };
  }

  const supabase = await createClient();
  const { error } = await supabase.auth.signInWithPassword({ email, password });

  if (error) {
    return { error: loginErrorMessage(error) };
  }

  revalidatePath('/', 'layout');
  redirect('/');
}

export async function logout() {
  const supabase = await createClient();
  await supabase.auth.signOut();
  revalidatePath('/', 'layout');
  redirect('/login');
}

export async function registerTenant(state: any, formData: FormData) {
  const email = formData.get('email') as string;
  const password = formData.get('password') as string;
  const restaurantName = formData.get('restaurantName') as string;
  const restaurantSlug = formData.get('restaurantSlug') as string;
  const ownerName = formData.get('ownerName') as string;

  if (!email || !password || !restaurantName || !restaurantSlug || !ownerName) {
    return { error: 'Todos los campos son obligatorios.' };
  }

  let result: RegisterResult;
  try {
    const supabase = await createClient();
    const admin = createAdminClient();
    result = await registerTenantCore(
      { supabase, admin },
      { email, password, restaurantName, restaurantSlug, ownerName },
    );
  } catch (err) {
    console.error("CRITICAL ERROR IN REGISTRATION FLOW:", err);
    return { error: 'Ocurrió un error inesperado durante el registro. Vuelve a intentarlo.' };
  }

  // Error o aviso (p. ej. confirmar el correo): se muestra en el formulario.
  if (!('ok' in result)) return result;

  revalidatePath('/', 'layout');
  redirect('/');
}

export async function getCurrentUserSession() {
  try {
    const supabase = await createClient();
    const { data: { user } } = await supabase.auth.getUser();

    if (!user) return null;

    // Fetch user profile
    const { data: profile } = await supabase
      .from('user_profiles')
      .select('*')
      .eq('id', user.id)
      .single();

    if (!profile) return { user, profile: null, tenant: null };

    // Fetch tenant details
    const { data: tenant } = await supabase
      .from('tenants')
      .select(TENANT_PUBLIC_COLUMNS) // H2: nunca secretos hacia el cliente
      .eq('id', profile.tenant_id)
      .single();

    return {
      user,
      profile,
      tenant,
    };
  } catch {
    return null;
  }
}
