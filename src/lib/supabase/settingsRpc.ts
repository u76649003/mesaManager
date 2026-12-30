import type { SupabaseClient } from '@supabase/supabase-js';

// Escrituras de ajustes, personal, plano e importador de layout por RPC
// (supabase/migrations/20261230030000_ui_settings_write_rpcs.sql). Tras la puerta
// 20261230040000, authenticated ya no puede escribir directo en esas tablas.
// Cada RPC acepta una lista cerrada de claves: aquí se filtran antes de enviar, para que los
// objetos de la UI (que llevan id, tenant_id, created_at…) no provoquen un 22023.

export const ROOM_KEYS = ['name', 'description', 'canvas_width', 'canvas_height', 'background_color',
  'background_image_url', 'is_active', 'sort_order'] as const;
export const TABLE_TYPE_KEYS = ['name', 'shape', 'capacity', 'width', 'height', 'color', 'icon_key'] as const;
export const SHIFT_KEYS = ['name', 'start_time', 'end_time', 'days_of_week', 'color', 'is_active', 'sort_order'] as const;
export const WAITER_KEYS = ['name', 'phone', 'email', 'color', 'is_active'] as const;
export const TABLE_KEYS = ['room_id', 'table_type_id', 'label', 'position_x', 'position_y', 'rotation', 'sort_order'] as const;

export function pick(source: object | null | undefined, keys: readonly string[]): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  if (!source) return out;
  for (const key of keys) {
    const value = (source as Record<string, unknown>)[key];
    if (value !== undefined) out[key] = value;
  }
  return out;
}

async function call(supabase: SupabaseClient, fn: string, args: Record<string, unknown>): Promise<string> {
  const { data, error } = await supabase.rpc(fn, args);
  if (error) throw error;
  return data as string;
}

export const saveRoom = (supabase: SupabaseClient, id: string | null, data: object) =>
  call(supabase, 'ui_save_room', { p_id: id, p_data: pick(data, ROOM_KEYS) });

export const deleteRoom = (supabase: SupabaseClient, id: string) =>
  call(supabase, 'ui_delete_room', { p_id: id });

export const saveTableType = (supabase: SupabaseClient, id: string | null, data: object) =>
  call(supabase, 'ui_save_table_type', { p_id: id, p_data: pick(data, TABLE_TYPE_KEYS) });

export const deleteTableType = (supabase: SupabaseClient, id: string) =>
  call(supabase, 'ui_delete_table_type', { p_id: id });

export const saveShift = (supabase: SupabaseClient, id: string | null, data: object) =>
  call(supabase, 'ui_save_shift', { p_id: id, p_data: pick(data, SHIFT_KEYS) });

export const deleteShift = (supabase: SupabaseClient, id: string) =>
  call(supabase, 'ui_delete_shift', { p_id: id });

export const saveWaiter = (supabase: SupabaseClient, id: string | null, data: object) =>
  call(supabase, 'ui_upsert_waiter', { p_id: id, p_data: pick(data, WAITER_KEYS) });

export const deleteWaiter = (supabase: SupabaseClient, id: string) =>
  call(supabase, 'ui_delete_waiter', { p_id: id });

// Mesa nueva (p_id null, con room_id) o edición parcial. La rotación es entera en la RPC.
export function saveTable(supabase: SupabaseClient, id: string | null, data: object) {
  const payload = pick(data, TABLE_KEYS);
  if (typeof payload.rotation === 'number') payload.rotation = Math.round(payload.rotation);
  return call(supabase, 'ui_upsert_table', { p_id: id, p_data: payload });
}

// Ajustes generales e integraciones. null borra un valor. Los tokens de Google solo admiten null
// (desconectar); el callback OAuth los escribe en el servidor.
export const updateTenantIntegrations = (supabase: SupabaseClient, data: Record<string, unknown>) =>
  call(supabase, 'ui_update_tenant_integrations', { p_data: data });
