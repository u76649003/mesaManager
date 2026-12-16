import { NextRequest, NextResponse } from 'next/server';
import Stripe from 'stripe';
import { createAdminClient } from '@/lib/supabase/admin';
import { signingSecret } from '@/lib/stripe-webhooks';
import { recordDeposit } from '@/lib/deposit-reconciliation';

const stripe = new Stripe(process.env.STRIPE_SECRET_KEY || 'dummy_key_for_build_time');

async function updateTenantSubscription(subscription: any) {
  const adminSupabase = createAdminClient();
  const customerId = subscription.customer as string;
  const tenantId = subscription.metadata?.tenant_id;

  // Determine the plan
  const priceId = subscription.items.data[0]?.price.id;
  let plan: 'basic' | 'pro' | 'trial' = 'basic';
  if (priceId === process.env.STRIPE_PRICE_PRO || subscription.metadata?.plan === 'pro') {
    plan = 'pro';
  } else if (priceId === process.env.STRIPE_PRICE_BASIC || subscription.metadata?.plan === 'basic') {
    plan = 'basic';
  }

  // Determine status
  let status: 'active' | 'inactive' | 'past_due' | 'cancelled' = 'inactive';
  if (subscription.status === 'active' || subscription.status === 'trialing') {
    status = 'active';
  } else if (subscription.status === 'past_due') {
    status = 'past_due';
  } else if (subscription.status === 'canceled' || subscription.status === 'unpaid') {
    status = 'cancelled';
  }

  const endsAt = subscription.current_period_end 
    ? new Date(subscription.current_period_end * 1000).toISOString()
    : null;

  // Update query
  let query = adminSupabase.from('tenants').update({
    subscription_plan: plan,
    subscription_status: status,
    subscription_ends_at: endsAt,
    stripe_subscription_id: subscription.id,
    stripe_customer_id: customerId,
  });

  if (tenantId) {
    query = query.eq('id', tenantId);
  } else {
    query = query.eq('stripe_customer_id', customerId);
  }

  const { error } = await query;
  if (error) {
    console.error('Error updating tenant subscription in Supabase:', error);
    throw error;
  }
  console.log(`Successfully updated tenant. Plan: ${plan}, Status: ${status}`);
}

export async function POST(req: NextRequest) {
  const body = await req.text();
  const signature = req.headers.get('stripe-signature');

  if (!signature) {
    return NextResponse.json({ error: 'Missing signature' }, { status: 400 });
  }

  let event: Stripe.Event;
  const tenant = new URL(req.url).searchParams.get('tenant');

  try {
    const secret = signingSecret(tenant);
    if (!secret) throw new Error('Unconfigured endpoint');
    event = stripe.webhooks.constructEvent(body, signature, secret);
  } catch {
    return NextResponse.json({ error: 'Invalid signature' }, { status: 400 });
  }

  if (tenant !== null && !event.type.startsWith('checkout.session.')) {
    return NextResponse.json({ received: true });
  }
  try {
    switch (event.type) {
      case 'customer.subscription.created':
      case 'customer.subscription.updated': {
        const subscription = event.data.object as any;
        await updateTenantSubscription(subscription);
        break;
      }

      case 'customer.subscription.deleted': {
        const subscription = event.data.object as any;
        await updateTenantSubscription(subscription);
        break;
      }

      case 'invoice.payment_succeeded': {
        const invoice = event.data.object as any;
        if (invoice.subscription) {
          const subscription = await stripe.subscriptions.retrieve(invoice.subscription as string);
          await updateTenantSubscription(subscription as any);
        }
        break;
      }

      case 'invoice.payment_failed': {
        const invoice = event.data.object as any;
        if (invoice.subscription) {
          const subscription = await stripe.subscriptions.retrieve(invoice.subscription as string);
          await updateTenantSubscription(subscription as any);
        }
        break;
      }

      case 'checkout.session.async_payment_succeeded':
      case 'checkout.session.async_payment_failed':
      case 'checkout.session.completed': {
        const session = event.data.object;
        const id = session.metadata?.reservationId;
        if (id && session.mode === 'payment') {
          // Legacy sessions carry reservationId only. Resolve the signing
          // endpoint from the reservation instead of trusting a query string.
          const { data: owner, error } = await createAdminClient().from('reservations')
            .select('tenant_id, tenant:tenants!inner(stripe_secret_key)').eq('id', id).single();
          if (error || !owner) throw new Error('Reservation unavailable');
          const restaurant = Array.isArray(owner.tenant) ? owner.tenant[0] : owner.tenant;
          const key = restaurant?.stripe_secret_key || process.env.STRIPE_SECRET_KEY;
          if (tenant !== (key === process.env.STRIPE_SECRET_KEY ? null : owner.tenant_id) ||
              (session.metadata?.attempt && (session.metadata.webhookTenant || null) !== tenant)) {
            return NextResponse.json({ error: 'Wrong endpoint' }, { status: 400 });
          }
          if (session.payment_status !== 'paid') {
            const client = new Stripe(key!);
            const fresh = await client.checkout.sessions.retrieve(session.id);
            if (fresh.metadata?.reservationId !== id) throw new Error('Deposit mismatch');
            if (fresh.payment_status !== 'paid') {
              await recordDeposit((await client.accounts.retrieveCurrent()).id, id, fresh);
              if (event.type === 'checkout.session.async_payment_failed') {
                console.error('Settlement failed, reconcile before retrying', { id, session: session.id });
              }
              break;
            }
          }
          // Re-fetch under the reservation's Stripe account, just like the browser return.
          const { verifyPrepaymentSession } = await import('@/app/actions/payments');
          const result = await verifyPrepaymentSession(id, session.id);
          if (!result.success) {
            console.error('Stripe deposit needs reconciliation', { event: event.id, id, session: session.id });
            throw new Error('No se pudo verificar el anticipo');
          }
        }
        break;
      }

      default:
        console.log('Unhandled Stripe event:', event.type);
    }
  } catch (error: any) {
    console.error(`Error processing webhook event ${event.type}:`, error);
    return NextResponse.json({ error: error.message }, { status: 500 });
  }

  return NextResponse.json({ received: true });
}
