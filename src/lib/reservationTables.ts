// Mesas de una reserva en el modal de alta/edición (QA humo F1/F2).
// Versión previa al arreglo: reproduce la lógica que tenía ReservationModal.

type GroupLike = { id: string; member_table_ids: string[] };
type ReservationTablesLike = { table_id?: string | null; group_id?: string | null };

export function resolveReservationTables(res: ReservationTablesLike, groups: GroupLike[]): string[] | null {
  if (res.group_id) {
    const group = groups.find((g) => g.id === res.group_id);
    return group ? group.member_table_ids : [];
  }
  if (res.table_id) return [res.table_id];
  return [];
}

export function tableFieldsForUpdate(opts: {
  touched: boolean;
  tableId?: string;
  groupId?: string;
  roomId?: string;
}): { table_id?: string | null; group_id?: string | null; room_id?: string | null } {
  return { table_id: opts.tableId, group_id: opts.groupId, room_id: opts.roomId };
}

const FK_FIELDS = ['table_id', 'group_id', 'shift_id', 'waiter_id', 'room_id'] as const;

export function sanitizeReservationUpdate(updates: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = { ...updates };
  delete out.room;
  delete out.shift;
  delete out.table;
  delete out.waiter;
  for (const fk of FK_FIELDS) {
    if (fk in out && (out[fk] === '' || out[fk] === undefined)) out[fk] = null;
  }
  return out;
}
