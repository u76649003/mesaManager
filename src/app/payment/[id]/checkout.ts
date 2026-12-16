export function shouldOpenCheckout(
  reservation: { payment_status: string; payment_method: string },
  params: Pick<URLSearchParams, 'get' | 'has'>,
) {
  return reservation.payment_status === 'pending' && reservation.payment_method === 'online' &&
    params.get('success') !== 'true' && !params.has('cancel');
}
