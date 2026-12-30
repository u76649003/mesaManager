// Mensajes legibles para los errores de las RPC de ajustes, personal, plano e importador
// (20261230030000_ui_settings_write_rpcs.sql y 20261229100000_ui_floor_editor_rpcs.sql).
// La UI nunca debe mostrar el código crudo (settings_forbidden, 42501, PT409…).

export type SettingsArea = 'ajustes' | 'personal' | 'plano' | 'importador';

const FORBIDDEN: Record<SettingsArea, string> = {
  ajustes: 'No tienes permiso para cambiar los ajustes del restaurante.',
  personal: 'No tienes permiso para gestionar el personal.',
  plano: 'No tienes permiso para editar el plano.',
  importador: 'No tienes permiso para importar planos.',
};

const INVALID: Record<SettingsArea, string> = {
  ajustes: 'Revisa los datos: hay algún valor no válido.',
  personal: 'Revisa los datos: el nombre es obligatorio (hasta 120 caracteres), el teléfono hasta 50 y el email hasta 254.',
  plano: 'Revisa los datos: hay algún valor no válido.',
  importador: 'El plano detectado tiene datos no válidos. Prueba con otra imagen.',
};

const OWNER_HINT = ' Solo el propietario o un encargado pueden hacerlo.';

export const SESSION_EXPIRED_MESSAGE = 'Tu sesión ha caducado. Vuelve a iniciar sesión.';
export const NETWORK_MESSAGE = 'No se pudo conectar con el servidor. Revisa la conexión y vuelve a intentarlo.';
export const WAITER_ACTIVE_MESSAGE = 'Da de baja al camarero antes de eliminarlo.';
export const GENERIC_MESSAGE = 'No se pudo completar la operación. Vuelve a intentarlo.';

type ErrorLike = { code?: unknown; message?: unknown; status?: unknown; name?: unknown };

function parts(error: unknown): { code: string; message: string; status: number | null; name: string } {
  if (typeof error === 'string') return { code: '', message: error, status: null, name: '' };
  if (!error || typeof error !== 'object') return { code: '', message: '', status: null, name: '' };
  const e = error as ErrorLike;
  return {
    code: typeof e.code === 'string' ? e.code : '',
    message: typeof e.message === 'string' ? e.message : '',
    status: typeof e.status === 'number' ? e.status : null,
    name: typeof e.name === 'string' ? e.name : '',
  };
}

/** Clasifica el error de una RPC. Exportado para las pruebas y para decidir (p. ej. abortar el importador). */
export function settingsErrorKind(error: unknown):
  | 'forbidden' | 'invalid' | 'room_in_use' | 'waiter_active' | 'in_use' | 'table_in_use' | 'table_seated' | 'table_stale'
  | 'session' | 'network' | 'unknown' {
  const { code, message, status, name } = parts(error);
  const msg = message.toLowerCase();
  if (msg.includes('settings_forbidden') || msg.includes('group_forbidden') || code === '42501' || status === 403) {
    return 'forbidden';
  }
  if (msg.includes('room_in_use')) return 'room_in_use';
  // 409 de ui_delete_waiter (#73): solo se borra personal dado de baja.
  if (msg.includes('waiter_active')) return 'waiter_active';
  if (msg.includes('table_in_use')) return 'table_in_use';
  if (msg.includes('table_has_seated_reservation')) return 'table_seated';
  if (msg.includes('table_transition_rejected')) return 'table_stale';
  if (msg.includes('settings_invalid') || msg.includes('table_invalid') || code === '22023'
      || code === '22P02' || code === '23514' || code === '23502') {
    return 'invalid';
  }
  if (code === 'PT409' || status === 409) return 'in_use';
  if (code === 'PGRST301' || code === 'PGRST303' || status === 401 || msg.includes('jwt expired')
      || msg.includes('not authenticated')) {
    return 'session';
  }
  if (msg.includes('failed to fetch') || msg.includes('fetch failed') || msg.includes('networkerror')
      || msg.includes('network request failed') || name === 'AbortError' || msg.includes('load failed')) {
    return 'network';
  }
  return 'unknown';
}

/** Mensaje en español para mostrar al usuario. Nunca devuelve el código ni el texto técnico. */
export function settingsErrorMessage(error: unknown, area: SettingsArea): string {
  switch (settingsErrorKind(error)) {
    case 'forbidden': return FORBIDDEN[area] + OWNER_HINT;
    case 'invalid': return INVALID[area];
    case 'room_in_use': return 'No se puede eliminar el salón: tiene reservas o mesas ocupadas.';
    case 'waiter_active': return WAITER_ACTIVE_MESSAGE;
    case 'in_use': return 'No se puede eliminar porque está en uso.';
    case 'table_in_use': return 'La mesa está ocupada o tiene reservas pendientes.';
    case 'table_seated': return 'La mesa tiene una reserva sentada: termínala primero.';
    case 'table_stale': return 'La mesa ya no está en ese estado. Recarga el plano.';
    case 'session': return SESSION_EXPIRED_MESSAGE;
    case 'network': return NETWORK_MESSAGE;
    default: return GENERIC_MESSAGE;
  }
}
