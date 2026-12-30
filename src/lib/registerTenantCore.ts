// Flujo de alta de restaurante (/register) sin dependencias de Next, para poder probarlo con
// clientes falsos. La server action registerTenant (src/app/actions/auth.ts) solo añade la
// redirección final.
//
// F3 / issue #81: con la confirmación de correo activa en Supabase Auth, auth.signUp NO falla
// para un correo ya registrado y confirmado: devuelve un usuario ofuscado (identities = []) con
// un id que no existe en auth.users. Antes se creaba el tenant con ese id, fallaba el perfil por
// user_profiles_id_fkey, se borraba el tenant y se mostraba el error de Postgres en bruto.
// Además, si el correo existía pero sin confirmar (repetir el registro antes de confirmar),
// signUp devolvía el usuario real; el perfil fallaba por clave duplicada y la limpieza hacía
// deleteUser sobre ese usuario real, que por ON DELETE CASCADE borraba también su perfil y
// dejaba huérfano el restaurante del primer registro.

import { tenantErrorMessage } from './formErrors';

type ErrorLike = { code?: string; message?: string; status?: number } | null | undefined;

// Tipado mínimo y estructural: vale para SupabaseClient y para los dobles de los tests.
/* eslint-disable @typescript-eslint/no-explicit-any */
export type RegisterDeps = {
  /** Cliente con la sesión del visitante (anon + cookies). */
  supabase: any;
  /** Cliente service role. */
  admin: any;
};
/* eslint-enable @typescript-eslint/no-explicit-any */

export type RegisterInput = {
  email: string;
  password: string;
  restaurantName: string;
  restaurantSlug: string;
  ownerName: string;
};

export type RegisterResult =
  | { error: string }
  /** Alta hecha, pero hay que confirmar el correo antes de iniciar sesión. */
  | { notice: string }
  /** Alta hecha y sesión iniciada: la action redirige a /. */
  | { ok: true };

export const MSG_EMAIL_EXISTS =
  'Ese correo ya está registrado. Inicia sesión con él o usa otro correo para dar de alta un restaurante nuevo.';
export const MSG_EMAIL_PENDING =
  'Ese correo ya tiene un registro pendiente de confirmar. Revisa tu bandeja de entrada (y el spam) y pulsa el enlace de confirmación; después inicia sesión.';
export const MSG_CONFIRM_EMAIL =
  'Restaurante creado. Te hemos enviado un correo de confirmación: pulsa el enlace que contiene y después inicia sesión.';
export const MSG_PROFILE_ERROR = 'No se pudo crear tu usuario. Vuelve a intentarlo.';

/** Mensaje legible para errores de auth.signUp; nunca devuelve el texto técnico en inglés. */
export function signUpErrorMessage(error: ErrorLike): string {
  const code = error?.code || '';
  const message = (error?.message || '').toLowerCase();
  if (code === 'user_already_exists' || code === 'email_exists' || message.includes('already registered')) {
    return MSG_EMAIL_EXISTS;
  }
  if (code === 'weak_password' || message.includes('password should')) {
    return 'La contraseña es demasiado débil. Usa al menos 6 caracteres.';
  }
  if (code === 'email_address_invalid' || (message.includes('email') && message.includes('invalid'))) {
    return 'El correo no es válido. Revisa que esté bien escrito.';
  }
  if (code === 'over_email_send_rate_limit' || code === 'over_request_rate_limit' || error?.status === 429 || message.includes('security purposes') || message.includes('rate limit')) {
    return 'Demasiados intentos seguidos. Espera un minuto y vuelve a intentarlo.';
  }
  if (code === 'signup_disabled' || message.includes('signups not allowed')) {
    return 'El registro de nuevos usuarios está desactivado.';
  }
  return 'No se pudo registrar el usuario. Vuelve a intentarlo.';
}

/**
 * Supabase ofusca el usuario cuando el correo ya existe y la confirmación está activa:
 * devuelve un usuario sin identidades (identities = []) que no está en auth.users.
 */
export function isObfuscatedExistingUser(user: { identities?: unknown[] | null } | null | undefined): boolean {
  return Array.isArray(user?.identities) && user.identities.length === 0;
}

export async function registerTenantCore(deps: RegisterDeps, input: RegisterInput): Promise<RegisterResult> {
  const { supabase, admin } = deps;
  const { email, password, restaurantName, restaurantSlug, ownerName } = input;

  // 1. Alta del usuario en Supabase Auth
  const { data: authData, error: authError } = await supabase.auth.signUp({ email, password });

  if (authError || !authData?.user) {
    return { error: signUpErrorMessage(authError) };
  }

  // Correo ya registrado y confirmado: no se toca la base de datos.
  if (isObfuscatedExistingUser(authData.user)) {
    return { error: MSG_EMAIL_EXISTS };
  }

  const userId: string = authData.user.id;
  const needsConfirmation = !authData.session;

  // Correo ya registrado sin confirmar: signUp devuelve el usuario real. Si ya tiene perfil
  // (primer registro completo), no se crea otro restaurante ni se borra nada.
  const { data: existingProfile, error: existingError } = await admin
    .from('user_profiles')
    .select('id')
    .eq('id', userId)
    .maybeSingle();

  if (existingError) {
    console.error('Error comprobando el perfil existente:', existingError);
    return { error: MSG_PROFILE_ERROR };
  }
  if (existingProfile) {
    return { error: needsConfirmation ? MSG_EMAIL_PENDING : MSG_EMAIL_EXISTS };
  }

  // 2. Tenant y perfil con el cliente admin (aún no hay RLS que lo permita)
  const { data: tenantData, error: tenantError } = await admin
    .from('tenants')
    .insert({
      name: restaurantName,
      slug: restaurantSlug,
      timezone: 'Europe/Madrid',
      subscription_plan: 'trial',
      subscription_status: 'active',
    })
    .select()
    .single();

  if (tenantError || !tenantData) {
    // Solo se borra el usuario recién creado, que aún no tiene perfil (comprobado arriba).
    await admin.auth.admin.deleteUser(userId);
    console.error('Error creating tenant:', tenantError);
    return { error: tenantErrorMessage(tenantError) };
  }

  const { error: profileError } = await admin.from('user_profiles').insert({
    id: userId,
    tenant_id: tenantData.id,
    role: 'owner',
    full_name: ownerName,
    is_active: true,
  });

  if (profileError) {
    console.error('Error creating user profile:', profileError);
    await admin.from('tenants').delete().eq('id', tenantData.id);
    // Carrera (otro registro creó el perfil entre la comprobación y el insert): no borrar al
    // usuario, porque el CASCADE se llevaría el perfil del otro registro.
    if (profileError.code !== '23505') {
      await admin.auth.admin.deleteUser(userId);
    }
    return { error: profileError.code === '23505' ? (needsConfirmation ? MSG_EMAIL_PENDING : MSG_EMAIL_EXISTS) : MSG_PROFILE_ERROR };
  }

  // 3. Sala, tipos de mesa, mesas y turnos por defecto
  await provisionDefaults(admin, tenantData.id);

  if (needsConfirmation) {
    // Con la confirmación activa no hay sesión hasta confirmar: signInWithPassword fallaría con
    // "Email not confirmed" y la redirección a / acabaría en /login sin explicación.
    return { notice: MSG_CONFIRM_EMAIL };
  }

  // Sin confirmación: asegura las cookies de sesión.
  await supabase.auth.signInWithPassword({ email, password });
  return { ok: true };
}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
async function provisionDefaults(admin: any, tenantId: string): Promise<void> {
  const { data: roomData, error: roomError } = await admin
    .from('rooms')
    .insert({
      tenant_id: tenantId,
      name: 'Salón Principal',
      canvas_width: 1200,
      canvas_height: 800,
      background_color: '#0f172a',
      is_active: true,
      sort_order: 1,
    })
    .select()
    .single();

  if (!roomError && roomData) {
    const { data: tableTypes, error: typesError } = await admin
      .from('table_types')
      .insert([
        { tenant_id: tenantId, name: 'Redonda 2', shape: 'circle', capacity: 2, width: 70, height: 70, color: '#6366f1' },
        { tenant_id: tenantId, name: 'Cuadrada 4', shape: 'square', capacity: 4, width: 85, height: 85, color: '#3b82f6' },
        { tenant_id: tenantId, name: 'Rectangular 6', shape: 'rectangle', capacity: 6, width: 130, height: 80, color: '#10b981' },
        { tenant_id: tenantId, name: 'Redonda 4', shape: 'circle', capacity: 4, width: 90, height: 90, color: '#f59e0b' },
        { tenant_id: tenantId, name: 'Gran Mesa 8', shape: 'rectangle', capacity: 8, width: 160, height: 85, color: '#ef4444' },
      ])
      .select();

    if (!typesError && tableTypes) {
      const typeId = (name: string) => tableTypes.find((t: { name: string; id: string }) => t.name === name)?.id;
      const typeRedonda2 = typeId('Redonda 2');
      const typeCuadrada4 = typeId('Cuadrada 4');
      const typeRectangular6 = typeId('Rectangular 6');
      const typeRedonda4 = typeId('Redonda 4');
      const typeGranMesa8 = typeId('Gran Mesa 8');

      await admin.from('tables').insert([
        { room_id: roomData.id, table_type_id: typeCuadrada4, label: 'M1', position_x: 80, position_y: 80, status: 'available' },
        { room_id: roomData.id, table_type_id: typeCuadrada4, label: 'M2', position_x: 230, position_y: 80, status: 'available' },
        { room_id: roomData.id, table_type_id: typeRectangular6, label: 'M3', position_x: 400, position_y: 80, status: 'available' },
        { room_id: roomData.id, table_type_id: typeRedonda2, label: 'M4', position_x: 80, position_y: 240, status: 'available' },
        { room_id: roomData.id, table_type_id: typeRedonda2, label: 'M5', position_x: 230, position_y: 240, status: 'available' },
        { room_id: roomData.id, table_type_id: typeRedonda4, label: 'M6', position_x: 400, position_y: 240, status: 'available' },
        { room_id: roomData.id, table_type_id: typeCuadrada4, label: 'M7', position_x: 580, position_y: 80, status: 'available' },
        { room_id: roomData.id, table_type_id: typeGranMesa8, label: 'M8', position_x: 580, position_y: 240, status: 'available' },
      ]);
    }
  }

  await admin.from('shifts').insert([
    { tenant_id: tenantId, name: 'Mediodía', start_time: '13:00:00', end_time: '16:30:00', days_of_week: [1, 2, 3, 4, 5, 6, 7], color: '#f59e0b', is_active: true, sort_order: 1 },
    { tenant_id: tenantId, name: 'Noche', start_time: '20:00:00', end_time: '00:00:00', days_of_week: [1, 2, 3, 4, 5, 6, 7], color: '#6366f1', is_active: true, sort_order: 2 },
  ]);
}
