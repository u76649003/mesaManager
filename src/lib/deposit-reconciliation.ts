import Stripe from 'stripe';
import { createAdminClient } from '@/lib/supabase/admin';

type Reservation = { id: string; tenant_id: string; stripe_session?: string };

// 'legacy' closes only sessions issued before AND-004 (no attempt metadata).
type Close = boolean | 'legacy';

export function approvedAccounts(tenant: string): string[] {
  const accounts = JSON.parse(process.env.STRIPE_DEPOSIT_ACCOUNTS || '{}')[tenant];
  if (!Array.isArray(accounts) || !accounts.length || new Set(accounts).size !== accounts.length ||
      accounts.some(id => typeof id !== 'string' || !id.startsWith('acct_'))) throw new Error('Pending account review');
  return accounts;
}

// Only enable tenants whose full account history has been approved at cutover.
// The first account must be the current one. Missing historical credentials
// or an incomplete Stripe page must never be treated as an empty inventory.
export async function inspectDeposits(res: Reservation, current: Stripe, cancel: Close = false) {
  const accounts = approvedAccounts(res.tenant_id);
  const history = JSON.parse(process.env.STRIPE_DEPOSIT_HISTORY_KEYS || '{}');
  const found: { session: Stripe.Checkout.Session; current: boolean }[] = [];
  for (const [index, account] of accounts.entries()) {
    if (index && !history[account]) throw new Error('Missing historical key');
    const stripe = index ? new Stripe(history[account]) : current;
    if ((await stripe.accounts.retrieveCurrent()).id !== account) throw new Error('Account mismatch');
    const sessions = stripe.checkout.sessions.list({ limit: 100 });
    let sawBound = false;
    for await (const candidate of sessions) {
      if (candidate.metadata?.reservationId !== res.id || candidate.mode !== 'payment') continue;
      if (candidate.id === res.stripe_session) sawBound = true;
      let session = candidate;
      if (session.status === 'open' && (cancel === true || (cancel === 'legacy' && !session.metadata?.attempt))) {
        try {
          session = await stripe.checkout.sessions.expire(session.id);
        } catch {
          // Payment can win the race with expire. Read the final provider state.
          session = await stripe.checkout.sessions.retrieve(session.id);
        }
      }
      if (session.status === 'expired' && session.payment_status === 'unpaid' &&
          !session.after_expiration?.recovery?.enabled) continue;
      found.push({ session, current: index === 0 });
      if (session.status !== 'open') await recordDeposit(account, res.id, session);
    }
    if (!index && res.stripe_session && !sawBound) throw new Error('Missing bound Checkout');
  }
  return found;
}

export async function recordDeposit(account: string, reservation: string, session: Stripe.Checkout.Session) {
  const { error } = await createAdminClient().from('stripe_deposit_observations').upsert({
    account, reservation_id: reservation, session_id: session.id,
    intent: typeof session.payment_intent === 'string' ? session.payment_intent : session.payment_intent?.id,
    amount: session.amount_total, currency: session.currency, payment_status: session.payment_status,
  }, { onConflict: 'account,session_id,payment_status' });
  if (error) throw error;
}
