// P0 #25 / PR #35 · QA de unir mesas contra PostgREST y GoTrue reales de una pila
// Supabase local. Lo lanza audit/lab/run-postgrest-table-groups.sh.
//
// Entorno (solo valores efímeros de la pila local, nunca en ficheros):
//   SUPA_URL   http://127.0.0.1:<puerto api>
//   ANON_KEY   clave anon de `supabase status`
//   QA_PASS    contraseña aleatoria generada por el runner para los usuarios ficticios
//   FX_JSON    JSON con los ids de los datos ficticios (salas, mesas, grupos)
// Uso:
//   node postgrest-table-groups.mjs signup          -> imprime JSON {email: uid}
//   node postgrest-table-groups.mjs pre|post        -> ejecuta los casos, sale 1 si alguno falla
const { SUPA_URL, ANON_KEY, QA_PASS } = process.env;
const mode = process.argv[2];
const USERS = ['owner-a', 'waiter-a', 'owner-b'].map((u) => `${u}@example.test`);

async function http(method, path, { token, body, prefer } = {}) {
  const headers = { apikey: ANON_KEY, 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (prefer) headers.Prefer = prefer;
  const res = await fetch(`${SUPA_URL}${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { json = text; }
  return { status: res.status, json };
}

if (mode === 'signup') {
  const out = {};
  for (const email of USERS) {
    let r = await http('POST', '/auth/v1/signup', { body: { email, password: QA_PASS } });
    if (r.status >= 300) throw new Error(`signup ${email}: ${r.status} ${JSON.stringify(r.json)}`);
    out[email] = r.json.user?.id ?? r.json.id;
  }
  console.log(JSON.stringify(out));
  process.exit(0);
}

const fx = JSON.parse(process.env.FX_JSON);
async function login(email) {
  const r = await http('POST', '/auth/v1/token?grant_type=password', { body: { email, password: QA_PASS } });
  if (r.status !== 200) throw new Error(`login ${email}: ${r.status}`);
  return r.json.access_token;
}
const oa = await login('owner-a@example.test');
const wa = await login('waiter-a@example.test');
const ob = await login('owner-b@example.test');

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

const groupBody = (room, label) => ({ room_id: room, label, is_active: true });
const ret = 'return=representation';

if (mode === 'pre') {
  // Estado antes de #35 (o tras revertirla): el alta de grupo y de miembros se corta en el privilegio.
  check('H1 owner A crea grupo (sin grant)', await http('POST', '/rest/v1/table_groups', { token: oa, body: groupBody(fx.room_a, '5+6'), prefer: ret }), 403, is42501);
  check('H2 owner A añade miembros (sin grant)', await http('POST', '/rest/v1/table_group_members', { token: oa, body: [{ group_id: fx.grp_a_empty, table_id: fx.a5 }] }), 403, is42501);
  check('H3 camarero A crea grupo (sin grant)', await http('POST', '/rest/v1/table_groups', { token: wa, body: groupBody(fx.room_a, '5+7'), prefer: ret }), 403, is42501);
  check('H4 owner A separa grupo (sin grant)', await http('DELETE', `/rest/v1/table_groups?id=eq.${fx.grp_a_used}`, { token: oa }), 403, is42501);
  check('H5 owner A sí lee sus grupos (SELECT ya concedido)', await http('GET', `/rest/v1/table_groups?select=id&room_id=eq.${fx.room_a}`, { token: oa }), 200, (r) => r.json.length >= 2);
} else if (mode === 'post') {
  // Flujo de A: owner (web mergeTables) y camarero (Android FloorRepository de #31).
  const g1 = check('P1 owner A crea grupo 5+6', await http('POST', '/rest/v1/table_groups', { token: oa, body: groupBody(fx.room_a, '5+6'), prefer: ret }), 201, (r) => r.json?.[0]?.id);
  const gid = g1.json?.[0]?.id;
  check('P2 owner A añade mesas 5 y 6', await http('POST', '/rest/v1/table_group_members', { token: oa, body: [{ group_id: gid, table_id: fx.a5 }, { group_id: gid, table_id: fx.a6 }] }), 201);
  check('P3 owner A lee el grupo con miembros (embed)', await http('GET', `/rest/v1/table_groups?select=id,table_group_members(table_id)&id=eq.${gid}`, { token: oa }), 200,
    (r) => r.json?.[0]?.table_group_members?.length === 2);
  const g2 = check('P4 camarero A crea grupo 7+8', await http('POST', '/rest/v1/table_groups', { token: wa, body: groupBody(fx.room_a, '7+8'), prefer: ret }), 201, (r) => r.json?.[0]?.id);
  const wid = g2.json?.[0]?.id;
  check('P5 camarero A añade mesas 7 y 8', await http('POST', '/rest/v1/table_group_members', { token: wa, body: [{ group_id: wid, table_id: fx.a7 }, { group_id: wid, table_id: fx.a8 }] }), 201);

  // Privilegios mínimos.
  check('P6 sin UPDATE de table_groups', await http('PATCH', `/rest/v1/table_groups?id=eq.${gid}`, { token: oa, body: { label: 'x' } }), 403, is42501);
  check('P7 sin DELETE directo de miembros', await http('DELETE', `/rest/v1/table_group_members?group_id=eq.${gid}`, { token: oa }), 403, is42501);
  check('P8 owner A separa su grupo (splitGroup)', await http('DELETE', `/rest/v1/table_groups?id=eq.${gid}`, { token: oa, prefer: ret }), 200, (r) => r.json.length === 1);
  check('P9 los miembros se borraron en cascada', await http('GET', `/rest/v1/table_group_members?group_id=eq.${gid}`, { token: oa }), 200, (r) => r.json.length === 0);
  check('P10 camarero A separa su grupo', await http('DELETE', `/rest/v1/table_groups?id=eq.${wid}`, { token: wa, prefer: ret }), 200, (r) => r.json.length === 1);

  // Cruces entre restaurantes.
  check('P11 owner A no crea grupo en sala de B', await http('POST', '/rest/v1/table_groups', { token: oa, body: groupBody(fx.room_b, 'intruso'), prefer: ret }), 403, is42501);
  check('P12 owner A no mete mesa de B en su grupo', await http('POST', '/rest/v1/table_group_members', { token: oa, body: [{ group_id: fx.grp_a_empty, table_id: fx.b1 }] }), 403, is42501);
  check('P13 owner A no mete su mesa en grupo de B', await http('POST', '/rest/v1/table_group_members', { token: oa, body: [{ group_id: fx.grp_b, table_id: fx.a7 }] }), 403, is42501);
  check('P14 owner A no ve grupos de B', await http('GET', `/rest/v1/table_groups?id=eq.${fx.grp_b}`, { token: oa }), 200, (r) => r.json.length === 0);
  check('P15 owner A no ve miembros de B', await http('GET', `/rest/v1/table_group_members?group_id=eq.${fx.grp_b}`, { token: oa }), 200, (r) => r.json.length === 0);
  check('P16 owner A no borra grupo de B (0 filas)', await http('DELETE', `/rest/v1/table_groups?id=eq.${fx.grp_b}`, { token: oa, prefer: ret }), 200, (r) => r.json.length === 0);
  check('P17 owner B no añade su mesa a grupo de A', await http('POST', '/rest/v1/table_group_members', { token: ob, body: [{ group_id: fx.grp_a_empty, table_id: fx.b2 }] }), 403, is42501);
  check('P18 owner B no ve grupos de A', await http('GET', `/rest/v1/table_groups?room_id=eq.${fx.room_a}`, { token: ob }), 200, (r) => r.json.length === 0);
  check('P19 el grupo de B sigue intacto (visto por B)', await http('GET', `/rest/v1/table_groups?select=id,label,table_group_members(table_id)&id=eq.${fx.grp_b}`, { token: ob }), 200,
    (r) => r.json?.[0]?.label === 'B1+B2' && r.json[0].table_group_members.length === 2);

  // anon (solo apikey, sin JWT de usuario).
  check('P20 anon no crea grupos', await http('POST', '/rest/v1/table_groups', { body: groupBody(fx.room_a, 'anon') }), [401, 403]);
  check('P21 anon no añade miembros', await http('POST', '/rest/v1/table_group_members', { body: [{ group_id: fx.grp_a_empty, table_id: fx.a7 }] }), [401, 403]);
  check('P22 anon no lee grupos', await http('GET', '/rest/v1/table_groups?select=id'), [401, 403]);
  check('P23 anon no borra grupos', await http('DELETE', `/rest/v1/table_groups?id=eq.${fx.grp_b}`), [401, 403]);
} else {
  console.error('modo desconocido'); process.exit(2);
}
console.log(`${mode}: ${failed === 0 ? 'OK' : `${failed} FAIL`}`);
process.exit(failed === 0 ? 0 : 1);
