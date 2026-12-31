// #88: borrar un salón con mesas pide confirmación (ajustes → Salones).

/**
 * Texto del diálogo de confirmación, o null si el salón no tiene mesas y se puede borrar sin
 * preguntar. Si no se pudo contar las mesas (tableCount null), se pregunta igualmente.
 */
export function roomDeleteConfirmMessage(roomName: string, tableCount: number | null): string | null {
  if (tableCount === 0) return null;
  const name = roomName.trim() || 'sin nombre';
  if (tableCount === null) {
    return `¿Seguro que quieres eliminar el salón "${name}"? Se eliminarán también sus mesas.`;
  }
  const mesas = tableCount === 1 ? '1 mesa' : `${tableCount} mesas`;
  return `El salón "${name}" tiene ${mesas}. ¿Seguro que quieres eliminarlo? Se eliminarán también sus mesas.`;
}
