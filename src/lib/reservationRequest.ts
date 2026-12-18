// Reuse a pending request across reloads. Persist neither guest fields nor credentials.
export async function pendingReservation(tenant: string, actor: string, channel: string, body: object) {
  const bytes = new TextEncoder().encode(JSON.stringify(body, Object.keys(body).sort()));
  const hash = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
  const slot = ['reservation', tenant, actor, channel, ...hash].join(':');
  const id = localStorage.getItem(slot) ?? crypto.randomUUID();
  localStorage.setItem(slot, id);
  return {
    id,
    acknowledge() {
      if (localStorage.getItem(slot) === id) localStorage.removeItem(slot);
    },
  };
}
