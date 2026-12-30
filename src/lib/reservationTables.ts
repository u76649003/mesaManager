// Mesas de una reserva en el modal de alta/edición (QA humo F1/F2).
//
// La store del plano (useFloorStore) solo tiene las mesas y uniones del salón
// que el plano tiene abierto; en la Agenda abierta por URL está vacía. El modal
// no puede deducir de ahí que la reserva "no tiene mesa": "no cargado" no es
// "vacío". Estas funciones separan los dos casos para que una edición nunca
// borre ni reasigne mesas por datos que no se han cargado.

type GroupLike = { id: string; member_table_ids: string[] };
type ReservationTablesLike = { table_id?: string | null; group_id?: string | null };

/**
 * Mesas actuales de la reserva.
 * - `[]`: la reserva no tiene mesa.
 * - `null`: no se sabe (su unión no está entre los grupos cargados).
 */
export function resolveReservationTables(res: ReservationTablesLike, groups: GroupLike[]): string[] | null {
  if (res.group_id) {
    const group = groups.find((g) => g.id === res.group_id);
    return group && group.member_table_ids.length > 0 ? [...group.member_table_ids] : null;
  }
  if (res.table_id) return [res.table_id];
  return [];
}

/**
 * Campos de mesa que viajan en ui_update_reservation al editar.
 * Si el usuario no ha cambiado la selección no se envía ninguno: el servidor
 * conserva las mesas y la sala que ya tiene (y sigue comprobando solapes si
 * cambian fecha u hora). Solo una elección explícita, incluida "Sin mesa", se envía.
 */
export function tableFieldsForUpdate(opts: {
  touched: boolean;
  tableId?: string;
  groupId?: string;
  roomId?: string;
}): { table_id?: string | null; group_id?: string | null; room_id?: string | null } {
  if (!opts.touched) return {};
  return { table_id: opts.tableId ?? null, group_id: opts.groupId ?? null, room_id: opts.roomId ?? null };
}

/** Une dos listas por id; gana `primary` (la store del plano está más al día en estado). */
export function mergeById<T extends { id: string }>(primary: T[], secondary: T[]): T[] {
  const seen = new Set(primary.map((x) => x.id));
  return [...primary, ...secondary.filter((x) => !seen.has(x.id))];
}

const FK_FIELDS = ['table_id', 'group_id', 'shift_id', 'waiter_id', 'room_id'] as const;

/**
 * Limpia el parche de useReservationStore.updateReservation antes de la RPC.
 * Un FK `undefined` no viaja (el servidor conserva su valor); solo `''` o
 * `null` explícitos lo vacían.
 */
export function sanitizeReservationUpdate(updates: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = { ...updates };
  delete out.room;
  delete out.shift;
  delete out.table;
  delete out.waiter;
  for (const key of Object.keys(out)) {
    if (out[key] === undefined) delete out[key];
  }
  for (const fk of FK_FIELDS) {
    if (fk in out && out[fk] === '') out[fk] = null;
  }
  return out;
}
