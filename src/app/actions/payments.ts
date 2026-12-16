'use server';

import Stripe from 'stripe';
import { createHash, randomUUID } from 'node:crypto';
import { createAdminClient } from '@/lib/supabase/admin';
import { signingSecret } from '@/lib/stripe-webhooks';
import { approvedAccounts, inspectDeposits, recordDeposit } from '@/lib/deposit-reconciliation';

// The payment URL is a bearer link. Never expose the tenant keys or contact details.
export async function getPrepayment(id: string) {
  const { data } = await createAdminClient().from('reservations')
    .select('reservation_number, date, time, party_size, payment_status, payment_method, prepayment_amount, prepayment_reason, bizum_phone, bizum_name, tenant:tenants(name)')
    .eq('id', id).eq('is_prepayment', true)
    .in('payment_status', ['pending', 'paid'])
    .in('status', ['pending', 'confirmed']).maybeSingle();
  // The assistant can request an advance on an older reservation with no method.
  return data && { ...data, payment_method: data.payment_method ?? 'online' };
}

function scope(key: string) {
  return createHash('sha256').update(key).digest('hex');
}

const unavailable = { success: false, error: 'El anticipo no está disponible o está en proceso.' };

export async function createPrepaymentSession(reservationId: string): Promise<{
  success: boolean; url?: string | null; error?: string;
}> {
  const db = createAdminClient();
  try {
    const origin = new URL(process.env.NEXT_PUBLIC_APP_URL || 'https://mesa-manager.vercel.app').origin;
    // Each contender reads the winner's attempt after a failed conditional write.
    for (let retry = 0; retry < 6; retry++) {
      const { data: res, error } = await db.from('reservations')
        .select('*, tenant:tenants(stripe_secret_key)').eq('id', reservationId).single();
      if (error || !res || !res.is_prepayment || res.stripe_intent ||
          (res.payment_method ?? 'online') !== 'online' ||
          res.payment_status !== 'pending' || res.status !== 'pending') return unavailable;

      const key = res.tenant?.stripe_secret_key || process.env.STRIPE_SECRET_KEY;
      const tenant = key === process.env.STRIPE_SECRET_KEY ? null : res.tenant_id;
      const amount = Math.round(Number(res.prepayment_amount) * 100);
      if (!key || key === 'dummy_key_for_build_time' || !signingSecret(tenant) ||
          !Number.isSafeInteger(amount) || amount <= 0) return unavailable;

      const stripe = new Stripe(key);
      const compare = (values: Record<string, unknown>) => {
        let q = db.from('reservations').update(values)
          .eq('id', res.id).eq('tenant_id', res.tenant_id).eq('status', 'pending')
          .eq('payment_status', 'pending').eq('is_prepayment', true)
          .eq('prepayment_amount', res.prepayment_amount).is('stripe_intent', null);
        q = res.payment_method == null ? q.is('payment_method', null) : q.eq('payment_method', 'online');
        q = res.stripe_attempt ? q.eq('stripe_attempt', res.stripe_attempt) : q.is('stripe_attempt', null);
        return (res.stripe_session ? q.eq('stripe_session', res.stripe_session) : q.is('stripe_session', null))
          .select('id').maybeSingle();
      };

      if (res.stripe_attempt && res.stripe_scope !== scope(key)) return unavailable;
      if (res.stripe_session) {
        if (approvedAccounts(res.tenant_id)[0] !== (await stripe.accounts.retrieveCurrent()).id) return unavailable;
        const session = await stripe.checkout.sessions.retrieve(res.stripe_session);
        if (session.metadata?.attempt !== res.stripe_attempt ||
            session.metadata?.reservationId !== res.id) return unavailable;
        if (session.status === 'open' && session.url) return { success: true, url: session.url };
        if (session.payment_status === 'paid') {
          await verifyPrepaymentSession(res.id, session.id);
          return unavailable;
        }
        // A completed session can still be awaiting settlement. Never replace it.
        if (session.status !== 'expired') return unavailable;
      }
      // PR 13 sessions carry no attempt and were never persisted. Expire them
      // before issuing a bound Checkout so the old link can no longer charge.
      const found = await inspectDeposits(res, stripe, res.stripe_legacy_pending ? 'legacy' : false);
      if (found.length) {
        const [{ session, current }] = found;
        if (found.length !== 1 || !current) return unavailable;
        if (!res.stripe_session && res.stripe_attempt && session.metadata?.attempt === res.stripe_attempt) {
          // Recover an accepted request whose response was lost, even when
          // replaying create would now violate Stripe's minimum lifetime.
          const recovered = await compare({ stripe_session: session.id });
          if (recovered.error) throw recovered.error;
          continue;
        }
        if (session.payment_status === 'paid') await verifyPrepaymentSession(res.id, session.id);
        // Legacy open, settling or unmatched sessions require reconciliation.
        return unavailable;
      }

      const remaining = res.stripe_expires_at - Math.floor(Date.now() / 1000);
      if (!res.stripe_attempt || res.stripe_session || remaining <= 0) {
        // An unpublished session cannot be paid: its URL is returned only after
        // persistence. Its fixed expiry also bounds recovery after a lost response.
        const claim = await compare({
          stripe_attempt: randomUUID(), stripe_scope: scope(key),
          stripe_expires_at: Math.floor(Date.now() / 1000) + 3600, stripe_session: null,
          stripe_legacy_pending: false,
        });
        if (claim.error) throw claim.error;
        continue;
      }

      // Avoid replacing an uncertain, in-flight request. Stripe requires at
      // least 30 minutes from creation and the network consumes some margin.
      if (remaining < 1860) return { success: false, error: 'Intento en revisión. Vuelve a intentarlo tras su vencimiento.' };
      try {
        // Immutable parameters for retries, including a retry after a network timeout.
        const session = await stripe.checkout.sessions.create({
          mode: 'payment',
          expires_at: res.stripe_expires_at,
          line_items: [{ quantity: 1, price_data: {
            currency: 'eur', unit_amount: amount, product_data: { name: 'Anticipo de reserva' },
          } }],
          success_url: `${origin}/payment/${res.id}?success=true&session_id={CHECKOUT_SESSION_ID}`,
          cancel_url: `${origin}/payment/${res.id}?cancel=true`,
          metadata: { reservationId: res.id, attempt: res.stripe_attempt, webhookTenant: tenant || '' },
        }, { idempotencyKey: `deposit:${res.stripe_attempt}` });
        const saved = await compare({ stripe_session: session.id });
        if (saved.error) throw saved.error;
        if (saved.data && session.status === 'open' && session.url) return { success: true, url: session.url };
      } catch (err) {
        if ((err as { statusCode?: number }).statusCode !== 409) throw err;
        await new Promise(resolve => setTimeout(resolve, 100 * (retry + 1)));
      }
    }
    return unavailable;
  } catch {
    return unavailable;
  }
}

/**
 * Verifica la sesión de Stripe Checkout tras el retorno exitoso y confirma la reserva
 */
export async function verifyPrepaymentSession(reservationId: string, sessionId: string):
  Promise<{ success: boolean; error?: string }> {
  try {
    const supabase = createAdminClient();

    // Fetch reservation to obtain tenant key
    const { data: res, error: resError } = await supabase
      .from('reservations')
      .select('*, tenant:tenants(stripe_secret_key)')
      .eq('id', reservationId)
      .single();

    if (resError || !res) {
      throw new Error('No se pudo encontrar la reserva.');
    }

    const stripeSecretKey = res.tenant?.stripe_secret_key || process.env.STRIPE_SECRET_KEY;

    if (!stripeSecretKey || stripeSecretKey === 'dummy_key_for_build_time') {
      throw new Error('La pasarela de pago (Stripe) no está configurada.');
    }

    if (!sessionId || (res.stripe_scope && res.stripe_scope !== scope(stripeSecretKey))) return unavailable;
    const stripeInstance = new Stripe(stripeSecretKey);
    const session = await stripeInstance.checkout.sessions.retrieve(sessionId);
    
    if (session.mode !== 'payment' || session.status !== 'complete' || session.payment_status !== 'paid') {
      return { success: false, error: 'El pago aún no ha sido completado por la entidad bancaria.' };
    }
    
    if (session.metadata?.reservationId !== reservationId || session.id !== sessionId) return unavailable;
    await recordDeposit((await stripeInstance.accounts.retrieveCurrent()).id, reservationId, session);
    if (!res.is_prepayment ||
        (res.payment_method ?? 'online') !== 'online' || session.currency !== 'eur' ||
        !session.amount_total || session.amount_total !== Math.round(Number(res.prepayment_amount) * 100)) {
      return { success: false, error: 'Los datos de la sesión de pago no coinciden con esta reserva.' };
    }
    
    const intent = typeof session.payment_intent === 'string' ? session.payment_intent : session.payment_intent?.id;
    const legacy = !res.stripe_attempt && !session.metadata.attempt;
    if (!intent || (!legacy && session.metadata.attempt !== res.stripe_attempt) ||
        (res.stripe_session && res.stripe_session !== sessionId)) return unavailable;
    if (res.payment_status === 'paid' && res.stripe_intent) return { success: res.stripe_intent === intent };
    const alreadyPaid = legacy && res.payment_status === 'paid';
    if (alreadyPaid && res.status !== 'confirmed') return unavailable;

    // Only the winner of the webhook/return race sends a receipt.
    let claim = supabase
      .from('reservations')
      .update({
        stripe_intent: intent,
        stripe_session: sessionId,
        stripe_scope: scope(stripeSecretKey),
        payment_status: 'paid',
        status: 'confirmed',
        updated_at: new Date().toISOString(),
      })
      .eq('id', reservationId)
      .eq('tenant_id', res.tenant_id)
      .is('stripe_intent', null)
      .eq('status', alreadyPaid ? 'confirmed' : 'pending')
      .eq('payment_status', alreadyPaid ? 'paid' : 'pending')
      .eq('is_prepayment', true)
      .eq('prepayment_amount', res.prepayment_amount);
    claim = legacy ? claim.is('stripe_attempt', null) : claim.eq('stripe_attempt', res.stripe_attempt);
    claim = res.stripe_session ? claim.eq('stripe_session', sessionId) : claim.is('stripe_session', null);
    const { data: claimed, error } = await (res.payment_method == null
      ? claim.is('payment_method', null)
      : claim.eq('payment_method', 'online')).select('id').maybeSingle();

    if (error) {
      console.error('Error al actualizar el estado de la reserva tras pago:', error);
      return { success: false, error: unavailable.error };
    }

    if (!claimed) {
      const { data, error } = await supabase.from('reservations')
        .select('payment_status, stripe_session, stripe_intent').eq('id', reservationId).maybeSingle();
      if (error) throw error;
      return { success: data?.payment_status === 'paid' && data.stripe_session === sessionId && data.stripe_intent === intent };
    }

    // Once payment status is successfully verified, trigger the final confirmation email to the guest.
    if (!alreadyPaid && res.guest_email) {
      try {
        const { sendReservationConfirmationEmail } = await import('@/app/actions/emails');
        // Fetch room name if available
        let roomName = 'Principal';
        if (res.room_id) {
          const { data: room } = await supabase
            .from('rooms')
            .select('name')
            .eq('id', res.room_id)
            .single();
          if (room) roomName = room.name;
        }

        await sendReservationConfirmationEmail({
          ...res,
          payment_status: 'paid',
          status: 'confirmed',
        }, roomName, `¡Hola <strong>${res.guest_name}</strong>! Hemos recibido correctamente tu pago de garantía de <strong>${res.prepayment_amount} €</strong> y tu reserva ha quedado completamente confirmada. ¡Te esperamos!`);
      } catch (emailErr) {
        console.error('Error sending confirmation email after Stripe verification:', emailErr);
      }
    }

    return { success: true };
  } catch {
    return { success: false, error: 'No se pudo procesar el anticipo.' };
  }
}

