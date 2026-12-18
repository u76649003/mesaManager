// A correction after a lost response must reach the server under the same UUID.
// Keep a single unresolved intent per restaurant, actor and entry point.
export async function pendingReservation(tenant: string, actor: string, channel: string) {
  const slot = ['reservation-v2', tenant, actor, channel].join(':');
  const claim = () => {
    const id = localStorage.getItem(slot) ?? crypto.randomUUID();
    localStorage.setItem(slot, id);
    return id;
  };
  const id = navigator.locks ? await navigator.locks.request(slot, claim) : claim();
  const acknowledge = () => {
    if (localStorage.getItem(slot) === id) localStorage.removeItem(slot);
  };
  return {
    id,
    acknowledge,
    resolveConflict() {
      if (window.confirm('Ya existe una reserva con los datos anteriores. Comprueba la agenda. ¿Cerrar este reintento para iniciar otra alta? No se enviará nada ahora.')) {
        acknowledge();
      }
    },
  };
}
