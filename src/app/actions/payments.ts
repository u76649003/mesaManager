'use server';

import Stripe from 'stripe';
import { createAdminClient } from '@/lib/supabase/admin';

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

/**
 * Crea una sesión de Stripe Checkout para el prepago de una reserva
 */
export async function createPrepaymentSession(reservationId: string) {
  try {
    const supabase = createAdminClient();
    
    // Fetch reservation
    const { data: res, error: resError } = await supabase
      .from('reservations')
      .select('*, tenant:tenants(*)')
      .eq('id', reservationId)
      .single();

    if (resError || !res) {
      throw new Error('No se pudo encontrar la reserva en la base de datos.');
    }

    if (!res.is_prepayment || (res.payment_method ?? 'online') !== 'online' ||
        res.payment_status !== 'pending' || res.status !== 'pending') {
      throw new Error('No hay un anticipo online pendiente.');
    }
    const origin = new URL(process.env.NEXT_PUBLIC_APP_URL || 'https://mesa-manager.vercel.app').origin;

    // Use tenant-specific stripe key OR global fallback
    const stripeSecretKey = res.tenant?.stripe_secret_key || process.env.STRIPE_SECRET_KEY;

    if (!stripeSecretKey || stripeSecretKey === 'dummy_key_for_build_time') {
      throw new Error('La pasarela de pago (Stripe) no está configurada para este restaurante.');
    }

    const stripeInstance = new Stripe(stripeSecretKey);
    const amountInCents = Math.round(Number(res.prepayment_amount) * 100);
    if (!Number.isSafeInteger(amountInCents) || amountInCents <= 0) {
      throw new Error('El importe del prepago debe ser mayor que 0 €.');
    }

    const session = await stripeInstance.checkout.sessions.create({
      // Dynamic payment methods: Stripe filters the account configuration for EUR Checkout.
      line_items: [{
        price_data: {
          currency: 'eur',
          product_data: {
            name: `Garantía de Reserva - ${res.guest_name}`,
            description: res.prepayment_reason || 'Depósito para confirmación de mesa',
          },
          unit_amount: amountInCents,
        },
        quantity: 1,
      }],
      mode: 'payment',
      success_url: `${origin}/payment/${res.id}?success=true&session_id={CHECKOUT_SESSION_ID}`,
      cancel_url: `${origin}/payment/${res.id}?cancel=true`,
      metadata: {
        reservationId: res.id,
      },
    });

    return { success: true, url: session.url };
  } catch (error: any) {
    console.error('Error al crear sesión de Stripe Checkout:', error);
    return { success: false, error: 'No se pudo procesar el anticipo.' };
  }
}

/**
 * Verifica la sesión de Stripe Checkout tras el retorno exitoso y confirma la reserva
 */
export async function verifyPrepaymentSession(reservationId: string, sessionId: string) {
  try {
    const supabase = createAdminClient();

    // Fetch reservation to obtain tenant key
    const { data: res, error: resError } = await supabase
      .from('reservations')
      .select('*, tenant:tenants(*)')
      .eq('id', reservationId)
      .single();

    if (resError || !res) {
      throw new Error('No se pudo encontrar la reserva.');
    }

    const stripeSecretKey = res.tenant?.stripe_secret_key || process.env.STRIPE_SECRET_KEY;

    if (!stripeSecretKey || stripeSecretKey === 'dummy_key_for_build_time') {
      throw new Error('La pasarela de pago (Stripe) no está configurada.');
    }

    const stripeInstance = new Stripe(stripeSecretKey);
    const session = await stripeInstance.checkout.sessions.retrieve(sessionId);
    
    if (session.mode !== 'payment' || session.status !== 'complete' || session.payment_status !== 'paid') {
      return { success: false, error: 'El pago aún no ha sido completado por la entidad bancaria.' };
    }
    
    if (session.metadata?.reservationId !== reservationId || !res.is_prepayment ||
        (res.payment_method ?? 'online') !== 'online' || session.currency !== 'eur' ||
        !session.amount_total || session.amount_total !== Math.round(Number(res.prepayment_amount) * 100)) {
      return { success: false, error: 'Los datos de la sesión de pago no coinciden con esta reserva.' };
    }
    
    if (res.payment_status === 'paid') return { success: true };

    // Only the winner of the webhook/return race sends a receipt.
    const claim = supabase
      .from('reservations')
      .update({
        payment_status: 'paid',
        status: 'confirmed',
        updated_at: new Date().toISOString(),
      })
      .eq('id', reservationId)
      .eq('tenant_id', res.tenant_id)
      .eq('status', 'pending')
      .eq('payment_status', 'pending')
      .eq('is_prepayment', true)
      .eq('prepayment_amount', res.prepayment_amount);
    const { data: claimed, error } = await (res.payment_method == null
      ? claim.is('payment_method', null)
      : claim.eq('payment_method', 'online')).select('id').maybeSingle();

    if (error) {
      console.error('Error al actualizar el estado de la reserva tras pago:', error);
      return { success: false, error: error.message };
    }

    if (!claimed) {
      const { data, error } = await supabase.from('reservations')
        .select('payment_status').eq('id', reservationId).maybeSingle();
      if (error) throw error;
      return { success: data?.payment_status === 'paid' };
    }

    // Once payment status is successfully verified, trigger the final confirmation email to the guest.
    if (res.guest_email) {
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
  } catch (error: any) {
    console.error('Error al verificar la sesión de pago:', error);
    return { success: false, error: 'No se pudo procesar el anticipo.' };
  }
}

