import { test } from 'node:test';
import assert from 'node:assert/strict';
import { importFloorFromImage } from './floorImportCore';
import {
  FLOOR_IMPORT_UNAVAILABLE_CODE,
  FLOOR_IMPORT_UNAVAILABLE_MESSAGE,
  floorImportErrorMessage,
} from './floorImportMessages';
import { roomDeleteConfirmMessage } from './roomDeleteConfirm';

const IMAGE = 'data:image/png;base64,AAAA';
const URL_PLANO = 'https://example.test/storage/room-backgrounds/rooms/plano.png';
// Salones de demostración que el importador creaba sin clave (#87).
const DEMO = /terraza|vip|sal[oó]n interior/i;
const RAW = /GEMINI|API_KEY|\.env|undefined|null/;

type Call = { kind: 'auth' | 'from' | 'rpc'; name: string; args?: unknown };

/** Doble mínimo de Supabase: registra todo acceso (auth, lecturas y RPC de escritura). */
function fakeSupabase() {
  const calls: Call[] = [];
  let seq = 0;
  const builder = (table: string) => {
    const result = () => {
      if (table === 'table_types') return { data: [], error: null };
      if (table === 'rooms') return { count: 0, error: null };
      return { data: null, error: null };
    };
    const q: Record<string, unknown> = {
      select: () => q,
      eq: () => q,
      single: async () => ({ data: table === 'user_profiles' ? { tenant_id: 'tenant-prueba' } : null, error: null }),
      then: (ok: (v: unknown) => unknown, ko?: (e: unknown) => unknown) => Promise.resolve(result()).then(ok, ko),
    };
    return q;
  };
  const supabase = {
    auth: {
      getUser: async () => {
        calls.push({ kind: 'auth', name: 'getUser' });
        return { data: { user: { id: 'user-prueba' } } };
      },
    },
    from: (table: string) => {
      calls.push({ kind: 'from', name: table });
      return builder(table);
    },
    rpc: async (name: string, args: unknown) => {
      calls.push({ kind: 'rpc', name, args });
      return { data: `id-${++seq}`, error: null };
    },
  };
  return { supabase, calls };
}

function fakeFetch(body: unknown) {
  const calls: string[] = [];
  const impl = (async (url: string) => {
    calls.push(url);
    return {
      ok: true,
      json: async () => ({ candidates: [{ content: { parts: [{ text: JSON.stringify(body) }] } }] }),
      text: async () => '',
    };
  }) as unknown as typeof fetch;
  return { impl, calls };
}

for (const [caso, apiKey] of [['ausente', undefined], ['vacía', ''], ['solo espacios', '   ']] as const) {
  test(`#87 clave ${caso}: error claro y no se crea ningún salón, sala ni mesa`, async () => {
    const { supabase, calls } = fakeSupabase();
    const ai = fakeFetch({ rooms: [] });

    const result = await importFloorFromImage({ supabase, apiKey, fetch: ai.impl }, IMAGE, 'image/png', URL_PLANO);

    assert.equal(result.success, false);
    assert.equal(result.code, FLOOR_IMPORT_UNAVAILABLE_CODE);
    assert.equal(result.error, 'La importación desde imagen no está disponible. Crea el salón en el editor.');
    assert.equal(result.roomsCreatedCount, undefined);
    // Nada de BD: ni RPC de escritura (ui_save_room / ui_upsert_table / ui_save_table_type) ni lecturas.
    assert.deepEqual(calls.filter((c) => c.kind === 'rpc'), []);
    assert.deepEqual(calls, []);
    assert.deepEqual(ai.calls, [], 'no se llama a la IA');
  });
}

test('#87 la action pasa supabase null sin clave: el core no lo toca', async () => {
  const result = await importFloorFromImage({ supabase: null, apiKey: undefined }, IMAGE, 'image/png', URL_PLANO);
  assert.equal(result.code, FLOOR_IMPORT_UNAVAILABLE_CODE);
});

test('#87 la UI muestra el aviso tal cual, sin prefijo ni texto técnico', () => {
  const msg = floorImportErrorMessage({ code: FLOOR_IMPORT_UNAVAILABLE_CODE, error: FLOOR_IMPORT_UNAVAILABLE_MESSAGE });
  assert.equal(msg, FLOOR_IMPORT_UNAVAILABLE_MESSAGE);
  assert.doesNotMatch(msg, RAW);
  assert.equal(
    floorImportErrorMessage({ error: 'No se detectaron zonas ni mesas en la imagen.' }),
    'Error al procesar el plano: No se detectaron zonas ni mesas en la imagen.'
  );
  assert.equal(floorImportErrorMessage({}), 'Error al procesar el plano: error desconocido');
});

test('con clave: se analiza la imagen y se crean solo los salones detectados (sin demostración)', async () => {
  const { supabase, calls } = fakeSupabase();
  const ai = fakeFetch({
    rooms: [{
      name: 'COMEDOR_ALTO',
      tables: [
        { label: '1', shape: 'square', capacity: 4, x_pct: 10, y_pct: 10, rotation: 0 },
        { label: '2', shape: 'circle', capacity: 2, x_pct: 50, y_pct: 40, rotation: 45 },
      ],
    }],
  });

  const result = await importFloorFromImage({ supabase, apiKey: 'clave-de-prueba', fetch: ai.impl }, IMAGE, 'image/png', URL_PLANO);

  assert.deepEqual(result, { success: true, roomsCreatedCount: 1 });
  assert.equal(ai.calls.length, 1);
  assert.match(ai.calls[0], /key=clave-de-prueba$/);
  const rpcs = calls.filter((c) => c.kind === 'rpc');
  const rooms = rpcs.filter((c) => c.name === 'ui_save_room');
  assert.equal(rooms.length, 1);
  const roomData = (rooms[0].args as { p_data: { name: string; background_image_url: string } }).p_data;
  assert.equal(roomData.name, 'Comedor Alto');
  assert.equal(roomData.background_image_url, URL_PLANO);
  assert.doesNotMatch(roomData.name, DEMO);
  assert.equal(rpcs.filter((c) => c.name === 'ui_upsert_table').length, 2);
  assert.equal(rpcs.filter((c) => c.name === 'ui_save_table_type').length, 2);
});

test('#88 confirmación al borrar un salón con mesas', () => {
  assert.equal(roomDeleteConfirmMessage('Terraza', 0), null, 'vacío: sin diálogo');
  assert.equal(
    roomDeleteConfirmMessage('Terraza', 1),
    'El salón "Terraza" tiene 1 mesa. ¿Seguro que quieres eliminarlo? Se eliminarán también sus mesas.'
  );
  assert.equal(
    roomDeleteConfirmMessage('Terraza', 12),
    'El salón "Terraza" tiene 12 mesas. ¿Seguro que quieres eliminarlo? Se eliminarán también sus mesas.'
  );
  // Si no se pudieron contar las mesas, se pregunta igualmente.
  assert.equal(
    roomDeleteConfirmMessage('  ', null),
    '¿Seguro que quieres eliminar el salón "sin nombre"? Se eliminarán también sus mesas.'
  );
});
