import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  MSG_LOGIN_GENERIC,
  MSG_LOGIN_INVALID,
  MSG_LOGIN_NOT_CONFIRMED,
  MSG_LOGIN_RATE_LIMIT,
  loginErrorMessage,
} from './loginErrors';

// Texto técnico de Supabase Auth que nunca debe llegar al formulario.
const RAW = /not confirmed|invalid login|credentials|rate limit|security purposes|banned|fetch failed/i;

test('#85: «Email not confirmed» → pide confirmar el correo, en español', () => {
  const byCode = loginErrorMessage({ code: 'email_not_confirmed', message: 'Email not confirmed', status: 400 });
  assert.equal(byCode, MSG_LOGIN_NOT_CONFIRMED);
  assert.equal(loginErrorMessage({ message: 'Email not confirmed' }), MSG_LOGIN_NOT_CONFIRMED);
  assert.doesNotMatch(byCode, RAW);
});

test('credenciales inválidas → correo o contraseña incorrectos', () => {
  assert.equal(loginErrorMessage({ code: 'invalid_credentials', message: 'Invalid login credentials', status: 400 }), MSG_LOGIN_INVALID);
  assert.equal(loginErrorMessage({ message: 'Invalid login credentials' }), MSG_LOGIN_INVALID);
});

test('límite de intentos → esperar', () => {
  assert.equal(loginErrorMessage({ code: 'over_request_rate_limit', message: 'Request rate limit reached', status: 429 }), MSG_LOGIN_RATE_LIMIT);
  assert.equal(loginErrorMessage({ message: 'For security purposes, you can only request this after 5 seconds.' }), MSG_LOGIN_RATE_LIMIT);
});

test('cuenta bloqueada y validación → mensajes propios', () => {
  assert.match(loginErrorMessage({ code: 'user_banned', message: 'User is banned' }), /bloqueada/);
  assert.match(loginErrorMessage({ code: 'validation_failed', message: 'missing email or phone' }), /Revisa/);
});

test('cualquier otro error (o null) → genérico, nunca el texto en bruto', () => {
  assert.equal(loginErrorMessage({ message: 'fetch failed' }), MSG_LOGIN_GENERIC);
  assert.equal(loginErrorMessage(null), MSG_LOGIN_GENERIC);
  for (const err of [
    { code: 'email_not_confirmed', message: 'Email not confirmed' },
    { message: 'Invalid login credentials' },
    { message: 'Request rate limit reached', status: 429 },
    { code: 'user_banned', message: 'User is banned' },
    { message: 'fetch failed' },
  ]) {
    assert.doesNotMatch(loginErrorMessage(err), RAW);
  }
});
