import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  resolveReservationTables,
  sanitizeReservationUpdate,
  tableFieldsForUpdate,
} from './reservationTables';

// Datos ficticios. Reserva con las mesas unidas M3+M4 (grupo g34) en el salón r1.
const reservation = { id: 'res1', group_id: 'g34', table_id: undefined, room_id: 'r1' };
const groups = [{ id: 'g34', member_table_ids: ['m3', 'm4'] }];

/**
 * Lo que hace ReservationModal al pulsar "Actualizar reserva" sin tocar las mesas,
 * con los grupos que haya en la store del plano en ese momento.
 */
function editWithoutTouchingTables(storeGroups: typeof groups) {
  const initial = resolveReservationTables(reservation, storeGroups);
  const selected = initial ?? [];
  const groupId = selected.length > 1 ? reservation.group_id : undefined;
  const tableId = selected.length === 1 ? selected[0] : undefined;
  const fields = tableFieldsForUpdate({ touched: false, tableId, groupId, roomId: selected.length ? 'r1' : undefined });
  return sanitizeReservationUpdate({ guest_name: 'Cliente Ficticio Editado', time: '14:30', ...fields });
}

test('F1: Agenda abierta por URL (store del plano vacía al montar) no quita las mesas al editar', () => {
  const payload = editWithoutTouchingTables([]);
  assert.equal('table_id' in payload, false, 'no debe enviar table_id');
  assert.equal('group_id' in payload, false, 'no debe enviar group_id');
  assert.equal('room_id' in payload, false, 'no debe enviar room_id');
  assert.equal(payload.guest_name, 'Cliente Ficticio Editado');
});

test('F1: con la store cargada tampoco reenvía las mesas si no se tocaron', () => {
  const payload = editWithoutTouchingTables(groups);
  assert.equal('table_id' in payload, false);
  assert.equal('group_id' in payload, false);
});

test('unión no cargada: la selección inicial es desconocida (null), no vacía', () => {
  assert.equal(resolveReservationTables(reservation, []), null);
  assert.deepEqual(resolveReservationTables(reservation, groups), ['m3', 'm4']);
  assert.deepEqual(resolveReservationTables({ table_id: 'm1' }, []), ['m1']);
  assert.deepEqual(resolveReservationTables({}, []), []);
});

test('si el usuario elige "Sin mesa" a propósito, se envía null', () => {
  const fields = tableFieldsForUpdate({ touched: true });
  assert.deepEqual(sanitizeReservationUpdate({ ...fields }), { table_id: null, group_id: null, room_id: null });
});

test('si el usuario elige otra mesa, se envía', () => {
  const fields = tableFieldsForUpdate({ touched: true, tableId: 'm1', roomId: 'r1' });
  assert.deepEqual(sanitizeReservationUpdate({ ...fields }), { table_id: 'm1', group_id: null, room_id: 'r1' });
});

test('sanitize: undefined no viaja (el servidor conserva el valor); cadena vacía es null', () => {
  const out = sanitizeReservationUpdate({ status: 'seated', table_id: undefined, waiter_id: '', room: { id: 'x' } });
  assert.deepEqual(out, { status: 'seated', waiter_id: null });
});
