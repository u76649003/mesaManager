// Regresión cruzada Android-web de altas (#28) contra un PostgREST LOCAL.
// Solo datos ficticios. Nunca apuntar a Supabase remoto.
//
//   QA28_REST=http://127.0.0.1:2811 QA28_JWT_SECRET=... QA28_DB_CONTAINER=res28plk_db \
//     npx tsx --test scripts/qa/reservations-sync-28.test.mts
//
// Las pruebas marcadas «servidor» documentan el comportamiento del RPC actual de
// main; las que fallan describen el cambio SQL que coordina #25 (ver PR).
import { test, before } from 'node:test';
import assert from 'node:assert/strict';
import { createHmac, randomUUID } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import {
  createReservationWithRetry,
  type ReservationRequestPayload,
  type ReservationRow,
  type RpcResult,
} from '../../src/lib/reservationRequest.ts';

const REST = process.env.QA28_REST ?? 'http://127.0.0.1:2811';
const SECRET = process.env.QA28_JWT_SECRET ?? 'res28-local-only-secret-0123456789abcdef';
const DB = process.env.QA28_DB_CONTAINER ?? 'res28plk_db';
if (!/^http:\/\/(127\.0\.0\.1|localhost)/.test(REST)) throw new Error('Solo PostgREST local');

const WEB_USER = '00000000-0000-0000-0000-0000000000a1'; // owner ficticio
const ANDROID_USER = '00000000-0000-0000-0000-0000000000a2'; // waiter ficticio
const ROOM = '22222222-2222-2222-2222-222222222222';
const T = (n: number) => `33333333-3333-3333-3333-33333333330${n}`;
const DAY = '2027-01-15';

function jwt(sub: string) {
  const b64 = (o: object) => Buffer.from(JSON.stringify(o)).toString('base64url');
  const body = `${b64({ alg: 'HS256', typ: 'JWT' })}.${b64({ sub, role: 'authenticated', aud: 'authenticated', exp: Math.floor(Date.now() / 1000) + 3600 })}`;
  return `${body}.${createHmac('sha256', SECRET).update(body).digest('base64url')}`;
}

function sql(q: string) {
  return execFileSync('docker', ['exec', DB, 'psql', '-U', 'postgres', '-h', '127.0.0.1', '-tAc', q], { encoding: 'utf8' }).trim();
}

type Fault = 'none' | 'drop-request' | 'drop-response';

/** Cliente REST con inyección de fallos de red: antes de llegar o tras procesarse. */
function client(user: string, faults: Fault[] = []) {
  const headers = { Authorization: `Bearer ${jwt(user)}`, 'Content-Type': 'application/json', Accept: 'application/json' };
  const call = async (path: string, init: RequestInit = {}) => {
    const fault = faults.shift() ?? 'none';
    if (fault === 'drop-request') throw new TypeError('Failed to fetch');
    const res = await fetch(`${REST}${path}`, { ...init, headers: { ...headers, ...(init.headers ?? {}) } });
    const text = await res.text();
    if (fault === 'drop-response') throw new TypeError('Failed to fetch');
    return { status: res.status, body: text ? JSON.parse(text) : null };
  };
  return {
    rpc: async (payload: Record<string, unknown>): Promise<RpcResult> => {
      try {
        const r = await call('/rpc/ui_create_reservation', { method: 'POST', body: JSON.stringify({ p_data: payload }) });
        return r.status < 300 ? { data: r.body, error: null, status: r.status } : { data: null, error: r.body, status: r.status };
      } catch (e) {
        return { data: null, error: { message: String(e) }, status: 0 };
      }
    },
    findExisting: async (p: ReservationRequestPayload, since: string): Promise<ReservationRow[]> => {
      const from = new Date(new Date(since).getTime() - 10 * 60_000).toISOString();
      const q = new URLSearchParams({ date: `eq.${p.date}`, guest_name: `eq.${p.guest_name}`, party_size: `eq.${p.party_size}`, created_at: `gte.${from}` });
      const r = await call(`/reservations?${q}`, {});
      if (r.status >= 300) throw new Error(JSON.stringify(r.body));
      return r.body;
    },
    raw: call,
    sleep: async () => {},
  };
}

const payload = (over: Partial<ReservationRequestPayload> = {}): ReservationRequestPayload => ({
  guest_name: `Cliente QA ${randomUUID().slice(0, 6)}`,
  party_size: 2,
  date: DAY,
  time: '14:00',
  duration_minutes: 90,
  table_id: T(1),
  group_id: null,
  room_id: ROOM,
  ...over,
});
const opts = () => ({ requestId: randomUUID(), startedAt: new Date().toISOString() });
const count = (where: string) => Number(sql(`select count(*) from reservations where ${where}`));

before(() => {
  sql(`delete from reservations where date between '${DAY}'::date - 1 and '${DAY}'::date + 1`);
  sql(`delete from table_groups where room_id = '${ROOM}'`);
});

test('altas simultáneas web y Android en la misma mesa: una sola reserva', async () => {
  const web = client(WEB_USER);
  const android = client(ANDROID_USER);
  const [a, b] = await Promise.all([
    createReservationWithRetry(web, payload({ table_id: T(2), guest_name: 'Web Simultánea' }), opts()),
    createReservationWithRetry(android, payload({ table_id: T(2), guest_name: 'Android Simultánea' }), opts()),
  ]);
  assert.deepEqual([a.kind, b.kind].sort(), ['conflict', 'created']);
  assert.equal(count(`table_id='${T(2)}' and date='${DAY}'`), 1);
});

test('respuesta perdida tras crear: el reintento reutiliza y no duplica', async () => {
  const p = payload({ table_id: T(3), guest_name: 'Respuesta Perdida' });
  const out = await createReservationWithRetry(client(WEB_USER, ['drop-response']), p, opts());
  assert.equal(out.kind, 'created');
  assert.equal(out.kind === 'created' && out.reconciled, true);
  assert.equal(count(`guest_name='Respuesta Perdida'`), 1);
});

test('respuesta perdida sin mesa asignada: tampoco duplica', async () => {
  const p = payload({ table_id: null, guest_name: 'Sin Mesa Perdida' });
  const out = await createReservationWithRetry(client(ANDROID_USER, ['drop-response']), p, opts());
  assert.equal(out.kind, 'created');
  assert.equal(count(`guest_name='Sin Mesa Perdida'`), 1);
});

test('sin conexión y vuelta: misma clave, una reserva', async () => {
  const p = payload({ table_id: T(4), guest_name: 'Vuelve Conexión' });
  const out = await createReservationWithRetry(client(ANDROID_USER, ['drop-request', 'drop-request']), p, opts());
  assert.equal(out.kind, 'created');
  assert.equal(count(`guest_name='Vuelve Conexión'`), 1);
});

test('misma clave con datos cambiados tras perder la respuesta: 409 y sin segunda reserva', async () => {
  const p = payload({ table_id: null, guest_name: 'Cambio Tras Pérdida' });
  const o = opts();
  const first = await createReservationWithRetry(client(WEB_USER, ['drop-response', 'drop-request', 'drop-request', 'drop-request']), p, { ...o, maxAttempts: 1 });
  // El primer intento queda incierto (la reconciliación también cae).
  assert.equal(first.kind, 'failed');
  const changed = { ...p, party_size: 5 };
  const out = await createReservationWithRetry(client(WEB_USER), changed, { ...o, previousBody: p });
  assert.deepEqual(out.kind === 'conflict' && out.reason, 'key_reused');
  assert.equal(count(`guest_name='Cambio Tras Pérdida'`), 1);
});

test('grupo: insertar y reutilizar desde los dos clientes (RLS y permisos actuales)', async () => {
  const web = client(WEB_USER);
  const g = await web.raw('/table_groups', { method: 'POST', headers: { Prefer: 'return=representation' }, body: JSON.stringify({ room_id: ROOM, label: '5+6', is_active: true }) });
  assert.equal(g.status, 201, JSON.stringify(g.body));
  const gid = g.body[0].id;
  const m = await web.raw('/table_group_members', { method: 'POST', body: JSON.stringify([{ group_id: gid, table_id: T(5) }, { group_id: gid, table_id: T(6) }]) });
  assert.equal(m.status, 201, JSON.stringify(m.body));
  const read = await client(ANDROID_USER).raw(`/table_groups?select=id,is_active,table_group_members(table_id)&room_id=eq.${ROOM}&is_active=eq.true`);
  assert.equal(read.status, 200);
  const found = read.body.find((x: { id: string }) => x.id === gid);
  assert.deepEqual(found.table_group_members.map((x: { table_id: string }) => x.table_id).sort(), [T(5), T(6)].sort());
  const out = await createReservationWithRetry(web, payload({ table_id: null, group_id: gid, party_size: 6, guest_name: 'G56 Cliente' }), opts());
  assert.equal(out.kind, 'created');
});

test('servidor: mesa 6 a las 14:15 con G56 (5+6) a las 14:00 debe rechazarse', { todo: 'Requiere cambio SQL coordinado por #25 (ver PR)' }, async () => {
  const out = await createReservationWithRetry(client(ANDROID_USER), payload({ table_id: T(6), time: '14:15', guest_name: 'Mesa 6 Solape' }), opts());
  assert.deepEqual(out.kind === 'conflict' && out.reason, 'table_conflict', 'El RPC no mira reservas de grupo al reservar una mesa suelta');
});

test('servidor: G78 a las 14:00 con mesa 7 a las 14:15 debe rechazarse', async () => {
  const web = client(WEB_USER);
  const t7 = await createReservationWithRetry(web, payload({ table_id: T(7), time: '14:15', guest_name: 'Mesa 7 Antes' }), opts());
  assert.equal(t7.kind, 'created');
  const g = await web.raw('/table_groups', { method: 'POST', headers: { Prefer: 'return=representation' }, body: JSON.stringify({ room_id: ROOM, label: '7+8' }) });
  const gid = g.body[0].id;
  await web.raw('/table_group_members', { method: 'POST', body: JSON.stringify([{ group_id: gid, table_id: T(7) }, { group_id: gid, table_id: T(8) }]) });
  const out = await createReservationWithRetry(web, payload({ table_id: null, group_id: gid, guest_name: 'G78 Solape' }), opts());
  assert.deepEqual(out.kind === 'conflict' && out.reason, 'table_conflict');
});

test('servidor: medianoche — 23:30 choca con 23:00 de 90 min', { todo: 'Requiere cambio SQL coordinado por #25 (ver PR)' }, async () => {
  const web = client(WEB_USER);
  const a = await createReservationWithRetry(web, payload({ table_id: T(1), time: '23:00', guest_name: 'Noche 1' }), opts());
  assert.equal(a.kind, 'created');
  const b = await createReservationWithRetry(client(ANDROID_USER), payload({ table_id: T(1), time: '23:30', guest_name: 'Noche 2' }), opts());
  assert.deepEqual(b.kind === 'conflict' && b.reason, 'table_conflict', 'time + interval da la vuelta a las 00:00 y no detecta el solape');
});

test('servidor: duración fuera de 15–720 debe rechazarse', { todo: 'Requiere cambio SQL coordinado por #25 (ver PR)' }, async () => {
  const r1 = await client(WEB_USER).rpc({ ...payload({ table_id: null, guest_name: 'Duración 5' }), duration_minutes: 5 });
  const r2 = await client(WEB_USER).rpc({ ...payload({ table_id: null, guest_name: 'Duración 1000' }), duration_minutes: 1000 });
  assert.ok(r1.error && r2.error, 'El RPC acepta duraciones fuera de rango');
});

test('cancelar libera la franja y se puede volver a reservar sin duplicar', async () => {
  const web = client(WEB_USER);
  const p = payload({ table_id: T(3), time: '20:00', guest_name: 'Cancela Y Reserva' });
  const a = await createReservationWithRetry(web, p, opts());
  assert.equal(a.kind, 'created');
  const id = a.kind === 'created' ? a.row.id : '';
  const c = await client(ANDROID_USER).raw('/rpc/ui_transition_reservation', { method: 'POST', body: JSON.stringify({ p_id: id, p_status: 'cancelled' }) });
  assert.equal(c.status, 200, JSON.stringify(c.body));
  const b = await createReservationWithRetry(client(ANDROID_USER), { ...p, guest_name: 'Nueva Tras Cancelar' }, opts());
  assert.equal(b.kind, 'created');
  // Una reserva cancelada nunca se toma como «ya creada» al reconciliar.
  const again = await createReservationWithRetry(client(WEB_USER, ['drop-request']), p, opts());
  assert.deepEqual(again.kind === 'conflict' && again.reason, 'table_conflict');
  assert.equal(count(`guest_name='Cancela Y Reserva' and status<>'cancelled'`), 0);
});

test('edición web por PATCH directo (contrato actual de main)', async () => {
  const web = client(WEB_USER);
  const a = await createReservationWithRetry(web, payload({ table_id: null, guest_name: 'Edita Personas' }), opts());
  assert.equal(a.kind, 'created');
  const id = a.kind === 'created' ? a.row.id : '';
  const r = await web.raw(`/reservations?id=eq.${id}`, { method: 'PATCH', headers: { Prefer: 'return=representation' }, body: JSON.stringify({ party_size: 3 }) });
  assert.equal(r.status, 200, JSON.stringify(r.body));
  assert.equal(r.body.length, 1, 'PATCH no actualizó ninguna fila');
});
