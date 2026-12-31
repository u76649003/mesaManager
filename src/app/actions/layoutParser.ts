'use server';

import { createClient } from '@/lib/supabase/server';
import { importFloorFromImage, type ParseResult } from '@/lib/floorImportCore';

// La lógica vive en src/lib/floorImportCore.ts (probada en floorImportCore.test.ts).
// #87: sin GEMINI_API_KEY devuelve FLOOR_IMPORT_UNAVAILABLE sin crear salones ni mesas.
export async function parseAndCreateRoomsFromImage(
  base64Image: string,
  mimeType: string,
  publicUrl: string
): Promise<ParseResult> {
  const apiKey = process.env.GEMINI_API_KEY;
  // Sin clave no se crea el cliente: el core corta antes de leer sesión o escribir.
  const supabase = apiKey && apiKey.trim() ? await createClient() : null;
  return importFloorFromImage({ supabase, apiKey }, base64Image, mimeType, publicUrl);
}
