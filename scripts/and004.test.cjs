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

test('verified return and signed webhook claim the deposit once', async () => {
  process.env.STRIPE_SECRET_KEY = 'sk_test_fixture';
  process.env.STRIPE_WEBHOOK_SECRET = 'whsec_fixture';
  const row = { ...pending };
  let session, writes = 0, emails = 0, options;
  const db = { from() {
    const filters = {};
    let change;
    return {
      select() { return this; },
      eq(key, value) { filters[key] = value; return this; },
      update(values) { change = values; return this; },
      single() { return { data: { ...row } }; },
      maybeSingle() {
        if (Object.keys(filters).some(key => filters[key] !== row[key])) return { data: null };
        if (change) { Object.assign(row, change); writes++; }
        return this.single();
      },
    };
  }};
  const stripe = new Stripe(process.env.STRIPE_SECRET_KEY);
  stripe.checkout.sessions.retrieve = async () => session;
  stripe.checkout.sessions.create = async params => { options = params; return { url: 'https://example.org' }; };
  const mocks = {
    stripe: function () { return stripe; },
    '@/lib/supabase/admin': { createAdminClient: () => db },
    '@/app/actions/emails': { sendReservationConfirmationEmail: () => emails++ },
  };
  const actions = load('src/app/actions/payments.ts', mocks);
  const { POST } = load('src/app/api/webhooks/stripe/route.ts', { ...mocks, '@/app/actions/payments': actions });
  await actions.createPrepaymentSession('r');
  assert.equal(options.payment_method_types, undefined);
  assert.equal(options.line_items[0].price_data.unit_amount, 1500);
  assert.match(options.cancel_url, /cancel=true$/);
  const verify = () => actions.verifyPrepaymentSession('r', paid.id);
  for (const mismatch of [{ payment_status: 'unpaid' }, { amount_total: 1 }, { currency: 'usd' },
    { metadata: { reservationId: 'other' } }, { status: 'expired' }]) {
    session = { ...paid, ...mismatch };
    assert.equal((await verify()).success, false);
  }
  assert.equal(writes, 0);
  session = paid;
  const payload = JSON.stringify({ type: 'checkout.session.completed', data: { object: paid } });
  const signature = stripe.webhooks.generateTestHeaderString({ payload, secret: process.env.STRIPE_WEBHOOK_SECRET });
  const webhook = () => POST(new Request('https://example.org', {
    method: 'POST', body: payload, headers: { 'stripe-signature': signature },
  }));
  assert.equal((await webhook()).status, 200);
  assert.equal(writes, 1);
  Object.assign(row, pending);
  const results = await Promise.all([verify(), verify(), webhook()]);
  assert.equal(results[0].success, true);
  assert.equal(results[1].success, true);
  assert.equal(results[2].status, 200);
  assert.equal((await webhook()).status, 200);
  assert.equal(row.status, 'confirmed');
  assert.equal(writes, 2);
  assert.equal(emails, 2);
});
