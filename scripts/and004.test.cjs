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
  const row = { ...pending, tenant: { stripe_secret_key: local ? 'sk_test_t' : null },
    stripe_attempt: null, stripe_session: null, stripe_intent: null };
  const sessions = new Map(), requests = new Map();
  let writes = 0, emails = 0, conflicts = 0;
  const db = { from() {
    const filters = {};
    let change;
    return {
      select() { return this; },
      eq(key, value) { filters[key] = value; return this; },
      is(key, value) { return this.eq(key, value); },
      update(values) { change = values; return this; },
      single() { return { data: { ...row } }; },
      maybeSingle() {
        if (Object.keys(filters).some(key => filters[key] !== row[key])) return { data: null };
        if (change) {
          Object.assign(row, change);
          if (change.stripe_intent) writes++;
        }
        return this.single();
      },
    };
  }};
  const stripe = new Stripe(globalKey);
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
      if (key !== globalKey && key !== row.tenant.stripe_secret_key) throw new Error('unexpected key');
      return stripe;
    },
    '@/lib/stripe-webhooks': load('src/lib/stripe-webhooks.ts'),
    '@/lib/supabase/admin': { createAdminClient: () => db },
    '@/app/actions/emails': { sendReservationConfirmationEmail: () => emails++ },
  };
  const actions = load('src/app/actions/payments.ts', mocks);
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
  return { row, current, sessions, requests, webhook, open: () => actions.createPrepaymentSession('r'),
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
