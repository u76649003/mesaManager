// Mensajes legibles para errores de formularios que no pasan por settingsErrors.ts.
// Nunca devuelven el texto técnico de Postgres o PostgREST (QA #72 O-4 y O-5).

type ErrorLike = { code?: string; message?: string } | null | undefined;

/** Errores de ui_update_reservation al editar una reserva. */
export function updateErrorMessage(error: ErrorLike): string {
  const message = error?.message || '';
  if (message.includes('table_conflict')) {
    return 'La mesa ya está reservada a esa hora. Elige otra mesa u otra hora.';
  }
  if (message.includes('reservation_invalid') || error?.code === '22023') {
    return 'Revisa los datos de la reserva: hay algún valor no válido.';
  }
  if (message.includes('reservation_forbidden') || error?.code === '42501') {
    return 'No tienes permiso para modificar esta reserva.';
  }
  // Disparador de reservation_commitments: más personas que plazas en las mesas asignadas.
  if (/\bcapacity\b/.test(message)) {
    return 'Las mesas asignadas no tienen plazas suficientes para esas personas. Elige otra mesa o reduce las personas.';
  }
  return 'No se pudo actualizar la reserva. Vuelve a intentarlo.';
}

/** Error al crear el restaurante en /register (p. ej. slug repetido: tenants_slug_key). */
export function tenantErrorMessage(error: ErrorLike): string {
  const message = error?.message || '';
  if (error?.code === '23505' || message.includes('duplicate key')) {
    return message.includes('slug') || !message
      ? 'Ya existe un restaurante con esa dirección web (slug). Elige otra.'
      : 'Ya existe un restaurante con esos datos.';
  }
  return 'No se pudo crear el restaurante. Vuelve a intentarlo.';
}
