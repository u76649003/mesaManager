export async function cancelReservation(id: string, remove = false) {
  const response = await fetch('/api/reservations/cancel', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ id, remove }),
  });
  const result = await response.json().catch(() => null);
  if (!response.ok) throw new Error(result?.error || 'No se pudo cancelar la reserva.');
  return result;
}
