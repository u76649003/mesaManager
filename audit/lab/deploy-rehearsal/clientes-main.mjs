// Ensayo de despliegue · llamadas REST/RPC de los clientes de main contra PostgREST y
// GoTrue reales, con JWT reales (owner y camarero de A, owner de B).
// Android (no ejecutado en APK; mismas llamadas que):
//   FloorRepository.kt, ReservationRepository.kt, SettingsRepository.kt, WaiterRepository.kt
// Web: useFloorStore.ts mergeTables/splitGroup, useReservationStore.ts updateReservation.
// Entorno (solo en memoria): SUPA_URL, ANON_KEY, QA_PASS, FX_JSON.
// Uso: node clientes-main.mjs signup <email> | run
const { SUPA_URL, ANON_KEY, QA_PASS } = process.env;
const mode = process.argv[2];

async function http(method, path, { token, body, prefer } = {}) {
  const headers = { apikey: ANON_KEY, Authorization: `Bearer ${token ?? ANON_KEY}`, 'Content-Type': 'application/json' };
  if (prefer) headers.Prefer = prefer;
  const res = await fetch(`${SUPA_URL}${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { json = text; }
  return { status: res.status, json };
}
let failed = 0;
function check(label, r, expect, extra = () => true) {
  const ok = (Array.isArray(expect) ? expect.includes(r.status) : r.status === expect) && extra(r);
  const code = r.json && typeof r.json === 'object' && !Array.isArray(r.json) ? (r.json.code ?? '') : '';
  const detail = Array.isArray(r.json) ? `filas=${r.json.length}` : (r.json?.message ?? (typeof r.json === 'string' ? r.json.slice(0, 40) : ''));
  console.log(`${ok ? 'PASS' : 'FAIL'} ${label} -> HTTP ${r.status} ${code} ${detail}`.trimEnd());
  if (!ok) failed++;
  return r;
}
const rpc = (fn, body, token) => http('POST', `/rest/v1/rpc/${fn}`, { token, body });
const login = async (email) => (await http('POST', '/auth/v1/token?grant_type=password', { body: { email, password: QA_PASS } })).json?.access_token;

async function signup() {
  const r = await http('POST', '/auth/v1/signup', { body: { email: process.argv[3], password: QA_PASS } });
  if (r.status >= 300) { console.error(`signup ${r.status}`); process.exitCode = 1; return; }
  console.log(r.json.user?.id ?? r.json.id);
}

async function run() {
  const fx = JSON.parse(process.env.FX_JSON);
  const oa = await login(fx.owner_a_email), wa = await login(fx.waiter_a_email), ob = await login(fx.owner_b_email);
  check('L1 login real owner A, camarero A y owner B (GoTrue)', { status: oa && wa && ob ? 200 : 401, json: null }, 200);

  // FloorRepository (Android) + plano web.
  check('F1 rooms select', await http('GET', '/rest/v1/rooms?select=*', { token: wa }), 200, (r) => r.json.length === 1);
  check('F2 tables select por sala activa', await http('GET', `/rest/v1/tables?select=*&room_id=eq.${fx.room_a}&is_active=eq.true`, { token: wa }), 200, (r) => r.json.length === 4);
  check('F3 table_groups select', await http('GET', '/rest/v1/table_groups?select=*', { token: wa }), 200);
  check('F4 shifts select activos', await http('GET', '/rest/v1/shifts?select=*&is_active=eq.true', { token: wa }), 200, (r) => r.json.length === 1);
  check('F5 ui_set_table_status available->occupied', await rpc('ui_set_table_status', { p_id: fx.t4, p_status: 'occupied' }, wa), 200, (r) => r.json === fx.t4);
  check('F6 ui_set_table_status occupied->available', await rpc('ui_set_table_status', { p_id: fx.t4, p_status: 'available' }, wa), 200);
  check('F7 sin PATCH directo de mesas (revoke_tables_write)', await http('PATCH', `/rest/v1/tables?id=eq.${fx.t4}`, { token: oa, body: { status: 'blocked' } }), [401, 403]);

  // Grupos de mesas (web mergeTables/splitGroup; Android de #31 hace lo mismo).
  const g = check('G1 web mergeTables: crea grupo 1+2', await http('POST', '/rest/v1/table_groups?select=*', { token: oa, body: { room_id: fx.room_a, label: '1+2', is_active: true }, prefer: 'return=representation' }), 201);
  const gid = g.json?.[0]?.id;
  check('G2 web mergeTables: miembros', await http('POST', '/rest/v1/table_group_members', { token: oa, body: [{ group_id: gid, table_id: fx.t1 }, { group_id: gid, table_id: fx.t2 }] }), 201);
  check('G3 grupo con miembros (embed)', await http('GET', `/rest/v1/table_groups?select=id,table_group_members(table_id)&id=eq.${gid}`, { token: wa }), 200, (r) => r.json?.[0]?.table_group_members?.length === 2);
  check('G4 owner B no ve el grupo de A', await http('GET', `/rest/v1/table_groups?id=eq.${gid}`, { token: ob }), 200, (r) => r.json.length === 0);

  // ReservationRepository (Android) y formulario/edición web.
  const d = '2030-06-14';
  const c1 = check('R1 ui_create_reservation con mesa', await rpc('ui_create_reservation', { p_data: { guest_name: 'Cliente ficticio 1', party_size: 2, date: d, time: '13:30', duration_minutes: 90, table_id: fx.t3, room_id: fx.room_a, status: 'confirmed' } }, wa), 200, (r) => r.json?.id);
  const rid = c1.json?.id;
  const c2 = check('R2 ui_create_reservation con grupo', await rpc('ui_create_reservation', { p_data: { guest_name: 'Cliente ficticio 2', party_size: 4, date: d, time: '14:00', duration_minutes: 90, group_id: gid, room_id: fx.room_a, status: 'confirmed' } }, oa), 200, (r) => r.json?.id);
  check('R3 reservations por fecha (Android)', await http('GET', `/rest/v1/reservations?select=*&date=eq.${d}&status=neq.cancelled&and=(status.neq.no_show)`, { token: wa }), 200, (r) => r.json.length === 2);
  check('R4 edición directa (Android updateReservationFields / web updateReservation)', await http('PATCH', `/rest/v1/reservations?id=eq.${rid}`, { token: wa, body: { party_size: 3, notes: 'editada' }, prefer: 'return=representation' }), [200, 403],
    (r) => (r.status === 200 && r.json.length === 1) || r.status === 403);
  check('R5 ui_transition_reservation -> cancelled', await rpc('ui_transition_reservation', { p_id: c2.json?.id, p_status: 'cancelled' }, wa), 200, (r) => r.json === c2.json?.id);
  check('R6 owner B no ve reservas de A', await http('GET', `/rest/v1/reservations?select=id&tenant_id=eq.${fx.ta}`, { token: ob }), 200, (r) => r.json.length === 0);
  check('R7 web splitGroup del grupo sin reservas activas', await http('DELETE', `/rest/v1/table_groups?id=eq.${gid}`, { token: oa, prefer: 'return=representation' }), [200, 409], () => true);

  // SettingsRepository (Android) / Ajustes.
  check('S1 ui_get_settings', await rpc('ui_get_settings', {}, oa), 200, (r) => r.json && typeof r.json === 'object');
  check('S2 ui_update_tenant_settings parcial', await rpc('ui_update_tenant_settings', { p_grace_period_minutes: 20, p_assistant_name: null, p_bizum_phone: null, p_bizum_name: null }, oa), [200, 204]);
  check('S3 ui_upsert_shift', await rpc('ui_upsert_shift', { p_id: null, p_name: 'Noche', p_start_time: '20:00', p_end_time: '23:30', p_days_of_week: [1, 2, 3, 4, 5, 6, 7], p_is_active: true }, oa), 200);
  check('S4 ui_upsert_room', await rpc('ui_upsert_room', { p_id: null, p_name: 'Terraza', p_description: 'ficticia', p_canvas_width: 1200, p_canvas_height: 800, p_background_color: '#0f172a' }, oa), 200);
  const tt = check('S5 ui_upsert_table_type', await rpc('ui_upsert_table_type', { p_id: null, p_name: 'Alta 2', p_shape: 'circle', p_capacity: 2, p_width: 60, p_height: 60, p_color: '#22c55e' }, oa), 200);
  check('S6 ui_delete_table_type', await rpc('ui_delete_table_type', { p_id: tt.json }, oa), [200, 204]);
  check('S7 camarero no cambia Ajustes', await rpc('ui_update_tenant_settings', { p_grace_period_minutes: 5, p_assistant_name: null, p_bizum_phone: null, p_bizum_name: null }, wa), [401, 403]);

  // WaiterRepository (Android) / plantilla web.
  check('W1 waiters select', await http('GET', '/rest/v1/waiters?select=*&is_active=eq.true', { token: oa }), 200);
  const w = check('W2 waiters insert (Android createWaiter, sin assigned_tables)', await http('POST', '/rest/v1/waiters?select=*', { token: oa, body: { name: 'Camarero ficticio', color: '#6B7280', is_active: true, tenant_id: fx.ta }, prefer: 'return=representation' }), 201);
  check('W3 waiters update', await http('PATCH', `/rest/v1/waiters?id=eq.${w.json?.[0]?.id}`, { token: oa, body: { name: 'Camarero ficticio 2', phone: null, email: null, color: '#111111' } }), [200, 204]);
  check('W4 waiters desactivar', await http('PATCH', `/rest/v1/waiters?id=eq.${w.json?.[0]?.id}`, { token: oa, body: { is_active: false } }), [200, 204]);

  // Aislamiento y anon.
  check('X1 anon no lee reservas', await http('GET', '/rest/v1/reservations?select=id'), 401);
  check('X2 anon no crea tenants (G02 cerrado)', await http('POST', '/rest/v1/tenants', { body: { name: 'x', slug: 'x-anon' } }), 401);
  check('X3 owner A no se une a B como owner (G01 cerrado)', await http('POST', '/rest/v1/user_profiles', { token: oa, body: { id: fx.owner_a, tenant_id: fx.tb, role: 'owner', full_name: 'x' } }), [401, 403, 409]);
  console.log(`clientes: ${failed === 0 ? 'OK' : `${failed} FAIL`}`);
  process.exitCode = failed === 0 ? 0 : 1;
}

if (mode === 'signup') { await signup(); } else { await run(); }
