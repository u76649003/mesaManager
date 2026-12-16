import { createClient as createTokenClient } from '@supabase/supabase-js';
import { createClient } from '@/lib/supabase/server';
import { createAdminClient } from '@/lib/supabase/admin';
import { inspectDeposits } from '@/lib/deposit-reconciliation';
import { verifyPrepaymentSession } from '@/app/actions/payments';
import Stripe from 'stripe';

const conflict = (message: string) => Response.json({ error: message }, { status: 409 });

export async function POST(request: Request) {
  const token = request.headers.get('authorization');
  if (!request.headers.get('content-type')?.startsWith('application/json')) {
    return new Response(null, { status: 415 });
  }
  const user = token
    ? createTokenClient(process.env.NEXT_PUBLIC_SUPABASE_URL!, process.env.NEXT_PUBLIC_SUPABASE_ANON_KEY!,
        { global: { headers: { Authorization: token } } })
    : await createClient();
  const { id, remove } = await request.json();
  // Authorize by the caller's RLS view before touching any Stripe account.
  const { data: visible } = await user.from('reservations').select('tenant_id').eq('id', id).single();
  if (!visible) return new Response(null, { status: 403 });
  const db = createAdminClient();
  const { data: res } = await db.from('reservations').select('*, tenant:tenants(stripe_secret_key)')
    .eq('id', id).eq('tenant_id', visible.tenant_id).single();
  if (!res) return new Response(null, { status: 404 });
  if (res.status === 'completed') return conflict('La reserva ya ha finalizado.');
  const result = () => Response.json({ id, reservation_number: res.reservation_number, status: 'cancelled' });
  if (!res.is_prepayment || (res.payment_method ?? 'online') !== 'online') {
    const table = user.from('reservations');
    const { error, data } = await (remove ? table.delete() : table.update({ status: 'cancelled' }))
      .eq('id', id).select('id').single();
    return error || !data ? conflict('No se pudo cancelar la reserva.') : result();
  }
  if (res.status === 'cancelled') return result();
  const paid = 'Anticipo cobrado. Revisa el pago antes de cancelar.';
  if (res.payment_status === 'paid' || res.stripe_intent) return conflict(paid);
  if (res.payment_status !== 'pending' || res.status !== 'pending') return conflict('Revisa la reserva.');
  try {
    const stripe = new Stripe(res.tenant?.stripe_secret_key || process.env.STRIPE_SECRET_KEY!);
    const found = await inspectDeposits(res, stripe, true);
    const payments = found.filter(item => item.session.payment_status === 'paid');
    if (payments.length) {
      if (payments.length === 1 && payments[0].current) {
        await verifyPrepaymentSession(id, payments[0].session.id);
      }
      return conflict(paid);
    }
    if (found.length || (res.stripe_attempt && !res.stripe_session && res.stripe_expires_at > Date.now() / 1000)) {
      return conflict('Checkout en curso o pendiente de liquidación. Vuelve a intentarlo más tarde.');
    }
    // A concurrent claim or confirmation invalidates this exact snapshot.
    let update = db.from('reservations').update({
      status: 'cancelled', stripe_session: null, stripe_attempt: null, stripe_expires_at: null,
    }).eq('id', id).eq('tenant_id', visible.tenant_id).eq('status', 'pending')
      .eq('payment_status', 'pending').eq('is_prepayment', true)
      .eq('prepayment_amount', res.prepayment_amount).is('stripe_intent', null);
    update = res.payment_method == null ? update.is('payment_method', null) : update.eq('payment_method', 'online');
    update = res.stripe_attempt ? update.eq('stripe_attempt', res.stripe_attempt) : update.is('stripe_attempt', null);
    update = res.stripe_session ? update.eq('stripe_session', res.stripe_session) : update.is('stripe_session', null);
    const { data, error } = await update.select('id').single();
    if (!error && data) return result();
  } catch {
    // Provider or inventory failure must leave the reservation unchanged.
  }
  return conflict('No se pudo verificar el cierre de Checkout. Revisa el anticipo.');
}
