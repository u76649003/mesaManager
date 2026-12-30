import { test } from 'node:test';
import assert from 'node:assert/strict';
import { configuredOrigin, DEFAULT_SITE_URL, googleRedirectUri, siteOrigin } from './siteUrl';

const PROD = 'https://mesa.example.com';

test('la URL configurada manda sobre el origen de la petición (H5)', () => {
  // El servidor de producción recibe la petición como localhost: se ignora.
  assert.equal(siteOrigin('http://localhost:3000/api/auth/google/callback?code=x', { NEXT_PUBLIC_SITE_URL: PROD }), PROD);
  assert.equal(siteOrigin('https://otro.vercel.app/x', { NEXT_PUBLIC_SITE_URL: `${PROD}/` }), PROD);
  assert.equal(siteOrigin('http://localhost:3000/x', { NEXT_PUBLIC_SITE_URL: `${PROD}/ruta?q=1` }), PROD);
});

test('NEXT_PUBLIC_SITE_URL antes que NEXT_PUBLIC_APP_URL; APP_URL si falta SITE_URL', () => {
  assert.equal(siteOrigin('http://localhost/x', { NEXT_PUBLIC_SITE_URL: PROD, NEXT_PUBLIC_APP_URL: 'https://app.example.com' }), PROD);
  assert.equal(siteOrigin('http://localhost/x', { NEXT_PUBLIC_APP_URL: 'https://app.example.com' }), 'https://app.example.com');
  assert.equal(siteOrigin('http://localhost/x', { NEXT_PUBLIC_SITE_URL: '  ', NEXT_PUBLIC_APP_URL: 'https://app.example.com' }), 'https://app.example.com');
});

test('sin configuración: local sigue funcionando con su origen', () => {
  assert.equal(siteOrigin('http://localhost:3000/api/auth/google', {}), 'http://localhost:3000');
  assert.equal(siteOrigin('http://127.0.0.1:3627/api/auth/google', {}), 'http://127.0.0.1:3627');
  assert.equal(siteOrigin('http://[::1]:3000/x', {}), 'http://[::1]:3000');
});

test('sin configuración y host no local: dominio por defecto, nunca el host de la petición', () => {
  assert.equal(siteOrigin('https://evil.example/x', {}), DEFAULT_SITE_URL);
  assert.equal(siteOrigin('http://10.0.0.5:3000/x', {}), DEFAULT_SITE_URL);
  assert.equal(siteOrigin('no-es-una-url', {}), DEFAULT_SITE_URL);
});

test('valores configurados inválidos se ignoran', () => {
  assert.equal(configuredOrigin('mesa.example.com'), null);
  assert.equal(configuredOrigin('ftp://mesa.example.com'), null);
  assert.equal(configuredOrigin('javascript:alert(1)'), null);
  // http solo para local; en producción OAuth exige https.
  assert.equal(configuredOrigin('http://mesa.example.com'), null);
  assert.equal(configuredOrigin('http://localhost:3000'), 'http://localhost:3000');
  assert.equal(siteOrigin('http://localhost:3000/x', { NEXT_PUBLIC_SITE_URL: 'http://mesa.example.com', NEXT_PUBLIC_APP_URL: PROD }), PROD);
});

test('el redirect_uri del inicio y del callback es el mismo', () => {
  const env = { NEXT_PUBLIC_SITE_URL: PROD };
  const start = googleRedirectUri('http://localhost:3000/api/auth/google?tenant_id=t', env);
  const callback = googleRedirectUri('http://127.0.0.1:3000/api/auth/google/callback?code=c&state=t', env);
  assert.equal(start, `${PROD}/api/auth/google/callback`);
  assert.equal(callback, start);
});
