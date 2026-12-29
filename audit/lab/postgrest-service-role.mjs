// P0 #25 / issue #36 · QA HTTP de 20261229030000 contra PostgREST y GoTrue reales.
// Reproduce con la clave service_role efímera de la pila local las llamadas del
// cliente admin (supabase-js -> PostgREST):
//   registro       src/app/actions/auth.ts:64-150
//   pago           src/app/actions/payments.ts:8, :22/:87 (select *, tenant:tenants(*)), :123 (claim)
//   webhook Stripe src/app/api/webhooks/stripe/route.ts:36
//   billing        src/app/dashboard/billing/actions.ts:97
// y comprueba que anon y authenticated no ganan nada.
// Entorno (solo en memoria): SUPA_URL, ANON_KEY, SERVICE_KEY, QA_PASS, FX_JSON.
// Uso: node postgrest-service-role.mjs signup <email> | pre | post
const { SUPA_URL, ANON_KEY, SERVICE_KEY, QA_PASS } = process.env;
const mode = process.argv[2];

async function http(method, path, { key = ANON_KEY, token, body, prefer } = {}) {
  const headers = { apikey: key, Authorization: `Bearer ${token ?? key}`, 'Content-Type': 'application/json' };
  if (prefer) headers.Prefer = prefer;
  const res = await fetch(`${SUPA_URL}${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { json = text; }
  return { status: res.status, json };
}
const admin = (method, path, opts = {}) => http(method, path, { ...opts, key: SERVICE_KEY });

async function signup() {
  const r = await http('POST', '/auth/v1/signup', { body: { email: process.argv[3], password: QA_PASS } });
  if (r.status >= 300) { console.error(`signup ${r.status}`); process.exitCode = 1; return; }
  console.log(r.json.user?.id ?? r.json.id);
}

// process.exit() justo después de fetch dispara una aserción de libuv en Windows:
// se usa process.exitCode y se deja terminar el proceso solo.
async function suite() {
const fx = JSON.parse(process.env.FX_JSON);
let failed = 0;
function check(label, r, expectStatus, extra = () => true) {
  const okStatus = Array.isArray(expectStatus) ? expectStatus.includes(r.status) : r.status === expectStatus;
  const ok = okStatus && extra(r);
  const code = r.json && typeof r.json === 'object' && !Array.isArray(r.json) ? (r.json.code ?? '') : '';
  const detail = Array.isArray(r.json) ? `filas=${r.json.length}` : (r.json?.message ?? '');
  console.log(`${ok ? 'PASS' : 'FAIL'} ${label} -> HTTP ${r.status} ${code} ${detail}`.trimEnd());
  if (!ok) failed++;
  return r;
}
const is42501 = (r) => r.json?.code === '42501';
const ret = 'return=representation';
const rnd = () => Math.random().toString(36).slice(2, 10);

if (mode === 'pre') {
  check('H1 registro: alta de restaurante con service_role', await admin('POST', '/rest/v1/tenants', { body: { name: 'Ficticio Reg', slug: `qa36-reg-${rnd()}` }, prefer: ret }), 403, is42501);
  check('H2 pago: lectura de la reserva con service_role', await admin('GET', `/rest/v1/reservations?select=reservation_number,tenant:tenants(name)&id=eq.${fx.res_b}&is_prepayment=eq.true`), 403, is42501);
  check('H3 webhook: actualizar suscripción con service_role', await admin('PATCH', `/rest/v1/tenants?stripe_customer_id=eq.${fx.cus_b}`, { body: { subscription_plan: 'pro' } }), 403, is42501);
  check('H4 billing: guardar stripe_customer_id con service_role', await admin('PATCH', `/rest/v1/tenants?id=eq.${fx.tb}`, { body: { stripe_customer_id: fx.cus_b } }), 403, is42501);
} else if (mode === 'post') {
  // Registro (auth.ts:64-150): signUp real en GoTrue + inserciones con el cliente admin.
  const email = `qa36-reg-${rnd()}@example.test`;
  const su = await http('POST', '/auth/v1/signup', { body: { email, password: QA_PASS } });
  const uid = su.json?.user?.id ?? su.json?.id;
  const t = check('P1 registro: crea el restaurante', await admin('POST', '/rest/v1/tenants', {
    body: { name: 'Ficticio Registro', slug: `qa36-reg-${rnd()}`, timezone: 'Europe/Madrid', subscription_plan: 'trial', subscription_status: 'active' }, prefer: ret }), 201, (r) => r.json?.[0]?.id);
  const tid = t.json?.[0]?.id;
  check('P2 registro: perfil owner', await admin('POST', '/rest/v1/user_profiles', { body: { id: uid, tenant_id: tid, role: 'owner', full_name: 'Owner Registro', is_active: true } }), 201);
  const room = check('P3 registro: sala', await admin('POST', '/rest/v1/rooms', {
    body: { tenant_id: tid, name: 'Salón Principal', canvas_width: 1200, canvas_height: 800, background_color: '#0f172a', is_active: true, sort_order: 1 }, prefer: ret }), 201, (r) => r.json?.[0]?.id);
  const types = check('P4 registro: 5 tipos de mesa', await admin('POST', '/rest/v1/table_types', { prefer: ret, body: [
    ['Redonda 2', 'circle', 2], ['Cuadrada 4', 'square', 4], ['Rectangular 6', 'rectangle', 6], ['Redonda 4', 'circle', 4], ['Gran Mesa 8', 'rectangle', 8],
  ].map(([name, shape, capacity]) => ({ tenant_id: tid, name, shape, capacity, width: 80, height: 80, color: '#3b82f6' })) }), 201, (r) => r.json?.length === 5);
  const tt = types.json?.[1]?.id;
  check('P5 registro: 8 mesas', await admin('POST', '/rest/v1/tables', { prefer: ret,
    body: Array.from({ length: 8 }, (_, i) => ({ room_id: room.json?.[0]?.id, table_type_id: tt, label: `M${i + 1}`, position_x: 80 + 150 * (i % 4), position_y: i < 4 ? 80 : 240, status: 'available' })) }), 201, (r) => r.json?.length === 8);
  check('P6 registro: 2 turnos', await admin('POST', '/rest/v1/shifts', { prefer: ret, body: [
    { tenant_id: tid, name: 'Mediodía', start_time: '13:00:00', end_time: '16:30:00', days_of_week: [1, 2, 3, 4, 5, 6, 7], color: '#f59e0b', is_active: true, sort_order: 1 },
    { tenant_id: tid, name: 'Noche', start_time: '20:00:00', end_time: '00:00:00', days_of_week: [1, 2, 3, 4, 5, 6, 7], color: '#6366f1', is_active: true, sort_order: 2 }] }), 201, (r) => r.json?.length === 2);
  const tmp = await admin('POST', '/rest/v1/tenants', { body: { name: 'Tmp', slug: `qa36-tmp-${rnd()}` }, prefer: ret });
  check('P7 registro: limpieza (delete tenant) si falla el perfil', await admin('DELETE', `/rest/v1/tenants?id=eq.${tmp.json?.[0]?.id}`, { prefer: ret }), 200, (r) => r.json?.length === 1);
  check('P8 el owner registrado inicia sesión y ve su sala', await (async () => {
    const tok = await http('POST', '/auth/v1/token?grant_type=password', { body: { email, password: QA_PASS } });
    return http('GET', `/rest/v1/rooms?select=name`, { token: tok.json?.access_token });
  })(), 200, (r) => r.json?.length === 1 && r.json[0].name === 'Salón Principal');

  // Pago (payments.ts).
  check('P9 pago: lectura del recibo (payments.ts:8)', await admin('GET',
    `/rest/v1/reservations?select=reservation_number,date,time,party_size,payment_status,payment_method,prepayment_amount,tenant:tenants(name)&id=eq.${fx.res_b}&is_prepayment=eq.true`),
    200, (r) => r.json?.[0]?.tenant?.name === 'Ficticio B');
  check('P10 pago: reserva con restaurante completo (payments.ts:22/87)', await admin('GET', `/rest/v1/reservations?select=*,tenant:tenants(*)&id=eq.${fx.res_b}`),
    200, (r) => r.json?.[0]?.tenant?.id === fx.tb);
  check('P11 pago: claim pending->paid (payments.ts:123)', await admin('PATCH',
    `/rest/v1/reservations?id=eq.${fx.res_b}&tenant_id=eq.${fx.tb}&status=eq.pending&payment_status=eq.pending&is_prepayment=eq.true`,
    { body: { payment_status: 'paid', status: 'confirmed', updated_at: new Date().toISOString() }, prefer: ret }), 200, (r) => r.json?.length === 1);
  await admin('PATCH', `/rest/v1/reservations?id=eq.${fx.res_b}`, { body: { payment_status: 'pending', status: 'pending' } }); // deja el caso repetible

  // Webhook de Stripe y billing.
  check('P12 webhook: actualiza suscripción por stripe_customer_id', await admin('PATCH', `/rest/v1/tenants?stripe_customer_id=eq.${fx.cus_b}`, {
    body: { subscription_plan: 'pro', subscription_status: 'active', subscription_ends_at: new Date(Date.now() + 30 * 864e5).toISOString(), stripe_subscription_id: 'sub_ficticio' }, prefer: ret }),
    200, (r) => r.json?.length === 1 && r.json[0].id === fx.tb);
  check('P13 billing: guarda stripe_customer_id del restaurante registrado', await admin('PATCH', `/rest/v1/tenants?id=eq.${tid}`, { body: { stripe_customer_id: `cus_qa36_${rnd()}` }, prefer: ret }), 200, (r) => r.json?.length === 1);
  check('P14 el webhook no tocó el restaurante registrado', await admin('GET', `/rest/v1/tenants?select=subscription_plan&id=eq.${tid}`), 200, (r) => r.json?.[0]?.subscription_plan === 'trial');

  // anon y authenticated sin privilegios nuevos.
  const ob = (await http('POST', '/auth/v1/token?grant_type=password', { body: { email: fx.owner_a_email, password: QA_PASS } })).json?.access_token;
  check('P15 anon no lee tenants', await http('GET', '/rest/v1/tenants?select=id'), 401, is42501);
  check('P16 anon no lee reservas', await http('GET', '/rest/v1/reservations?select=id'), 401, is42501);
  check('P17 anon no crea restaurantes', await http('POST', '/rest/v1/tenants', { body: { name: 'x', slug: `qa36-anon-${rnd()}` } }), 401, is42501);
  check('P18 owner A no lee tenants directamente', await http('GET', '/rest/v1/tenants?select=id', { token: ob }), 403, is42501);
  check('P19 owner A no cambia la suscripción de B', await http('PATCH', `/rest/v1/tenants?id=eq.${fx.tb}`, { token: ob, body: { subscription_plan: 'free' } }), 403, is42501);
  check('P20 owner A no ve reservas de B', await http('GET', `/rest/v1/reservations?select=id&tenant_id=eq.${fx.tb}`, { token: ob }), 200, (r) => r.json?.length === 0);
  check('P21 owner A no inserta reservas directas', await http('POST', '/rest/v1/reservations', { token: ob,
    body: { tenant_id: fx.ta, guest_name: 'x', party_size: 2, date: '2030-06-14', time: '13:00' } }), 403, is42501);
} else { console.error('modo desconocido'); process.exitCode = 2; return; }
console.log(`${mode}: ${failed === 0 ? 'OK' : `${failed} FAIL`}`);
process.exitCode = failed === 0 ? 0 : 1;
}

if (mode === 'signup') { await signup(); } else { await suite(); }
