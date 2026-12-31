// Textos del importador de plano desde imagen que comparten la server action y la UI
// (FloorCanvas, RoomModal, TopBar). Sin dependencias: se importa también desde el cliente.

/** #87: sin GEMINI_API_KEY en el servidor el importador no crea nada y avisa. */
export const FLOOR_IMPORT_UNAVAILABLE_CODE = 'FLOOR_IMPORT_UNAVAILABLE' as const;
export const FLOOR_IMPORT_UNAVAILABLE_MESSAGE =
  'La importación desde imagen no está disponible. Crea el salón en el editor.';

/** Texto del toast cuando el importador falla. El aviso de "no disponible" va tal cual, sin prefijo. */
export function floorImportErrorMessage(result: { code?: string; error?: string }): string {
  if (result.code === FLOOR_IMPORT_UNAVAILABLE_CODE) return FLOOR_IMPORT_UNAVAILABLE_MESSAGE;
  return `Error al procesar el plano: ${result.error || 'error desconocido'}`;
}
