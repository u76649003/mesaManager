import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  GENERIC_MESSAGE,
  NETWORK_MESSAGE,
  SESSION_EXPIRED_MESSAGE,
  WAITER_ACTIVE_MESSAGE,
  settingsErrorKind,
  settingsErrorMessage,
  type SettingsArea,
} from './settingsErrors';

// Formas reales que devuelve supabase-js (PostgrestError) para las RPC de 20261230030000.
const forbidden = { code: '42501', message: 'settings_forbidden', details: null, hint: null };
const invalid = { code: '22023', message: 'settings_invalid', details: null, hint: null };
const roomInUse = { code: 'PT409', message: 'room_in_use', details: null, hint: null };
const AREAS: SettingsArea[] = ['ajustes', 'personal', 'plano', 'importador'];
const RAW = /settings_forbidden|settings_invalid|room_in_use|waiter_active|table_in_use|table_invalid|42501|22023|PT409|PGRST|jwt/i;

test('settings_forbidden / 42501 → sin permiso, con el texto de cada pantalla', () => {
  assert.equal(settingsErrorMessage(forbidden, 'personal'),
    'No tienes permiso para gestionar el personal. Solo el propietario o un encargado pueden hacerlo.');
  assert.match(settingsErrorMessage(forbidden, 'ajustes'), /^No tienes permiso para cambiar los ajustes del restaurante\./);
  assert.match(settingsErrorMessage(forbidden, 'plano'), /^No tienes permiso para editar el plano\./);
  assert.match(settingsErrorMessage(forbidden, 'importador'), /^No tienes permiso para importar planos\./);
  // Solo el código, solo el texto, o el 403 de PostgREST: lo mismo.
  assert.equal(settingsErrorKind({ code: '42501', message: 'permission denied for table waiters' }), 'forbidden');
  assert.equal(settingsErrorKind(new Error('settings_forbidden')), 'forbidden');
  assert.equal(settingsErrorKind({ message: 'x', status: 403 }), 'forbidden');
  assert.equal(settingsErrorKind({ code: '42501', message: 'group_forbidden' }), 'forbidden');
});

test('settings_invalid / 22023 y claves desconocidas → revisar datos', () => {
  assert.match(settingsErrorMessage(invalid, 'personal'), /^Revisa los datos: el nombre es obligatorio/);
  assert.equal(settingsErrorMessage(invalid, 'ajustes'), 'Revisa los datos: hay algún valor no válido.');
  assert.equal(settingsErrorKind({ code: '22023', message: 'otro texto' }), 'invalid');
  assert.equal(settingsErrorKind({ code: '22023', message: 'table_invalid' }), 'invalid');
  assert.equal(settingsErrorKind({ code: '22P02', message: 'invalid input syntax for type uuid' }), 'invalid');
  assert.equal(settingsErrorKind({ code: '23514', message: 'violates check constraint' }), 'invalid');
});

test('room_in_use / PT409 y códigos del plano', () => {
  assert.equal(settingsErrorMessage(roomInUse, 'ajustes'), 'No se puede eliminar el salón: tiene reservas o mesas ocupadas.');
  // PT409 sin texto conocido: genérico, no se atribuye al salón.
  assert.equal(settingsErrorKind({ code: 'PT409', message: '' }), 'in_use');
  assert.equal(settingsErrorMessage({ code: 'PT409', message: 'otro' }, 'personal'), 'No se puede eliminar porque está en uso.');
  assert.equal(settingsErrorMessage({ code: 'PT409', message: 'table_in_use' }, 'plano'), 'La mesa está ocupada o tiene reservas pendientes.');
  assert.equal(settingsErrorMessage({ message: 'table_has_seated_reservation' }, 'plano'), 'La mesa tiene una reserva sentada: termínala primero.');
  assert.equal(settingsErrorMessage({ message: 'table_transition_rejected' }, 'plano'), 'La mesa ya no está en ese estado. Recarga el plano.');
});

test('waiter_active (409 de ui_delete_waiter, #73) → dar de baja antes de eliminar', () => {
  const active = {
    code: 'PT409', message: 'waiter_active', details: null,
    hint: 'Da de baja al camarero (is_active = false) antes de borrarlo',
  };
  assert.equal(settingsErrorKind(active), 'waiter_active');
  assert.equal(settingsErrorMessage(active, 'personal'), 'Da de baja al camarero antes de eliminarlo.');
  assert.equal(WAITER_ACTIVE_MESSAGE, 'Da de baja al camarero antes de eliminarlo.');
  assert.equal(settingsErrorMessage({ message: 'waiter_active', status: 409 }, 'personal'), WAITER_ACTIVE_MESSAGE);
});

test('sesión caducada, red y desconocido', () => {
  assert.equal(settingsErrorMessage({ code: 'PGRST301', message: 'JWT expired' }, 'ajustes'), SESSION_EXPIRED_MESSAGE);
  assert.equal(settingsErrorMessage({ message: 'x', status: 401 }, 'plano'), SESSION_EXPIRED_MESSAGE);
  assert.equal(settingsErrorMessage(new TypeError('Failed to fetch'), 'personal'), NETWORK_MESSAGE);
  assert.equal(settingsErrorMessage({ message: 'TypeError: fetch failed' }, 'ajustes'), NETWORK_MESSAGE);
  assert.equal(settingsErrorMessage({ code: 'XX000', message: 'internal error: boom' }, 'ajustes'), GENERIC_MESSAGE);
  assert.equal(settingsErrorMessage(null, 'personal'), GENERIC_MESSAGE);
  assert.equal(settingsErrorMessage(undefined, 'plano'), GENERIC_MESSAGE);
  assert.equal(settingsErrorMessage('settings_forbidden', 'personal').startsWith('No tienes permiso'), true);
});

test('nunca se muestra el código crudo', () => {
  const samples: unknown[] = [forbidden, invalid, roomInUse, { code: 'PT409', message: 'table_in_use' },
    { code: 'PT409', message: 'waiter_active' },
    { code: 'PGRST301', message: 'JWT expired' }, { code: 'XX000', message: 'settings_whatever 42501' },
    { code: '42P01', message: 'relation "x" does not exist' }, new Error('PGRST116'), {}, 42];
  for (const area of AREAS) {
    for (const sample of samples) {
      const message = settingsErrorMessage(sample, area);
      assert.doesNotMatch(message, RAW, `${area}: ${message}`);
      assert.ok(message.length > 10);
    }
  }
});
