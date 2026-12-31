// Importador de plano desde imagen (Gemini) sin dependencias de Next, para poder probarlo con
// clientes falsos. La server action parseAndCreateRoomsFromImage (src/app/actions/layoutParser.ts)
// solo añade el cliente de Supabase con cookies y la clave del entorno.

import { saveRoom, saveTable, saveTableType } from './supabase/settingsRpc';
import { SESSION_EXPIRED_MESSAGE, settingsErrorKind, settingsErrorMessage } from './supabase/settingsErrors';
import { FLOOR_IMPORT_UNAVAILABLE_CODE, FLOOR_IMPORT_UNAVAILABLE_MESSAGE } from './floorImportMessages';

// H8: el resultado se muestra tal cual en el toast del importador, así que siempre es texto legible.
const AI_ERROR_MESSAGE = 'No se pudo analizar la imagen con IA. Vuelve a intentarlo.';

interface ParsedTable {
  label: string;
  shape: 'circle' | 'square' | 'rectangle' | 'oval';
  capacity: number;
  x_pct: number;
  y_pct: number;
  rotation: number;
}

interface ParsedRoom {
  name: string;
  tables: ParsedTable[];
}

export interface ParseResult {
  success: boolean;
  /** Texto legible en español, listo para la UI. */
  error?: string;
  /** Solo para los casos que la UI trata aparte (p. ej. importador no disponible). */
  code?: typeof FLOOR_IMPORT_UNAVAILABLE_CODE;
  roomsCreatedCount?: number;
}

// Tipado mínimo y estructural: vale para SupabaseClient y para los dobles de los tests.
/* eslint-disable @typescript-eslint/no-explicit-any */
export type FloorImportDeps = {
  /** Cliente con la sesión del usuario (server). */
  supabase: any;
  /** GEMINI_API_KEY del entorno del servidor; vacía o ausente → importador no disponible. */
  apiKey: string | undefined;
  /** Inyectable en los tests; por defecto, fetch global. */
  fetch?: typeof fetch;
};
/* eslint-enable @typescript-eslint/no-explicit-any */

export async function importFloorFromImage(
  deps: FloorImportDeps,
  base64Image: string,
  mimeType: string,
  publicUrl: string
): Promise<ParseResult> {
  // #87: sin clave no hay análisis. Se corta ANTES de tocar la BD: nada de salones de
  // demostración (antes se creaban Terraza, Vip y Salón Interior ignorando la imagen).
  const apiKey = deps.apiKey;
  if (!apiKey || !apiKey.trim()) {
    return { success: false, code: FLOOR_IMPORT_UNAVAILABLE_CODE, error: FLOOR_IMPORT_UNAVAILABLE_MESSAGE };
  }
  const { supabase } = deps;
  const fetchImpl = deps.fetch ?? fetch;

  // 1. Get current tenant and user session
  const { data: { user } } = await supabase.auth.getUser();
  if (!user) {
    return { success: false, error: SESSION_EXPIRED_MESSAGE };
  }

  const { data: profile } = await supabase
    .from('user_profiles')
    .select('tenant_id')
    .eq('id', user.id)
    .single();

  if (!profile) {
    return { success: false, error: SESSION_EXPIRED_MESSAGE };
  }

  const tenantId = profile.tenant_id;

  try {
    let parsedData: { rooms: ParsedRoom[] };

    // Análisis con Gemini (la clave está comprobada arriba).
    {
      // Clean base64 string
      const base64Data = base64Image.replace(/^data:image\/\w+;base64,/, '');

      // 2. Call Gemini API
      const response = await fetchImpl(
        `https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${apiKey}`,
        {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
          },
          body: JSON.stringify({
            contents: [
              {
                parts: [
                  {
                    text: `Analyze the uploaded restaurant layout image.
Identify:
1. The rooms (zones) in the image. In this typical handwriting/printing, you can see headings separating zones (like 'TERRAZA', 'VIP', 'SALÓN INTERIOR').
2. The tables in each room. For each table, determine:
   - label: The text/number inside or next to the table (e.g. '23', '75', '89'). Only extract the main number or label.
   - shape: The shape of the table. Standard options: 'circle', 'square', 'rectangle', 'oval'.
   - capacity: The number of people it can seat. Approximate this based on its relative size and shape (e.g. small circle/square = 2 or 4, large rectangle = 6 or 8).
   - x_pct: The X coordinate of the center of the table as a percentage of the entire image width (0 to 100).
   - y_pct: The Y coordinate of the center of the table as a percentage of the entire image height (0 to 100).
   - rotation: Specify the rotation angle in degrees (usually 0, 45, 90). Diamond shapes are usually squares rotated by 45 degrees.

Return a JSON object containing an array of rooms, where each room has a name and its list of tables.`
                  },
                  {
                    inlineData: {
                      mimeType: mimeType,
                      data: base64Data,
                    },
                  },
                ],
              },
            ],
            generationConfig: {
              responseMimeType: 'application/json',
              responseSchema: {
                type: 'OBJECT',
                properties: {
                  rooms: {
                    type: 'ARRAY',
                    items: {
                      type: 'OBJECT',
                      properties: {
                        name: { type: 'STRING' },
                        tables: {
                          type: 'ARRAY',
                          items: {
                            type: 'OBJECT',
                            properties: {
                              label: { type: 'STRING' },
                              shape: { type: 'STRING', enum: ['circle', 'square', 'rectangle', 'oval'] },
                              capacity: { type: 'INTEGER' },
                              x_pct: { type: 'NUMBER' },
                              y_pct: { type: 'NUMBER' },
                              rotation: { type: 'INTEGER' }
                            },
                            required: ['label', 'shape', 'capacity', 'x_pct', 'y_pct', 'rotation']
                          }
                        }
                      },
                      required: ['name', 'tables']
                    }
                  }
                },
                required: ['rooms']
              }
            },
          }),
        }
      );

      if (!response.ok) {
        const errorText = await response.text();
        console.error('Gemini API request failed:', errorText);
        return { success: false, error: AI_ERROR_MESSAGE };
      }

      const responseData = await response.json();
      const textResult = responseData.candidates?.[0]?.content?.parts?.[0]?.text;
      if (!textResult) {
        console.error('Gemini API returned empty candidate text:', responseData);
        return { success: false, error: AI_ERROR_MESSAGE };
      }

      parsedData = JSON.parse(textResult) as { rooms: ParsedRoom[] };
    }

    if (!parsedData.rooms || parsedData.rooms.length === 0) {
      return { success: false, error: 'No se detectaron zonas ni mesas en la imagen.' };
    }

    // 3. Fetch existing table types for this tenant
    const { data: existingTypes, error: typesError } = await supabase
      .from('table_types')
      .select('*')
      .eq('tenant_id', tenantId);

    if (typesError) {
      console.error('Error fetching table types:', typesError);
      return { success: false, error: 'Error al consultar tipos de mesa de la base de datos.' };
    }

    const tableTypesList: Array<{ id: string; shape: string; capacity: number } & Record<string, unknown>> = existingTypes || [];

    // Helper function to get or create a table type
    const getOrCreateTableType = async (shape: string, capacity: number): Promise<string> => {
      // Look for existing type
      const match = tableTypesList.find(
        (t) => t.shape === shape && t.capacity === capacity
      );
      if (match) return match.id;

      // Define default dimensions based on shape and capacity
      let width = 80;
      let height = 80;
      let color = '#3b82f6';
      const name = `${shape === 'circle' ? 'Redonda' : shape === 'square' ? 'Cuadrada' : 'Rectangular'} ${capacity} pers.`;

      if (shape === 'circle') {
        width = capacity <= 2 ? 70 : capacity <= 4 ? 90 : 110;
        height = width;
        color = capacity <= 2 ? '#6366f1' : '#f59e0b';
      } else if (shape === 'square') {
        width = capacity <= 2 ? 70 : 85;
        height = width;
        color = '#3b82f6';
      } else if (shape === 'rectangle') {
        width = capacity <= 4 ? 110 : capacity <= 6 ? 130 : 160;
        height = 80;
        color = capacity <= 6 ? '#10b981' : '#ef4444';
      } else {
        // oval or default
        width = 120;
        height = 80;
        color = '#8b5cf6';
      }

      // Insert new type (RPC, 20261230030000: authenticated ya no escribe directo en table_types)
      let newType;
      try {
        const id = await saveTableType(supabase, null, { name, shape, capacity, width, height, color });
        newType = { id, tenant_id: tenantId, name, shape, capacity, width, height, color };
      } catch (insertError) {
        console.error('Error inserting table type:', insertError);
        // Fallback to first existing type if creation fails
        if (tableTypesList.length > 0) return tableTypesList[0].id;
        throw new Error('No se pudo crear ni encontrar un tipo de mesa válido.');
      }

      // Add to our local cache to avoid duplicates in the same loop
      tableTypesList.push(newType);
      return newType.id;
    };

    // 4. Create the rooms and tables
    // Get current rooms count to calculate sort order
    const { count: currentRoomsCount } = await supabase
      .from('rooms')
      .select('*', { count: 'estimated', head: true })
      .eq('tenant_id', tenantId);

    let sortOrderCounter = (currentRoomsCount || 0) + 1;
    let roomsCreated = 0;
    let lastRoomError: unknown = null;

    for (const parsedRoom of parsedData.rooms) {
      
      // Clean up room name: title case, or clean uppercase
      const cleanRoomName = parsedRoom.name
        .trim()
        .replace(/[-_]+/g, ' ')
        .split(' ')
        .map((w) => w.charAt(0).toUpperCase() + w.slice(1).toLowerCase())
        .join(' ');

      // Insert Room (RPC, 20261230030000)
      let roomId: string;
      try {
        roomId = await saveRoom(supabase, null, {
          name: cleanRoomName || 'Nuevo Salón',
          canvas_width: 1200,
          canvas_height: 800,
          background_color: '#0f172a',
          background_image_url: publicUrl, // All detected rooms share the same background sheet
          is_active: true,
          sort_order: sortOrderCounter++,
        });
      } catch (roomError) {
        console.error(`Error creating room "${cleanRoomName}":`, roomError);
        // Sin permiso no se creará ninguna: se corta y se explica (antes se anunciaba éxito).
        if (settingsErrorKind(roomError) === 'forbidden') {
          return { success: false, error: settingsErrorMessage(roomError, 'importador') };
        }
        lastRoomError = roomError;
        continue;
      }
      roomsCreated++;

      // Insert Tables for this Room
      const tablesToInsert = [];
      const roomTablesList = parsedRoom.tables || [];

      // Calculate bounding box for this room's tables to normalize/distribute them nicely
      const xValues = roomTablesList.map((t) => t.x_pct);
      const yValues = roomTablesList.map((t) => t.y_pct);
      
      const minX = xValues.length > 0 ? Math.min(...xValues) : 0;
      const maxX = xValues.length > 0 ? Math.max(...xValues) : 100;
      const minY = yValues.length > 0 ? Math.min(...yValues) : 0;
      const maxY = yValues.length > 0 ? Math.max(...yValues) : 100;

      const rangeX = maxX - minX;
      const rangeY = maxY - minY;

      // Target boundaries on the 1200x800 canvas to ensure good margins and separation
      const targetMinX = 80;
      const targetMaxX = 1120;
      const targetMinY = 80;
      const targetMaxY = 720;

      for (const parsedTable of roomTablesList) {
        try {
          const typeId = await getOrCreateTableType(parsedTable.shape, parsedTable.capacity);
          
          // Map coordinates relative to the room bounding box so they spread out and fill the canvas
          let posX = 600; // default center X
          let posY = 400; // default center Y

          if (rangeX > 0) {
            posX = targetMinX + ((parsedTable.x_pct - minX) / rangeX) * (targetMaxX - targetMinX);
          } else if (roomTablesList.length === 1) {
            posX = 600;
          } else {
            posX = Math.max(80, Math.min(1120, (parsedTable.x_pct / 100) * 1200));
          }

          if (rangeY > 0) {
            posY = targetMinY + ((parsedTable.y_pct - minY) / rangeY) * (targetMaxY - targetMinY);
          } else if (roomTablesList.length === 1) {
            posY = 400;
          } else {
            posY = Math.max(80, Math.min(720, (parsedTable.y_pct / 100) * 800));
          }

          tablesToInsert.push({
            room_id: roomId,
            table_type_id: typeId,
            label: parsedTable.label,
            position_x: Math.round(posX),
            position_y: Math.round(posY),
            rotation: parsedTable.rotation,
          });
        } catch (tableErr) {
          console.error('Error preparing table structure:', tableErr);
        }
      }

      // Mesas por ui_upsert_table (authenticated no tiene INSERT en tables)
      for (const table of tablesToInsert) {
        try {
          await saveTable(supabase, null, table);
        } catch (tablesError) {
          console.error(`Error inserting table "${table.label}" for room "${cleanRoomName}":`, tablesError);
        }
      }
    }

    if (roomsCreated === 0 && lastRoomError) {
      return { success: false, error: settingsErrorMessage(lastRoomError, 'importador') };
    }
    return { success: true, roomsCreatedCount: roomsCreated };

  } catch (err: unknown) {
    console.error('Error parsing layout image:', err);
    return {
      success: false,
      error: settingsErrorKind(err) === 'unknown'
        ? 'Error inesperado durante el procesamiento de la imagen. Vuelve a intentarlo.'
        : settingsErrorMessage(err, 'importador'),
    };
  }
}
