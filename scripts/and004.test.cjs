const { test } = require('node:test');
const assert = require('node:assert/strict');
const ts = require('typescript');
const Stripe = require('stripe');
const fs = require('node:fs');

// Run the actual server actions and route offline, replacing only their I/O.
function load(file, mocks = {}) {
  const { outputText } = ts.transpileModule(fs.readFileSync(file, 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
  });
  const exports = {};
  new Function('exports', 'require', outputText)(exports, name => mocks[name] ?? require(name));
  return exports;
}

const pending = { id: 'r', tenant_id: 't', status: 'pending', payment_status: 'pending',
  is_prepayment: true, payment_method: 'online', prepayment_amount: 15, guest_email: 'test@example.org' };
const paid = { id: 'cs_test_1', amount_total: 1500, currency: 'eur', payment_status: 'paid',
  status: 'complete', mode: 'payment', metadata: { reservationId: 'r' } };

test('cancel and return do not reopen Checkout', () => {
  const { shouldOpenCheckout } = load('src/app/payment/[id]/checkout.ts');
  for (const query of ['cancel=true', 'success=true&session_id=cs_test_1', '']) {
    assert.equal(shouldOpenCheckout(pending, new URLSearchParams(query)), !query);
  }
});

const globalKey = 'sk_test_global';
const globalSecret = 'whsec_global';
const localSecret = 'whsec_restaurant';

function fixture({ local = false, bizum = false, loseResponse = false } = {}) {
  process.env.STRIPE_SECRET_KEY = globalKey;
  process.env.STRIPE_WEBHOOK_SECRET = globalSecret;
  process.env.STRIPE_TENANT_WEBHOOK_SECRETS = JSON.stringify({ t: localSecret });
  process.env.STRIPE_DEPOSIT_ACCOUNTS = JSON.stringify({ t: ['acct_test'] });
  const row = { ...pending, tenant: { stripe_secret_key: local ? 'sk_test_t' : null },
    stripe_attempt: null, stripe_session: null, stripe_intent: null };
  const sessions = new Map(), requests = new Map();
  let writes = 0, emails = 0, conflicts = 0;
  const observations = new Map(), subscriptions = [];
  const db = { from(table) {
    if (table === 'stripe_deposit_observations') return { upsert(data) {
      observations.set(data.session_id, data);
      return {};
    }};
    if (table === 'tenants') return { update(data) {
      subscriptions.push(data);
      return { eq: () => ({}) };
    }};
    const filters = {};
    let change;
    return {
      select() { return this; },
      eq(key, value) { filters[key] = value; return this; },
      is(key, value) { return this.eq(key, value); },
      update(values) { change = values; return this; },
      single() { return this.maybeSingle(); },
      maybeSingle() {
        if (Object.keys(filters).some(key => filters[key] !== row[key])) return { data: null };
        if (change) {
          Object.assign(row, change);
          if (change.stripe_intent) writes++;
        }
        return { data: { ...row } };
      },
    };
  }};
  const stripe = new Stripe(globalKey);
  const history = new Stripe('sk_test_history');
  history.accounts.retrieveCurrent = async () => ({ id: 'acct_old' });
  history.checkout.sessions.list = async function* () {};
  stripe.accounts.retrieveCurrent = async () => ({ id: 'acct_test' });
  stripe.checkout.sessions.list = async function* () { yield* sessions.values(); };
  stripe.checkout.sessions.expire = async id => Object.assign(sessions.get(id), { status: 'expired', url: null });
  stripe.checkout.sessions.retrieve = async id => sessions.get(id);
  stripe.checkout.sessions.create = async (params, { idempotencyKey }) => {
    if (requests.has(idempotencyKey)) {
      const first = requests.get(idempotencyKey);
      assert.deepEqual(first.params, params);
      if (!first.session) {
        conflicts++;
        throw Object.assign(new Error('busy'), { statusCode: 409 });
      }
      return first.session;
    }
    const request = { params };
    requests.set(idempotencyKey, request);
    await new Promise(resolve => setImmediate(resolve));
    const id = 'cs_test_' + requests.size;
    const session = { ...paid, id, metadata: params.metadata, payment_status: 'unpaid',
      status: 'open', url: 'https://example.org/' + id,
      payment_method_types: params.payment_method_types ?? (bizum ? ['card', 'bizum'] : ['card']) };
    sessions.set(id, session);
    request.session = session;
    if (loseResponse) { loseResponse = false; throw new Error('timeout'); }
    return session;
  };
  const mocks = {
    stripe: function (key) {
      if (key === 'sk_test_history') return history;
      if (key !== globalKey && key !== row.tenant.stripe_secret_key) throw new Error('unexpected key');
      return stripe;
    },
    '@/lib/stripe-webhooks': load('src/lib/stripe-webhooks.ts'),
    '@/lib/supabase/admin': { createAdminClient: () => db },
    '@/lib/supabase/server': { createClient: () => db },
    '@/app/actions/emails': { sendReservationConfirmationEmail: () => emails++ },
  };
  mocks['@/lib/deposit-reconciliation'] = load('src/lib/deposit-reconciliation.ts', mocks);
  const actions = load('src/app/actions/payments.ts', mocks);
  mocks['@/app/actions/payments'] = actions;
  const cancelRoute = load('src/app/api/reservations/cancel/route.ts', mocks);
  const { POST } = load('src/app/api/webhooks/stripe/route.ts', { ...mocks, '@/app/actions/payments': actions });
  const current = () => sessions.get(row.stripe_session);
  const webhook = async ({ session = current(), secret = local ? localSecret : globalSecret,
    query = local ? '?tenant=t' : '', event = 'evt_1', type = 'checkout.session.completed' } = {}) => {
    const payload = JSON.stringify({ id: event, type, data: { object: session } });
    const signature = stripe.webhooks.generateTestHeaderString({ payload, secret });
    return (await POST(new Request('https://example.org/api/webhooks/stripe' + query, {
      method: 'POST', body: payload, headers: { 'stripe-signature': signature },
    }))).status;
  };
  const cancel = async () => (await cancelRoute.POST(new Request('https://example.org/api/reservations/cancel', {
    method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ id: 'r' }),
  }))).status;
  return { row, current, sessions, requests, webhook, cancel, stripe, history, observations, subscriptions,
    open: () => actions.createPrepaymentSession('r'),
    pay: () => Object.assign(current(), { status: 'complete', payment_status: 'paid', payment_intent: 'pi_1' }),
    verify: () => actions.verifyPrepaymentSession('r', row.stripe_session),
    stats: () => ({ writes, emails, conflicts }) };
}

test('concurrent opens, cancellation, expiry and delayed completion', async () => {
  const f = fixture();
  const opens = await Promise.all(Array.from({ length: 10 }, f.open));
  assert.equal(f.sessions.size, 1);
  assert.ok(f.stats().conflicts > 0);
  assert.ok(opens.every(r => r.success && r.url === f.current().url));
  const params = [...f.requests.values()][0].params;
  assert.equal(params.line_items[0].price_data.unit_amount, 1500);
  assert.match(params.cancel_url, /cancel=true$/);
  assert.equal((await f.open()).url, opens[0].url);
  f.current().status = 'expired';
  const retry = await Promise.all([f.open(), f.open()]);
  assert.equal(f.sessions.size, 2);
  assert.notEqual(retry[0].url, opens[0].url);
  assert.equal(retry[0].url, retry[1].url);
  f.current().status = 'complete';
  assert.equal((await f.open()).success, false);
  assert.equal(await f.webhook(), 200);
  assert.equal(f.row.payment_status, 'pending');
  f.pay();
  assert.equal(await f.webhook({ type: 'checkout.session.async_payment_succeeded' }), 200);
  assert.equal(f.row.payment_status, 'paid');
  assert.equal((await f.open()).success, false);
});

test('lost Stripe response retries the same attempt', async () => {
  const f = fixture({ loseResponse: true });
  assert.equal((await f.open()).success, false);
  assert.equal((await f.open()).success, true);
  assert.equal(f.requests.size, 1);
});

for (const local of [false, true]) for (const bizum of [false, true]) {
  test(`webhook alone, tenant=${local}, simulated Bizum=${bizum}, card available`, async () => {
    const f = fixture({ local, bizum });
    assert.equal((await f.open()).success, true);
    assert.deepEqual(f.current().payment_method_types, bizum ? ['card', 'bizum'] : ['card']);
    assert.equal([...f.requests.values()][0].params.payment_method_types, undefined);
    f.pay();
    assert.equal(await f.webhook({ secret: 'wrong' }), 400);
    assert.equal(await f.webhook({ secret: local ? globalSecret : localSecret,
      query: local ? '' : '?tenant=t' }), 400);
    assert.equal(f.stats().writes, 0);
    assert.equal(await f.webhook(), 200);
    assert.equal(f.row.status, 'confirmed');
    assert.equal(await f.webhook(), 200);
    assert.equal(await f.webhook({ event: 'evt_2' }), 200);
    assert.equal(await f.webhook({ session: { ...f.current(), id: 'cs_test_other' } }), 500);
    f.current().payment_intent = 'pi_other';
    assert.equal(await f.webhook(), 500);
    assert.equal(f.row.stripe_intent, 'pi_1');
    assert.equal(f.stats().writes, 1);
    assert.equal(f.stats().emails, 1);
  });
}

test('tenant without a signing secret cannot launch checkout', async () => {
  const f = fixture({ local: true });
  delete process.env.STRIPE_TENANT_WEBHOOK_SECRETS;
  assert.equal((await f.open()).success, false);
  assert.equal(f.sessions.size, 0);
});

test('mismatches and concurrent signed event with client returns', async () => {
  const f = fixture();
  await f.open();
  const session = f.pay();
  for (const mismatch of [{ payment_status: 'unpaid' }, { amount_total: 1 }, { currency: 'usd' },
    { metadata: { reservationId: 'other' } }, { status: 'expired' }]) {
    f.sessions.set(session.id, { ...session, ...mismatch });
    assert.equal((await f.verify()).success, false);
  }
  assert.equal(f.stats().writes, 0);
  f.sessions.set(session.id, session);
  const results = await Promise.all([f.verify(), f.verify(), f.webhook()]);
  assert.equal(results[0].success, true);
  assert.equal(results[1].success, true);
  assert.equal(results[2], 200);
  assert.equal(f.stats().writes, 1);
  assert.equal(f.stats().emails, 1);
});

function legacy(f, changes = {}) {
  const session = { ...paid, id: 'cs_legacy', payment_intent: 'pi_old', ...changes };
  f.sessions.set(session.id, session);
  return session;
}

test('legacy open session is expired before a bound Checkout is issued', async () => {
  const f = fixture();
  f.row.stripe_legacy_pending = true;
  const old = legacy(f, { status: 'open', payment_status: 'unpaid' });
  const result = await f.open();
  assert.equal(result.success, true);
  assert.equal(old.status, 'expired');
  assert.equal(f.row.stripe_legacy_pending, false);
  assert.notEqual(f.row.stripe_session, old.id);
  assert.equal(f.requests.size, 1);
  // A late payment on the legacy link is not attached to the new attempt.
  Object.assign(old, { status: 'complete', payment_status: 'paid' });
  assert.equal(await f.webhook({ session: old }), 500);
  assert.equal(f.row.stripe_intent, null);
});

test('legacy session paid during expiry is confirmed and no new Checkout is issued', async () => {
  const f = fixture();
  f.row.stripe_legacy_pending = true;
  const old = legacy(f, { status: 'open', payment_status: 'unpaid' });
  f.stripe.checkout.sessions.expire = async () => {
    Object.assign(old, { status: 'complete', payment_status: 'paid' });
    throw new Error('already completed');
  };
  assert.equal((await f.open()).success, false);
  assert.equal(f.row.status, 'confirmed');
  assert.equal(f.row.stripe_intent, 'pi_old');
  assert.equal(f.requests.size, 0);
});

test('unflagged open, settling sessions, missing history or account mismatch block creation', async () => {
  const f = fixture();
  const old = legacy(f, { status: 'open', payment_status: 'unpaid' });
  assert.equal((await f.open()).success, false);
  assert.equal(old.status, 'open');
  f.row.stripe_legacy_pending = true;
  old.status = 'complete';
  assert.equal((await f.open()).success, false);
  assert.equal(f.observations.get(old.id).payment_status, 'unpaid');
  assert.equal(await f.cancel(), 409);
  assert.equal(f.row.status, 'pending');
  old.status = 'expired';
  for (const accounts of [[], ['acct_wrong'], ['acct_test', 'acct_missing']]) {
    process.env.STRIPE_DEPOSIT_ACCOUNTS = JSON.stringify({ t: accounts });
    assert.equal((await f.open()).success, false);
  }
  assert.equal(f.requests.size, 0);
});

for (const local of [false, true]) {
  test('legacy webhook without return, replay and distinct payment, local=' + local, async () => {
    const f = fixture({ local });
    const old = legacy(f);
    assert.equal(await f.webhook({ session: old }), 200);
    assert.equal(await f.webhook({ session: old }), 200);
    assert.equal(f.row.stripe_session, old.id);
    assert.equal(f.row.stripe_intent, 'pi_old');
    const other = legacy(f, { id: 'cs_second', payment_intent: 'pi_other' });
    assert.equal(await f.webhook({ session: other }), 500);
    assert.equal(f.observations.size, 2);
    assert.equal(f.stats().emails, 1);
    assert.equal(f.stats().writes, 1);
    assert.equal(await f.cancel(), 409);
    assert.equal((await f.open()).success, false);
  });
}

test('legacy already marked paid binds intent without sending a second receipt', async () => {
  const f = fixture();
  Object.assign(f.row, { status: 'confirmed', payment_status: 'paid' });
  assert.equal(await f.webhook({ session: legacy(f) }), 200);
  assert.equal(f.row.stripe_intent, 'pi_old');
  assert.equal(f.stats().emails, 0);
});

test('reservation cancellation expires each open Checkout before changing status', async () => {
  const f = fixture();
  await f.open();
  const session = f.current();
  const old = legacy(f, { status: 'open', payment_status: 'unpaid' });
  assert.equal(await f.cancel(), 200);
  assert.equal(session.status, 'expired');
  assert.equal(old.status, 'expired');
  assert.equal(f.row.status, 'cancelled');
  assert.equal((await f.open()).success, false);
});

test('provider wins cancellation race and payment is kept', async () => {
  const f = fixture();
  await f.open();
  f.stripe.checkout.sessions.expire = async () => { f.pay(); throw new Error('already completed'); };
  assert.equal(await f.cancel(), 409);
  assert.equal(f.row.status, 'confirmed');
  assert.equal(f.row.stripe_intent, 'pi_1');
  assert.equal(await f.webhook(), 200);
  assert.equal(f.stats().emails, 1);
});

test('missing URL within minimum window recovers by listing and never posts a short expiry', async () => {
  const f = fixture({ loseResponse: true });
  await f.open();
  f.row.stripe_expires_at = Math.floor(Date.now() / 1000) + 60;
  f.stripe.checkout.sessions.create = async () => assert.fail('short expiration');
  assert.equal((await f.open()).success, true);
  assert.equal(f.row.stripe_session, 'cs_test_1');
  const g = fixture({ loseResponse: true });
  await g.open();
  g.sessions.clear();
  g.row.stripe_expires_at = Math.floor(Date.now() / 1000) + 60;
  assert.equal((await g.open()).success, false);
  assert.equal(await g.cancel(), 409);
  g.row.stripe_expires_at = Math.floor(Date.now() / 1000) - 1;
  assert.equal((await g.open()).success, true);
  assert.equal(g.requests.size, 2);
});

test('only signed global subscription events update billing', async () => {
  const f = fixture();
  const event = { type: 'customer.subscription.updated', session: {
    id: 'sub_test', customer: 'cus_test', items: { data: [] }, status: 'active', metadata: { tenant_id: 't' },
  }};
  assert.equal(await f.webhook({ ...event, query: '?tenant=t', secret: localSecret }), 200);
  assert.equal(f.subscriptions.length, 0);
  assert.equal(await f.webhook(event), 200);
  assert.equal(f.subscriptions[0].stripe_subscription_id, 'sub_test');
});

test('historical account payment and incomplete pagination both prevent a new session', async () => {
  const f = fixture();
  process.env.STRIPE_DEPOSIT_ACCOUNTS = JSON.stringify({ t: ['acct_test', 'acct_old'] });
  process.env.STRIPE_DEPOSIT_HISTORY_KEYS = JSON.stringify({ acct_old: 'sk_test_history' });
  f.history.checkout.sessions.list = async function* () {
    yield { ...paid, metadata: { reservationId: 'other' } };
    yield { ...paid, id: 'cs_history', payment_intent: 'pi_old' };
  };
  assert.equal((await f.open()).success, false);
  assert.equal(f.observations.get('cs_history').account, 'acct_old');
  assert.equal(await f.cancel(), 409);
  f.history.checkout.sessions.list = async function* () {
    yield { ...paid, metadata: { reservationId: 'other' } };
    throw new Error('Stripe page unavailable');
  };
  assert.equal((await f.open()).success, false);
  assert.equal(await f.cancel(), 409);
  assert.equal(f.requests.size, 0);
  assert.equal(f.row.status, 'pending');
});

test('a concurrent attempt invalidates a cancellation snapshot', async () => {
  const f = fixture();
  f.stripe.checkout.sessions.list = async function* () { f.row.stripe_attempt = 'new_attempt'; };
  assert.equal(await f.cancel(), 409);
  assert.equal(f.row.status, 'pending');
  assert.equal(f.row.stripe_attempt, 'new_attempt');
});
