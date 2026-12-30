// E2E PostgREST (JWT reales de GoTrue) de las pantallas que escriben ajustes, personal, plano e
// importador de layout, tras 20261230030000 (RPC) y la puerta 20261230040000 (revoke).
//
// Uso (Node >= 23, que ejecuta TypeScript sin compilar):
//   E2E_URL=http://127.0.0.1:<puerto api> E2E_ANON_KEY=... E2E_SERVICE_KEY=... \
//     node supabase/tests/e2e/settings_writes_e2e.mjs
// Las claves son las de una pila LOCAL desechable (`supabase status`); se pasan solo por entorno.
// Crea dos restaurantes ficticios con usuarios propios y los borra al terminar.
// Reutiliza el helper de la web (src/lib/supabase/settingsRpc.ts), así que prueba también el
// filtrado de claves que hace el cliente.
//
// E2E_GATE=after (por defecto): exige que la escritura directa falle (42501), como en una base
// limpia o en el remoto con la puerta aplicada. E2E_GATE=before: no comprueba la vía directa.

import { createClient } from '@supabase/supabase-js';
import * as rpc from '../../../src/lib/supabase/settingsRpc.ts';

const URL = process.env.E2E_URL;
const ANON = process.env.E2E_ANON_KEY;
const SERVICE = process.env.E2E_SERVICE_KEY;
const GATE = process.env.E2E_GATE || 'after';
if (!URL || !ANON || !SERVICE) {
  console.error('Faltan E2E_URL, E2E_ANON_KEY o E2E_SERVICE_KEY');
  process.exit(2);
}

const admin = createClient(URL, SERVICE, { auth: { persistSession: false, autoRefreshToken: false } });
const run = Math.random().toString(36).slice(2, 8);
let failures = 0;
let passes = 0;
const cleanup = { tenants: [], users: [] };

function check(label, ok, detail = '') {
  if (ok) { passes++; console.log(`PASS ${label}`); }
  else { failures++; console.log(`FAIL ${label} ${detail}`); }
}

async function expectError(label, promise, code) {
  try {
    const res = await promise;
    if (res && res.error) {
      check(label, !code || res.error.code === code, `code=${res.error.code} ${res.error.message}`);
    } else {
      check(label, false, 'sin error');
    }
  } catch (err) {
    check(label, !code || err.code === code, `code=${err.code} ${err.message}`);
  }
}

async function ok(label, fn) {
  try {
    const value = await fn();
    check(label, true);
    return value;
  } catch (err) {
    check(label, false, `code=${err.code} ${err.message}`);
    return undefined;
  }
}

async function makeUser(tenantId, role) {
  const email = `e2e-${run}-${role}-${tenantId.slice(0, 6)}@example.test`;
  const password = `pw-${run}-${Math.random().toString(36).slice(2)}`;
  const { data, error } = await admin.auth.admin.createUser({ email, password, email_confirm: true });
  if (error) throw error;
  cleanup.users.push(data.user.id);
  const { error: pErr } = await admin.from('user_profiles').insert({
    id: data.user.id, tenant_id: tenantId, role, full_name: `E2E ${role}`, is_active: true,
  });
  if (pErr) throw pErr;
  const client = createClient(URL, ANON, { auth: { persistSession: false, autoRefreshToken: false } });
  const { error: sErr } = await client.auth.signInWithPassword({ email, password });
  if (sErr) throw sErr;
  return client;
}

async function makeTenant(label) {
  const { data, error } = await admin.from('tenants')
    .insert({ name: `E2E ${label}`, slug: `e2e-${run}-${label}`.toLowerCase() }).select('id').single();
  if (error) throw error;
  cleanup.tenants.push(data.id);
  return data.id;
}

const uuidRe = /^[0-9a-f-]{36}$/;

async function main() {
  const ta = await makeTenant('a');
  const tb = await makeTenant('b');
  const ownerA = await makeUser(ta, 'owner');
  const managerA = await makeUser(ta, 'manager');
  const waiterA = await makeUser(ta, 'waiter');
  const ownerB = await makeUser(tb, 'owner');

  // ---------------- Ajustes (/dashboard/settings) ----------------
  const roomForm = { id: 'temp', tenant_id: '', name: 'Comedor', description: 'interior', canvas_width: 1000,
    canvas_height: 800, background_color: '#0f172a', is_active: true, sort_order: 1, created_at: new Date().toISOString() };
  const roomA = await ok('AJ1 owner crea salón (objeto de la UI con id/tenant_id/created_at filtrados)',
    () => rpc.saveRoom(ownerA, null, roomForm));
  check('AJ1b devuelve solo un uuid', uuidRe.test(String(roomA)));
  await ok('AJ2 manager edita salón', () => rpc.saveRoom(managerA, roomA, { ...roomForm, name: 'Comedor principal' }));
  const { data: roomRow } = await ownerA.from('rooms').select('name,tenant_id,description').eq('id', roomA).single();
  check('AJ2b lectura coherente', roomRow?.name === 'Comedor principal' && roomRow?.tenant_id === ta, JSON.stringify(roomRow));
  await expectError('AJ3 camarero no edita salones', rpc.saveRoom(waiterA, roomA, { name: 'x' }), '42501');
  await expectError('AJ4 owner B no edita salón de A', rpc.saveRoom(ownerB, roomA, { name: 'x' }), '42501');

  const typeA = await ok('AJ5 crear tipo de mesa', () => rpc.saveTableType(ownerA, null,
    { id: 'tmp', tenant_id: '', name: 'Cuadrada 4', shape: 'square', capacity: 4, width: 80, height: 80, color: '#3b82f6' }));
  await ok('AJ6 editar tipo de mesa', () => rpc.saveTableType(ownerA, typeA, { capacity: 5 }));
  const shiftA = await ok('AJ7 crear turno', () => rpc.saveShift(ownerA, null, {
    id: 'tmp', tenant_id: '', name: 'Comidas', start_time: '13:00', end_time: '16:30',
    days_of_week: [1, 2, 3, 4, 5, 6, 7], color: '#f59e0b', is_active: true, sort_order: 1 }));
  await ok('AJ8 editar turno', () => rpc.saveShift(ownerA, shiftA, { name: 'Comidas', is_active: false }));
  await ok('AJ9 borrar turno', () => rpc.deleteShift(ownerA, shiftA));

  const saved = await ok('AJ10 guardar ajustes generales e integraciones', () => rpc.updateTenantIntegrations(ownerA, {
    grace_period_minutes: 12, smtp_host: 'smtp.example.test', smtp_port: 587, smtp_user: 'u@example.test',
    smtp_pass: 'secreto-ficticio', smtp_from: null, stripe_secret_key: 'sk_ficticia', stripe_publishable_key: 'pk_ficticia',
    assistant_name: 'Lola', assistant_enabled: true, bizum_phone: '600111222', bizum_name: 'Bar', gemini_api_key: null }));
  check('AJ10b la respuesta es el id del restaurante, sin secretos', saved === ta && !JSON.stringify(saved).includes('secreto'));
  const { data: t1 } = await admin.from('tenants').select('smtp_pass,grace_period_minutes,assistant_name').eq('id', ta).single();
  check('AJ10c guardado', t1?.smtp_pass === 'secreto-ficticio' && t1?.grace_period_minutes === 12 && t1?.assistant_name === 'Lola', JSON.stringify(t1));
  await expectError('AJ11 camarero no guarda ajustes', rpc.updateTenantIntegrations(waiterA, { grace_period_minutes: 5 }), '42501');
  await expectError('AJ12 columna fuera de la lista (subscription_plan)', rpc.updateTenantIntegrations(ownerA, { subscription_plan: 'pro' }), '22023');
  await expectError('AJ13 tokens de Google no escribibles desde el cliente', rpc.updateTenantIntegrations(ownerA, { google_access_token: 'x' }), '22023');
  await admin.from('tenants').update({ google_access_token: 'tok', google_email: 'g@example.test' }).eq('id', ta);
  await ok('AJ14 desconectar Google', () => rpc.updateTenantIntegrations(ownerA, {
    google_access_token: null, google_refresh_token: null, google_token_expiry: null, google_email: null,
    smtp_host: null, smtp_port: 587, smtp_user: null, smtp_pass: null, smtp_from: null }));
  const { data: t2 } = await admin.from('tenants').select('google_access_token,google_email,smtp_pass').eq('id', ta).single();
  check('AJ14b tokens y SMTP borrados', !t2?.google_access_token && !t2?.google_email && !t2?.smtp_pass, JSON.stringify(t2));
  await ok('AJ15 asistente de voz: nombre (saveAssistantConfiguration)', () => rpc.updateTenantIntegrations(managerA, { assistant_name: 'Pepa', assistant_enabled: true }));

  // ---------------- Personal (/dashboard/staff y Android Equipo) ----------------
  await expectError('PE0 camarero no da de alta personal (H6)', rpc.saveWaiter(waiterA, null, { name: 'No' }), '42501');
  const w1 = await ok('PE1 manager da de alta personal', () => rpc.saveWaiter(managerA, null,
    { name: 'Carla', phone: null, email: null, color: '#6366f1', is_active: true }));
  await ok('PE2 editar personal', () => rpc.saveWaiter(ownerA, w1, { name: 'Carla R.', phone: '600', email: null, color: '#6366f1', is_active: true }));
  await expectError('PE2b camarero no edita personal', rpc.saveWaiter(waiterA, w1, { name: 'x' }), '42501');
  await expectError('PE2c camarero no borra personal', rpc.deleteWaiter(waiterA, w1), '42501');
  const { data: seen, error: seenErr } = await waiterA.from('waiters').select('id,name').eq('id', w1);
  check('PE2d camarero sigue leyendo el personal', !seenErr && seen?.length === 1, seenErr?.message);
  await expectError('PE2e owner no borra personal ACTIVO (409 waiter_active)', rpc.deleteWaiter(ownerA, w1), 'PT409');
  await ok('PE3 baja lógica (Android)', () => rpc.saveWaiter(managerA, w1, { is_active: false }));
  await expectError('PE4 owner B no edita personal de A', rpc.saveWaiter(ownerB, w1, { name: 'x' }), '42501');
  await expectError('PE5 owner B no borra personal de A', rpc.deleteWaiter(ownerB, w1), '42501');
  await ok('PE6 borrar personal INACTIVO (web)', () => rpc.deleteWaiter(ownerA, w1));
  const { data: gone } = await admin.from('waiters').select('id').eq('id', w1);
  check('PE6b ya no existe', gone?.length === 0);

  // ---------------- Plano (useFloorStore) ----------------
  const roomP = await ok('PL1 crear salón con imagen', () => rpc.saveRoom(ownerA, null,
    { name: 'Terraza', canvas_width: 1200, canvas_height: 800, background_color: '#0f172a', background_image_url: 'https://example.test/p.png', is_active: true }));
  const tablesP = [];
  for (const [i, x] of [200, 500, 800].entries()) {
    tablesP.push(await ok(`PL2 mesa inicial M${i + 1} por ui_upsert_table`, () => rpc.saveTable(ownerA, null,
      { id: 'x', room_id: roomP, table_type_id: typeA, label: `M${i + 1}`, position_x: x, position_y: 200, rotation: 0, status: 'available', is_active: true })));
  }
  await ok('PL3 mover mesa (rotación decimal redondeada)', () => rpc.saveTable(ownerA, tablesP[0], { position_x: 250.5, rotation: 44.6 }));
  const { data: g, error: gErr } = await ownerA.from('table_groups').insert({ room_id: roomP, label: 'M2+M3', is_active: true }).select().single();
  check('PL4 unir mesas: INSERT directo en table_groups (concedido por #35)', !gErr && g, gErr?.message);
  if (g) {
    const { error: mErr } = await ownerA.from('table_group_members').insert([{ group_id: g.id, table_id: tablesP[1] }, { group_id: g.id, table_id: tablesP[2] }]);
    check('PL5 unir mesas: INSERT en table_group_members (#35)', !mErr, mErr?.message);
    const { data: split, error: sErr } = await waiterA.rpc('ui_split_group', { p_group_id: g.id });
    check('PL6 separar por ui_split_group', !sErr && split === true, sErr?.message);
  }
  await ok('PL7 editar salón', () => rpc.saveRoom(ownerA, roomP, { name: 'Terraza norte' }));
  await ok('PL8 borrar salón sin reservas', () => rpc.deleteRoom(ownerA, roomP));
  const { count: leftTables } = await admin.from('tables').select('*', { count: 'exact', head: true }).eq('room_id', roomP);
  check('PL8b sus mesas se borran en cascada', leftTables === 0, String(leftTables));

  // Sala con una reserva (aunque esté cerrada): 409, sin borrar nada.
  const roomR = await rpc.saveRoom(ownerA, null, { name: 'Con historia' });
  const tR = await rpc.saveTable(ownerA, null, { room_id: roomR, label: 'H1', table_type_id: typeA });
  const { error: resErr } = await admin.from('reservations').insert({ tenant_id: ta, room_id: roomR, table_id: tR,
    guest_name: 'E2E', party_size: 2, date: '2026-12-01', time: '20:00', status: 'completed' });
  check('PL9 fixture de reserva', !resErr, resErr?.message);
  await expectError('PL9b borrar salón con reservas: 409', rpc.deleteRoom(ownerA, roomR), 'PT409');

  // ---------------- Importador de layout (actions/layoutParser.ts) ----------------
  const typeI = await ok('IM1 tipo nuevo', () => rpc.saveTableType(ownerA, null, { name: 'Redonda 6 pers.', shape: 'circle', capacity: 6, width: 110, height: 110, color: '#f59e0b' }));
  const roomI = await ok('IM2 salón con la hoja de fondo', () => rpc.saveRoom(ownerA, null, { name: 'Planta 1', canvas_width: 1200, canvas_height: 800,
    background_color: '#0f172a', background_image_url: 'https://example.test/hoja.png', is_active: true, sort_order: 7 }));
  let imported = 0;
  for (const [i, rot] of [0, 45, 90.4].entries()) {
    const id = await rpc.saveTable(ownerA, null, { room_id: roomI, table_type_id: typeI, label: `${20 + i}`, position_x: 80 + i * 300, position_y: 80, rotation: rot }).catch(() => null);
    if (id) imported++;
  }
  check('IM3 tres mesas importadas', imported === 3, String(imported));
  await expectError('IM4 camarero no importa', rpc.saveRoom(waiterA, null, { name: 'x' }), '42501');

  // ---------------- Secretos del restaurante (H2) ----------------
  await admin.from('tenants').update({ smtp_pass: 'secreto-e2e', stripe_secret_key: 'sk_e2e', gemini_api_key: 'gem-e2e',
    google_refresh_token: 'ref-e2e', smtp_host: 'smtp.example.test', smtp_user: 'u@example.test' }).eq('id', ta);
  for (const [who, client] of [['owner', ownerA], ['camarero', waiterA]]) {
    for (const col of ['smtp_pass', 'stripe_secret_key', 'gemini_api_key', 'google_access_token', 'google_refresh_token']) {
      await expectError(`SE1 ${who} no lee ${col}`, client.from('tenants').select(col).eq('id', ta), '42501');
    }
    await expectError(`SE2 ${who}: select('*') sobre tenants rechazado`, client.from('tenants').select('*').eq('id', ta), '42501');
    const { data: pub, error: pubErr } = await client.from('tenants').select('name, smtp_host, assistant_name').eq('id', ta).single();
    check(`SE3 ${who} lee columnas no secretas`, !pubErr && pub?.smtp_host === 'smtp.example.test', pubErr?.message);
    const { data: flags, error: flagsErr } = await client.rpc('ui_get_settings');
    const text = JSON.stringify(flags || {});
    check(`SE4 ${who}: ui_get_settings da booleanos y ningún secreto`,
      !flagsErr && flags?.smtp_configured === true && flags?.stripe_configured === true && flags?.gemini_configured === true
        && !/secreto-e2e|sk_e2e|gem-e2e|ref-e2e/.test(text), flagsErr?.message || text);
  }

  // ---------------- Vía directa cerrada ----------------
  if (GATE === 'after') {
    await expectError('DI1 INSERT directo en rooms', ownerA.from('rooms').insert({ tenant_id: ta, name: 'directo' }), '42501');
    await expectError('DI2 UPDATE directo en tenants', ownerA.from('tenants').update({ smtp_pass: 'x' }).eq('id', ta), '42501');
    await expectError('DI3 INSERT directo en waiters', waiterA.from('waiters').insert({ tenant_id: ta, name: 'directo' }), '42501');
    await expectError('DI4 DELETE directo en shifts', ownerA.from('shifts').delete().eq('tenant_id', ta), '42501');
    await expectError('DI5 INSERT directo en tables', ownerA.from('tables').insert({ room_id: roomI, label: 'Z' }), '42501');
    await expectError('DI6 UPDATE directo en table_types', ownerA.from('table_types').update({ capacity: 9 }).eq('id', typeA), '42501');
    await expectError('DI7 UPDATE directo en reservations', ownerA.from('reservations').update({ guest_name: 'x' }).eq('tenant_id', ta), '42501');
  }
  await ok('AJ16 borrar tipo de mesa', () => rpc.deleteTableType(ownerA, typeI));
}

try {
  await main();
} catch (err) {
  failures++;
  console.log(`FAIL excepción ${err?.code || ''} ${err?.message || err}`);
} finally {
  for (const id of cleanup.tenants) {
    await admin.from('reservations').delete().eq('tenant_id', id);
    await admin.from('waiters').delete().eq('tenant_id', id);
    await admin.from('rooms').delete().eq('tenant_id', id);
    await admin.from('table_types').delete().eq('tenant_id', id);
    await admin.from('shifts').delete().eq('tenant_id', id);
    await admin.from('user_profiles').delete().eq('tenant_id', id);
    await admin.from('tenants').delete().eq('id', id);
  }
  for (const id of cleanup.users) await admin.auth.admin.deleteUser(id);
  console.log(`\n${passes} PASS, ${failures} FAIL (puerta: ${GATE})`);
  process.exit(failures ? 1 : 0);
}
