// Mensajes en español para los errores de signInWithPassword en /login (issue #85).
// Nunca devuelve el texto técnico en inglés de Supabase Auth.

type ErrorLike = { code?: string; message?: string; status?: number } | null | undefined;

export const MSG_LOGIN_NOT_CONFIRMED =
  'Confirma tu correo antes de iniciar sesión: pulsa el enlace del correo de confirmación que te enviamos (revisa también el spam).';
export const MSG_LOGIN_INVALID = 'Correo o contraseña incorrectos.';
export const MSG_LOGIN_RATE_LIMIT = 'Demasiados intentos seguidos. Espera un minuto y vuelve a intentarlo.';
export const MSG_LOGIN_GENERIC = 'No se pudo iniciar sesión. Vuelve a intentarlo.';

export function loginErrorMessage(error: ErrorLike): string {
  const code = error?.code || '';
  const message = (error?.message || '').toLowerCase();
  if (code === 'email_not_confirmed' || message.includes('email not confirmed')) {
    return MSG_LOGIN_NOT_CONFIRMED;
  }
  if (code === 'invalid_credentials' || message.includes('invalid login credentials')) {
    return MSG_LOGIN_INVALID;
  }
  if (code === 'user_banned' || message.includes('banned')) {
    return 'Esta cuenta está bloqueada. Contacta con el administrador.';
  }
  if (
    code === 'over_request_rate_limit' ||
    code === 'over_email_send_rate_limit' ||
    error?.status === 429 ||
    message.includes('rate limit') ||
    message.includes('security purposes')
  ) {
    return MSG_LOGIN_RATE_LIMIT;
  }
  if (code === 'validation_failed' || message.includes('missing email') || message.includes('invalid email')) {
    return 'Revisa el correo y la contraseña.';
  }
  return MSG_LOGIN_GENERIC;
}
