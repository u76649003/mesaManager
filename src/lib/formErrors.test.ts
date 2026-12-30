import { test } from 'node:test';
import assert from 'node:assert/strict';
import { tenantErrorMessage, updateErrorMessage } from './formErrors';

const RAW = /capacity|duplicate key|tenants_slug_key|23505|P0001|violates/;

test('editar reserva: capacity del disparador → plazas insuficientes (O-4)', () => {
  const msg = updateErrorMessage({ code: 'P0001', message: 'capacity' });
  assert.equal(msg, 'Las mesas asignadas no tienen plazas suficientes para esas personas. Elige otra mesa o reduce las personas.');
  assert.doesNotMatch(msg, RAW);
});

test('editar reserva: los casos previos siguen igual y el resto es genérico', () => {
  assert.equal(updateErrorMessage({ message: 'table_conflict' }), 'La mesa ya está reservada a esa hora. Elige otra mesa u otra hora.');
  assert.equal(updateErrorMessage({ code: '22023', message: 'reservation_invalid' }), 'Revisa los datos de la reserva: hay algún valor no válido.');
  assert.equal(updateErrorMessage({ code: '42501', message: 'reservation_forbidden' }), 'No tienes permiso para modificar esta reserva.');
  assert.equal(updateErrorMessage({ code: 'XX000', message: 'internal boom' }), 'No se pudo actualizar la reserva. Vuelve a intentarlo.');
  assert.equal(updateErrorMessage(null), 'No se pudo actualizar la reserva. Vuelve a intentarlo.');
  // «capacity» solo como palabra: un texto que la contiene dentro de otra no cuenta.
  assert.equal(updateErrorMessage({ message: 'overcapacityx' }), 'No se pudo actualizar la reserva. Vuelve a intentarlo.');
});

test('/register: slug repetido → mensaje legible (O-5)', () => {
  const msg = tenantErrorMessage({
    code: '23505',
    message: 'duplicate key value violates unique constraint "tenants_slug_key"',
  });
  assert.equal(msg, 'Ya existe un restaurante con esa dirección web (slug). Elige otra.');
  assert.doesNotMatch(msg, RAW);
  assert.equal(tenantErrorMessage({ code: '23505' }), 'Ya existe un restaurante con esa dirección web (slug). Elige otra.');
  assert.equal(tenantErrorMessage({ code: '23505', message: 'duplicate key value violates unique constraint "tenants_pkey"' }), 'Ya existe un restaurante con esos datos.');
  assert.equal(tenantErrorMessage({ code: '08006', message: 'connection failure' }), 'No se pudo crear el restaurante. Vuelve a intentarlo.');
  assert.equal(tenantErrorMessage(undefined), 'No se pudo crear el restaurante. Vuelve a intentarlo.');
});
