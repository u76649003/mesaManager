import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  claimIntent,
  createReservationWithRetry,
  findExactGroup,
  fingerprint,
  intentSlot,
  isKeyConflict,
  isTransient,
  matchesPayload,
  releaseIntent,
  validateDuration,
  type ReservationRequestPayload,
  type ReservationRow,
  type RpcResult,
} from './reservationRequest';

// Datos ficticios.
const base: ReservationRequestPayload = {
  guest_name: 'Cliente Prueba G56',
  party_size: 6,
  date: '2026-12-31',
  time: '14:00',
  duration_minutes: 90,
  table_id: null,
  group_id: 'g-56',
  room_id: 'room-1',
};
const opts = { requestId: 'k-1', startedAt: '2026-12-29T10:00:00.000Z' };

function memoryStore() {
  const m = new Map<string, string>();
  return {
    getItem: (k: string) => m.get(k) ?? null,
    setItem: (k: string, v: string) => void m.set(k, v),
    removeItem: (k: string) => void m.delete(k),
    size: () => m.size,
  };
}

/** Servidor simulado sin soporte de claves: inserta y comprueba solapes. */
function fakeServer(opts: { loseResponses?: number; failBefore?: number; failChecks?: number } = {}) {
  const rows: ReservationRow[] = [];
  let lose = opts.loseResponses ?? 0;
  let failBefore = opts.failBefore ?? 0;
  const keys: string[] = [];
  const rpc = async (p: Record<string, unknown>): Promise<RpcResult> => {
    keys.push(String(p.request_id));
    if (failBefore > 0) {
      failBefore--;
      return { data: null, error: { message: 'TypeError: Failed to fetch' }, status: 0 };
    }
    const body = p as ReservationRequestPayload;
    // Como el servidor actual: solo choca si hay mesa o grupo; sin mesa no hay solape.
    const overlap = (body.table_id != null || body.group_id != null) && rows.some(
      (r) => r.date === body.date && r.group_id === body.group_id && r.table_id === body.table_id && r.time.slice(0, 5) === body.time.slice(0, 5),
    );
    if (overlap) return { data: null, error: { message: 'table_conflict', code: 'P0001' }, status: 400 };
    const row: ReservationRow = { ...body, id: `r-${rows.length + 1}`, time: `${body.time}:00`, status: 'confirmed' };
    rows.push(row);
    if (lose > 0) {
      lose--;
      return { data: null, error: { message: 'TypeError: Failed to fetch' }, status: 0 };
    }
    return { data: row, error: null, status: 200 };
  };
  let failChecks = opts.failChecks ?? 0;
  let checks = 0;
  const findExisting = async () => {
    checks++;
    if (failChecks > 0) {
      failChecks--;
      throw new TypeError('Failed to fetch');
    }
    return rows.slice();
  };
  return {
    rows, rpc, findExisting, keys, sleep: async () => {},
    get checks() { return checks; },
    restoreNetwork: () => { lose = 0; failBefore = 0; failChecks = 0; },
  };
}

test('clasifica errores transitorios y de clave', () => {
  assert.equal(isTransient({ message: 'TypeError: Failed to fetch' }, 0), true);
  assert.equal(isTransient({ message: 'x', code: 'PGRST000' }, 503), true);
  assert.equal(isTransient({ message: 'table_conflict', code: 'P0001' }, 400), false);
  assert.equal(isKeyConflict({ message: 'key_reused', code: 'PT409' }, 409), true);
  assert.equal(isKeyConflict({ message: 'table_conflict' }, 409), false);
});

test('la huella ignora la clave y el orden de los campos', () => {
  assert.equal(fingerprint({ a: 1, b: 2, request_id: 'x' }), fingerprint({ b: 2, a: 1, request_id: 'y' }));
  assert.notEqual(fingerprint({ a: 1 }), fingerprint({ a: 2 }));
});

test('duración 15–720', () => {
  assert.equal(validateDuration(15), null);
  assert.equal(validateDuration(720), null);
  assert.ok(validateDuration(14));
  assert.ok(validateDuration(721));
  assert.ok(validateDuration(90.5));
});

test('alta normal: una reserva y la clave viaja en el cuerpo', async () => {
  const s = fakeServer();
  const out = await createReservationWithRetry(s, base, opts);
  assert.equal(out.kind, 'created');
  assert.equal(s.rows.length, 1);
  assert.deepEqual(s.keys, ['k-1']);
});

test('respuesta perdida: el reintento reutiliza la reserva y no duplica', async () => {
  const s = fakeServer({ loseResponses: 1 });
  const out = await createReservationWithRetry(s, base, opts);
  assert.equal(out.kind, 'created');
  assert.equal(out.kind === 'created' && out.reconciled, true);
  assert.equal(s.rows.length, 1);
});

test('sin red al principio: reintenta con la misma clave y crea una sola', async () => {
  const s = fakeServer({ failBefore: 2 });
  const out = await createReservationWithRetry(s, base, opts);
  assert.equal(out.kind, 'created');
  assert.equal(s.rows.length, 1);
  assert.deepEqual(s.keys, ['k-1', 'k-1', 'k-1']);
});

test('sin red persistente: fallo reintentable, sin reservas', async () => {
  const s = fakeServer({ failBefore: 99 });
  const out = await createReservationWithRetry(s, base, { ...opts, maxAttempts: 3 });
  assert.equal(out.kind, 'failed');
  assert.equal(out.kind === 'failed' && out.retryable, true);
  assert.equal(s.rows.length, 0);
});

test('reanudación tras cerrar la app: encuentra el alta previa', async () => {
  const s = fakeServer({ loseResponses: 1, failBefore: 0 });
  // Primer intento: se pierde la respuesta y se agotan los reintentos de red.
  await s.rpc({ ...base, request_id: 'k-1' });
  const out = await createReservationWithRetry(s, base, { ...opts, previousBody: base });
  assert.equal(out.kind, 'created');
  assert.equal(s.rows.length, 1);
});

test('misma clave con otro cuerpo tras alta perdida: 409 y no crea otra', async () => {
  const s = fakeServer({ loseResponses: 1 });
  await s.rpc({ ...base, request_id: 'k-1' });
  const corrected = { ...base, party_size: 7 };
  const out = await createReservationWithRetry(s, corrected, { ...opts, previousBody: base });
  assert.deepEqual(out.kind === 'conflict' && out.reason, 'key_reused');
  assert.equal(s.rows.length, 1);
});

test('servidor con claves devuelve PT409: se informa como conflicto de clave', async () => {
  const rpc = async (): Promise<RpcResult> => ({ data: null, error: { message: 'key_reused', code: 'PT409' }, status: 409 });
  const out = await createReservationWithRetry({ rpc, findExisting: async () => [] }, base, opts);
  assert.deepEqual(out.kind === 'conflict' && out.reason, 'key_reused');
});

test('mesa ocupada por otra reserva: conflicto de mesa sin reintentos', async () => {
  const s = fakeServer();
  s.rows.push({ ...base, guest_name: 'Otro Cliente', id: 'r-x', time: '14:00' });
  const out = await createReservationWithRetry(s, base, opts);
  assert.deepEqual(out.kind === 'conflict' && out.reason, 'table_conflict');
  assert.deepEqual(s.keys, ['k-1']);
});

test('altas simultáneas con claves distintas: la segunda recibe conflicto', async () => {
  const s = fakeServer();
  const [a, b] = await Promise.all([
    createReservationWithRetry(s, base, { ...opts, requestId: 'web' }),
    createReservationWithRetry(s, { ...base, guest_name: 'Cliente Android' }, { ...opts, requestId: 'android' }),
  ]);
  assert.deepEqual([a.kind, b.kind].sort(), ['conflict', 'created']);
  assert.equal(s.rows.length, 1);
});

test('la coincidencia exige mismos datos, mesa o grupo y no cancelada', () => {
  const row: ReservationRow = { ...base, id: 'r', time: '14:00:00', status: 'confirmed' };
  assert.equal(matchesPayload(row, base), true);
  assert.equal(matchesPayload({ ...row, status: 'cancelled' }, base), false);
  assert.equal(matchesPayload({ ...row, group_id: 'g-x' }, base), false);
  assert.equal(matchesPayload({ ...row, duration_minutes: 120 }, base), false);
  assert.equal(matchesPayload({ ...row, date: '2027-01-01', time: '00:00' }, { ...base, date: '2027-01-01', time: '00:00:00' }), true);
});

test('intención persistente: misma clave hasta confirmar, se detecta el cambio', () => {
  const store = memoryStore();
  const slot = intentSlot('t1', 'u1', 'web-modal');
  let n = 0;
  const first = claimIntent(store, slot, base, () => new Date('2026-12-29T10:00:00Z'), () => `id-${++n}`);
  assert.equal(first.resumed, false);
  const again = claimIntent(store, slot, base, undefined, () => `id-${++n}`);
  assert.equal(again.intent.id, 'id-1');
  assert.equal(again.resumed, true);
  assert.equal(again.changed, false);
  const edited = claimIntent(store, slot, { ...base, party_size: 8 }, undefined, () => `id-${++n}`);
  assert.equal(edited.intent.id, 'id-1');
  assert.equal(edited.changed, true);
  releaseIntent(store, slot, 'otra');
  assert.equal(store.size(), 1);
  releaseIntent(store, slot, 'id-1');
  assert.equal(store.size(), 0);
  assert.equal(claimIntent(store, slot, base, undefined, () => `id-${++n}`).intent.id, 'id-2');
});

test('reutiliza un grupo activo con exactamente las mismas mesas', () => {
  const groups = [
    { id: 'g1', room_id: 'r', member_table_ids: ['a', 'b', 'c'] },
    { id: 'g2', room_id: 'r', member_table_ids: ['b', 'a'] },
    { id: 'g3', room_id: 'r', member_table_ids: ['a', 'b'], is_active: false },
  ];
  assert.equal(findExactGroup(groups, ['a', 'b'])?.id, 'g2');
  assert.equal(findExactGroup(groups, ['a', 'd']), undefined);
});

/* ── D1: respuestas perdidas y comprobación fallida (QA PR #31) ───── */

const sinMesa: ReservationRequestPayload = { ...base, guest_name: 'Alta Cambio 409', table_id: null, group_id: null, time: '23:00', party_size: 2 };

test('D1: se pierden las respuestas y falla la comprobación: una sola reserva y no se reenvía', async () => {
  const s = fakeServer({ loseResponses: 99, failChecks: 99 });
  const out = await createReservationWithRetry(s, sinMesa, opts);
  assert.equal(out.kind, 'failed');
  assert.equal(out.kind === 'failed' && out.unverified, true);
  assert.equal(out.kind === 'failed' && out.retryable, true);
  assert.equal(s.rows.length, 1);
  assert.deepEqual(s.keys, ['k-1']); // un solo POST
});

test('D1: la comprobación se recupera tras fallar: reutiliza el alta sin otro POST', async () => {
  const s = fakeServer({ loseResponses: 1, failChecks: 2 });
  const out = await createReservationWithRetry(s, sinMesa, opts);
  assert.equal(out.kind === 'created' && out.reconciled, true);
  assert.equal(s.rows.length, 1);
  assert.deepEqual(s.keys, ['k-1']);
});

test('D1: un segundo Guardar con la clave conservada y la comprobación aún caída no reenvía', async () => {
  const s = fakeServer({ loseResponses: 99, failChecks: 99 });
  await createReservationWithRetry(s, sinMesa, opts);
  const again = await createReservationWithRetry(s, sinMesa, { ...opts, previousBody: sinMesa });
  assert.equal(again.kind === 'failed' && again.unverified, true);
  assert.equal(s.rows.length, 1);
  assert.deepEqual(s.keys, ['k-1']);
});

test('D1: al volver la red, el siguiente Guardar encuentra el alta y deja una sola reserva', async () => {
  const s = fakeServer({ loseResponses: 99, failChecks: 99 });
  await createReservationWithRetry(s, sinMesa, opts);
  s.restoreNetwork();
  const again = await createReservationWithRetry(s, sinMesa, { ...opts, previousBody: sinMesa });
  assert.equal(again.kind === 'created' && again.reconciled, true);
  assert.equal(s.rows.length, 1);
  assert.deepEqual(s.keys, ['k-1']);
});

test('D1: sin respuesta pero sin alta creada: solo reenvía cuando la comprobación confirma que no existe', async () => {
  const s = fakeServer({ failBefore: 1, failChecks: 0 });
  const out = await createReservationWithRetry(s, sinMesa, opts);
  assert.equal(out.kind, 'created');
  assert.equal(s.rows.length, 1);
  assert.deepEqual(s.keys, ['k-1', 'k-1']); // la misma clave
});

test('D1: cambio de datos con la clave pendiente y comprobación caída: no envía el nuevo cuerpo', async () => {
  const s = fakeServer({ loseResponses: 1, failChecks: 99 });
  await s.rpc({ ...sinMesa, request_id: 'k-1' });
  const out = await createReservationWithRetry(s, { ...sinMesa, party_size: 3 }, { ...opts, previousBody: sinMesa });
  assert.equal(out.kind === 'failed' && out.unverified, true);
  assert.equal(s.rows.length, 1);
});

test('D1: conflicto de mesa en duda con comprobación caída: no se informa como mesa de otro', async () => {
  const s = fakeServer({ loseResponses: 1, failChecks: 99 });
  await s.rpc({ ...base, request_id: 'k-1' });
  const out = await createReservationWithRetry(s, base, { ...opts, previousBody: base });
  assert.equal(out.kind === 'failed' && out.unverified, true);
  assert.equal(s.rows.length, 1);
});
