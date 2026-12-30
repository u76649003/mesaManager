// URL base pública de la web (H5). El origen de la petición no es fiable detrás de un proxy o
// en el servidor de producción (puede llegar como localhost), y Google exige que el redirect_uri
// del inicio y del callback coincidan exactamente con el registrado. Orden:
//   1. NEXT_PUBLIC_SITE_URL, 2. NEXT_PUBLIC_APP_URL (ya usada en pagos y facturación),
//   3. el origen de la petición solo si es local (localhost, 127.0.0.1, ::1), para no romper el
//      desarrollo sin configuración,
//   4. el dominio de producción por defecto (el mismo que usa src/app/actions/payments.ts).

export const DEFAULT_SITE_URL = 'https://mesa-manager.vercel.app';

const LOCAL_HOSTS = new Set(['localhost', '127.0.0.1', '[::1]']);

function isLocalHost(hostname: string): boolean {
  return LOCAL_HOSTS.has(hostname) || hostname.endsWith('.localhost');
}

/** Origen (sin barra final) de una URL configurada válida; null si falta o no es http(s). */
export function configuredOrigin(value: string | undefined | null): string | null {
  const raw = value?.trim();
  if (!raw) return null;
  try {
    const url = new URL(raw);
    if (url.protocol === 'https:') return url.origin;
    // http solo para servidores locales: en producción OAuth exige https.
    if (url.protocol === 'http:' && isLocalHost(url.hostname)) return url.origin;
  } catch {
    // valor mal escrito: se ignora y se usa el siguiente
  }
  return null;
}

type SiteEnv = Record<string, string | undefined>;

export function siteOrigin(requestUrl: string, env: SiteEnv = process.env): string {
  const configured = configuredOrigin(env.NEXT_PUBLIC_SITE_URL) ?? configuredOrigin(env.NEXT_PUBLIC_APP_URL);
  if (configured) return configured;
  try {
    const request = new URL(requestUrl);
    if (isLocalHost(request.hostname)) return request.origin;
  } catch {
    // petición sin URL válida: dominio por defecto
  }
  return DEFAULT_SITE_URL;
}

export const GOOGLE_CALLBACK_PATH = '/api/auth/google/callback';

export function googleRedirectUri(requestUrl: string, env?: SiteEnv): string {
  return `${siteOrigin(requestUrl, env)}${GOOGLE_CALLBACK_PATH}`;
}
