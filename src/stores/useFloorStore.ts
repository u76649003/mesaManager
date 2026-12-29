'use client';

import { create } from 'zustand';
import { persist, subscribeWithSelector } from 'zustand/middleware';
import type { Table, TableGroup, FloorMode, Room } from '@/types';
import { createClient } from '@/lib/supabase/client';
import { findExactGroup } from '@/lib/reservationRequest';
import { useReservationStore } from './useReservationStore';

// Campos del plano que guarda ui_upsert_table. El estado de la mesa nunca se
// escribe directo: authenticated no tiene UPDATE/DELETE en tables
// (20261216010000_revoke_tables_write); va por ui_set_table_status y
// ui_transition_reservation.
const EDITABLE_TABLE_FIELDS = ['label', 'position_x', 'position_y', 'rotation', 'table_type_id', 'sort_order'] as const;

function pickEditable(updates: Partial<Table>): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const key of EDITABLE_TABLE_FIELDS) {
    if (key in updates) out[key] = (updates as Record<string, unknown>)[key] ?? null;
  }
  return out;
}

function floorRpcMessage(error: { message?: string } | null | undefined): string {
  const msg = error?.message || '';
  if (msg.includes('table_in_use')) return 'La mesa está ocupada o tiene reservas pendientes.';
  if (msg.includes('table_has_seated_reservation')) return 'La mesa tiene una reserva sentada: termínala primero.';
  if (msg.includes('table_transition_rejected')) return 'La mesa ya no está en ese estado. Recarga el plano.';
  if (msg.includes('settings_forbidden')) return 'No tienes permiso para editar el plano.';
  if (msg.includes('table_invalid')) return 'Datos de mesa no válidos.';
  return msg || 'Error desconocido';
}

async function notifyError(prefix: string, error: { message?: string } | null | undefined) {
  const { toast } = await import('sonner');
  toast.error(`${prefix}: ${floorRpcMessage(error)}`);
}

// ============================================================
// FLOOR STORE — Estado del plano de sala conectado a Supabase
// ============================================================

interface FloorState {
  // Datos
  rooms: Room[];
  tables: Table[];
  tableGroups: TableGroup[];
  tableTypes: any[];
  
  // Selección y modo
  selectedTableId: string | null;
  hoveredTableId: string | null;
  selectedTableIds: string[]; // Para selección múltiple (merge)
  mode: FloorMode;
  
  // ⭐ Timers: tableId → ISO string de occupied_since
  occupiedSince: Record<string, string>;
  
  // Configuración del canvas
  zoom: number;
  panX: number;
  panY: number;
  
  // Gestión de Salones (Modales)
  isRoomModalOpen: boolean;
  editingRoom: Room | null;
  openRoomModal: (room?: Room) => void;
  closeRoomModal: () => void;
  
  // Acciones Supabase
  fetchRooms: () => Promise<Room[]>;
  addRoom: (room: Omit<Room, 'id' | 'created_at' | 'tenant_id'>) => Promise<void>;
  updateRoom: (id: string, updates: Partial<Room>) => Promise<void>;
  deleteRoom: (id: string) => Promise<void>;
  fetchTables: (roomId: string) => Promise<void>;
  fetchTableGroups: (roomId: string) => Promise<void>;
  fetchTableTypes: () => Promise<void>;
  
  setTables: (tables: Table[]) => void;
  updateTable: (id: string, updates: Partial<Table>) => Promise<void>;
  moveTable: (id: string, x: number, y: number) => Promise<void>;
  addTable: (table: Omit<Table, 'id' | 'created_at' | 'updated_at'>) => Promise<void>;
  /** Baja lógica por RPC. Devuelve false si el servidor la rechaza. */
  deleteTable: (id: string) => Promise<boolean>;
  
  selectTable: (id: string | null) => void;
  hoverTable: (id: string | null) => void;
  toggleTableSelection: (id: string) => void;
  clearMultiSelection: () => void;
  
  setMode: (mode: FloorMode) => void;
  
  // Ocupación y timers
  seatTable: (tableId: string, reservationId?: string) => Promise<void>;
  clearTable: (tableId: string) => Promise<void>;
  setTableStatus: (tableId: string, status: Table['status']) => Promise<void>;
  
  // Merge / Split
  setTableGroups: (groups: TableGroup[]) => void;
  /** Crea o reutiliza el grupo activo con exactamente esas mesas. Devuelve su id. */
  mergeTables: (tableIds: string[], label?: string) => Promise<string | undefined>;
  /** Deshace la unión en el servidor. false si sigue en uso o falla; el estado local solo cambia si se deshizo. */
  splitGroup: (groupId: string) => Promise<boolean>;
  
  // Canvas
  setZoom: (zoom: number) => void;
  setPan: (x: number, y: number) => void;
  resetView: () => void;
}

export const useFloorStore = create<FloorState>()(
  subscribeWithSelector(
    persist(
      (set, get) => ({
        rooms: [],
        tables: [],
        tableGroups: [],
        tableTypes: [],
        selectedTableId: null,
        hoveredTableId: null,
        selectedTableIds: [],
        mode: 'service',
        occupiedSince: {},
        isRoomModalOpen: false,
        editingRoom: null,
        openRoomModal: (room) => set({ isRoomModalOpen: true, editingRoom: room ?? null }),
        closeRoomModal: () => set({ isRoomModalOpen: false, editingRoom: null }),

        zoom: 1,
        panX: 0,
        panY: 0,

        fetchTableTypes: async () => {
          const supabase = createClient();
          const { data: userData } = await supabase.auth.getUser();
          if (!userData.user) return;

          const { data: profile } = await supabase
            .from('user_profiles')
            .select('tenant_id')
            .eq('id', userData.user.id)
            .single();

          if (!profile) return;

          const { data, error } = await supabase
            .from('table_types')
            .select('*')
            .eq('tenant_id', profile.tenant_id);

          if (error) {
            console.error('Error fetching table types:', error);
            return;
          }
          set({ tableTypes: data || [] });
        },

        fetchRooms: async () => {
          const supabase = createClient();
          const { data, error } = await supabase
            .from('rooms')
            .select('*')
            .eq('is_active', true)
            .order('sort_order', { ascending: true });

          if (error) {
            console.error('Error fetching rooms:', error);
            return [];
          }

          set({ rooms: data || [] });
          return data || [];
        },

        addRoom: async (room) => {
          const supabase = createClient();
          const { data: { user } } = await supabase.auth.getUser();
          if (!user) return;
          const { data: profile } = await supabase
            .from('user_profiles')
            .select('tenant_id')
            .eq('id', user.id)
            .single();
          if (!profile) return;

          const roomId = crypto.randomUUID();
          const newRoom = {
            ...room,
            id: roomId,
            tenant_id: profile.tenant_id,
            created_at: new Date().toISOString(),
          };

          const { error } = await supabase.from('rooms').insert(newRoom);
          if (error) {
            console.error('Error adding room:', error);
            return;
          }

          // Si el salón viene con imagen de fondo, le auto-generamos mesas
          if (newRoom.background_image_url) {
            // Obtener tipos de mesa del tenant
            let { data: types } = await supabase
              .from('table_types')
              .select('*')
              .eq('tenant_id', profile.tenant_id);

            // Si no existen tipos de mesa, crear unos por defecto
            if (!types || types.length === 0) {
              const defaultTypes = [
                { id: crypto.randomUUID(), tenant_id: profile.tenant_id, name: 'Mesa 2 pers.', shape: 'square', capacity: 2, width: 60, height: 60, color: '#3b82f6' },
                { id: crypto.randomUUID(), tenant_id: profile.tenant_id, name: 'Mesa 4 pers.', shape: 'square', capacity: 4, width: 80, height: 80, color: '#10b981' },
                { id: crypto.randomUUID(), tenant_id: profile.tenant_id, name: 'Mesa 6 pers.', shape: 'rectangle', capacity: 6, width: 120, height: 80, color: '#f59e0b' },
                { id: crypto.randomUUID(), tenant_id: profile.tenant_id, name: 'Mesa Circular 4p', shape: 'circle', capacity: 4, width: 80, height: 80, color: '#8b5cf6' }
              ];
              await supabase.from('table_types').insert(defaultTypes);
              types = defaultTypes;
            }

            // Distribuir 6 mesas iniciales en la sala de forma armónica
            const type2p = types.find((t) => t.capacity === 2) || types[0];
            const type4p = types.find((t) => t.capacity === 4) || types[0];
            const type6p = types.find((t) => t.capacity === 6) || types[0];

            const defaultTables = [
              { id: crypto.randomUUID(), room_id: roomId, table_type_id: type4p.id, label: 'M1', position_x: 200, position_y: 200, rotation: 0, status: 'available', is_active: true, created_at: new Date().toISOString(), updated_at: new Date().toISOString() },
              { id: crypto.randomUUID(), room_id: roomId, table_type_id: type4p.id, label: 'M2', position_x: 500, position_y: 200, rotation: 0, status: 'available', is_active: true, created_at: new Date().toISOString(), updated_at: new Date().toISOString() },
              { id: crypto.randomUUID(), room_id: roomId, table_type_id: type6p.id, label: 'M3', position_x: 800, position_y: 200, rotation: 0, status: 'available', is_active: true, created_at: new Date().toISOString(), updated_at: new Date().toISOString() },
              { id: crypto.randomUUID(), room_id: roomId, table_type_id: type2p.id, label: 'M4', position_x: 200, position_y: 500, rotation: 0, status: 'available', is_active: true, created_at: new Date().toISOString(), updated_at: new Date().toISOString() },
              { id: crypto.randomUUID(), room_id: roomId, table_type_id: type2p.id, label: 'M5', position_x: 500, position_y: 500, rotation: 0, status: 'available', is_active: true, created_at: new Date().toISOString(), updated_at: new Date().toISOString() },
              { id: crypto.randomUUID(), room_id: roomId, table_type_id: type4p.id, label: 'M6', position_x: 800, position_y: 500, rotation: 0, status: 'available', is_active: true, created_at: new Date().toISOString(), updated_at: new Date().toISOString() }
            ];

            await supabase.from('tables').insert(defaultTables);
          }

          set((state) => ({ rooms: [...state.rooms, newRoom as Room] }));
        },

        updateRoom: async (id, updates) => {
          const supabase = createClient();
          const { error } = await supabase.from('rooms').update(updates).eq('id', id);
          if (error) {
            console.error('Error updating room:', error);
            return;
          }

          set((state) => ({
            rooms: state.rooms.map((r) => r.id === id ? { ...r, ...updates } : r),
          }));
        },

        deleteRoom: async (id) => {
          const supabase = createClient();
          const { error } = await supabase.from('rooms').delete().eq('id', id);
          if (error) {
            console.error('Error deleting room:', error);
            return;
          }

          set((state) => ({
            rooms: state.rooms.filter((r) => r.id !== id),
          }));
        },

        fetchTables: async (roomId: string) => {
          const supabase = createClient();
          const { data, error } = await supabase
            .from('tables')
            .select('*, table_type:table_types(*)')
            .eq('room_id', roomId)
            .eq('is_active', true)
            .order('sort_order', { ascending: true });

          if (error) {
            console.error('Error fetching tables:', error);
            return;
          }

          get().setTables(data || []);
        },

        fetchTableGroups: async (roomId: string) => {
          const supabase = createClient();
          const { data, error } = await supabase
            .from('table_groups')
            .select('*, table_group_members(table_id)')
            .eq('room_id', roomId)
            .eq('is_active', true);

          if (error) {
            console.error('Error fetching table groups:', error);
            return;
          }

          const groups: TableGroup[] = (data || []).map((g: any) => ({
            id: g.id,
            room_id: g.room_id,
            label: g.label || '',
            is_active: g.is_active,
            member_table_ids: (g.table_group_members || []).map((m: any) => m.table_id),
          }));

          set({ tableGroups: groups });
        },

        setTables: (tables) => {
          const newOccupied: Record<string, string> = { ...get().occupiedSince };
          tables.forEach((t) => {
            if (t.occupied_since && t.status === 'occupied') {
              newOccupied[t.id] = t.occupied_since;
            } else if (t.status !== 'occupied') {
              delete newOccupied[t.id];
            }
          });
          set({ tables, occupiedSince: newOccupied });
        },

        updateTable: async (id, updates) => {
          const previous = get().tables.find((t) => t.id === id);
          set((state) => ({
            tables: state.tables.map((t) => (t.id === id ? { ...t, ...updates } : t)),
          }));

          const patch = pickEditable(updates);
          if (Object.keys(patch).length === 0) return;

          const { error } = await createClient().rpc('ui_upsert_table', { p_id: id, p_data: patch });
          if (error) {
            console.error('Error updating table in Supabase:', error);
            if (previous) {
              set((state) => ({ tables: state.tables.map((t) => (t.id === id ? previous : t)) }));
            }
            await notifyError('No se pudo guardar la mesa', error);
          }
        },

        moveTable: async (id, x, y) => {
          const previous = get().tables.find((t) => t.id === id);
          set((state) => ({
            tables: state.tables.map((t) =>
              t.id === id ? { ...t, position_x: x, position_y: y } : t
            ),
          }));

          const { error } = await createClient().rpc('ui_upsert_table', {
            p_id: id,
            p_data: { position_x: x, position_y: y },
          });

          if (error) {
            console.error('Error moving table in Supabase:', error);
            if (previous) {
              set((state) => ({
                tables: state.tables.map((t) =>
                  t.id === id ? { ...t, position_x: previous.position_x, position_y: previous.position_y } : t
                ),
              }));
            }
            await notifyError('No se pudo mover la mesa', error);
          }
        },

        addTable: async (table) => {
          const supabase = createClient();
          const { data: newId, error } = await supabase.rpc('ui_upsert_table', {
            p_id: null,
            p_data: { room_id: table.room_id, ...pickEditable(table) },
          });

          if (error || !newId) {
            console.error('Error adding table in Supabase:', error);
            await notifyError('No se pudo crear la mesa', error);
            return;
          }

          const { data, error: readError } = await supabase
            .from('tables')
            .select('*, table_type:table_types(*)')
            .eq('id', newId as string)
            .single();
          if (readError || !data) {
            await get().fetchTables(table.room_id);
            return;
          }

          set((state) => ({
            tables: [...state.tables, data],
          }));
        },

        deleteTable: async (id) => {
          const { error } = await createClient().rpc('ui_delete_table', { p_id: id });

          if (error) {
            console.error('Error deleting table in Supabase:', error);
            await notifyError('No se pudo eliminar la mesa', error);
            return false;
          }

          set((state) => ({
            tables: state.tables.filter((t) => t.id !== id),
            tableGroups: state.tableGroups.filter((g) => !g.member_table_ids.includes(id)),
            selectedTableId: state.selectedTableId === id ? null : state.selectedTableId,
          }));
          return true;
        },

        selectTable: (id) => set({ selectedTableId: id }),
        
        hoverTable: (id) => set({ hoveredTableId: id }),

        toggleTableSelection: (id) =>
          set((state) => {
            const exists = state.selectedTableIds.includes(id);
            return {
              selectedTableIds: exists
                ? state.selectedTableIds.filter((i) => i !== id)
                : [...state.selectedTableIds, id],
            };
          }),

        clearMultiSelection: () => set({ selectedTableIds: [] }),

        setMode: (mode) => set({ mode, selectedTableIds: [] }),

        seatTable: async (tableId, reservationId) => {
          const table = get().tables.find((t) => t.id === tableId);
          // Ya sentada por la misma reserva (otra mesa del grupo la sentó entera).
          if (table && reservationId && table.status === 'occupied' && table.current_reservation_id === reservationId) return;

          const supabase = createClient();
          // Con reserva: el RPC sienta la reserva y ocupa todas sus mesas a la vez.
          const { error } = reservationId
            ? await supabase.rpc('ui_transition_reservation', { p_id: reservationId, p_status: 'seated' })
            : await supabase.rpc('ui_set_table_status', { p_id: tableId, p_status: 'occupied' });

          if (error) {
            console.error('Error seating table:', error);
            await notifyError('No se pudo sentar la mesa', error);
            return;
          }

          if (table) await get().fetchTables(table.room_id);
        },

        clearTable: async (tableId) => {
          const supabase = createClient();
          const table = get().tables.find((t) => t.id === tableId);
          const reservationId = table?.current_reservation_id;

          // 1. Liberar: terminar la reserva sentada pasa sus mesas a limpieza en
          //    una transacción. Si ya no está sentada (otra pantalla la terminó),
          //    se limpia solo esta mesa.
          let released = false;
          if (reservationId) {
            const { error } = await supabase.rpc('ui_transition_reservation', { p_id: reservationId, p_status: 'completed' });
            released = !error;
          }
          if (!released && table?.status === 'occupied') {
            const { error } = await supabase.rpc('ui_set_table_status', { p_id: tableId, p_status: 'cleaning' });
            if (error) {
              console.error('Error clearing table:', error);
              await notifyError('No se pudo liberar la mesa', error);
              return;
            }
          }

          // 2. Deshacer la unión solo después de liberar, y solo si nadie más la usa.
          const group = get().tableGroups.find((g) => g.member_table_ids.includes(tableId));
          if (group) await get().splitGroup(group.id);

          set((state) => {
            const newOccupied = { ...state.occupiedSince };
            delete newOccupied[tableId];
            return {
              occupiedSince: newOccupied,
              selectedTableId: state.selectedTableId === tableId ? null : state.selectedTableId,
            };
          });
          if (table) await get().fetchTables(table.room_id);
          if (released) await useReservationStore.getState().fetchReservations();
        },

        setTableStatus: async (tableId, status) => {
          const previous = get().tables.find((t) => t.id === tableId);
          const nowISO = new Date().toISOString();
          set((state) => ({
            tables: state.tables.map((t) => (t.id === tableId ? { ...t, status, updated_at: nowISO } : t)),
          }));

          const { error } = await createClient().rpc('ui_set_table_status', { p_id: tableId, p_status: status });

          if (error) {
            console.error('Error setting table status:', error);
            if (previous) {
              set((state) => ({ tables: state.tables.map((t) => (t.id === tableId ? previous : t)) }));
            }
            await notifyError('No se pudo cambiar el estado de la mesa', error);
          }
        },

        setTableGroups: (groups) => set({ tableGroups: groups }),

        mergeTables: async (tableIds, label) => {
          const firstTable = get().tables.find((t) => t.id === tableIds[0]);
          const roomId = firstTable?.room_id;
          if (!roomId) return undefined;

          const supabase = createClient();

          // 0. Reutilizar un grupo activo con las mismas mesas (otro cliente o un
          //    reintento pudo crearlo). Evita grupos duplicados por cada alta.
          const { data: existing, error: existingError } = await supabase
            .from('table_groups')
            .select('id, room_id, label, is_active, table_group_members(table_id)')
            .eq('room_id', roomId)
            .eq('is_active', true);
          if (existingError) {
            console.error('Error reading table groups:', existingError);
            return undefined;
          }
          type GroupRow = { id: string; room_id: string; label: string | null; is_active: boolean; table_group_members: { table_id: string }[] | null };
          const serverGroups: TableGroup[] = ((existing || []) as GroupRow[]).map((g) => ({
            id: g.id,
            room_id: g.room_id,
            label: g.label || '',
            is_active: g.is_active,
            member_table_ids: (g.table_group_members || []).map((m) => m.table_id),
          }));
          const reuse = findExactGroup(serverGroups, tableIds) as TableGroup | undefined;
          if (reuse) {
            set((state) => ({
              tableGroups: [...state.tableGroups.filter((g) => g.id !== reuse.id), reuse],
              selectedTableIds: [],
            }));
            return reuse.id;
          }

          // 1. Insert the table group
          const { data: groupData, error: groupError } = await supabase
            .from('table_groups')
            .insert({
              room_id: roomId,
              label: label || '',
              is_active: true,
            })
            .select()
            .single();

          if (groupError || !groupData) {
            console.error('Error creating table group:', groupError);
            return undefined;
          }

          // 2. Insert the members
          const members = tableIds.map((tid) => ({
            group_id: groupData.id,
            table_id: tid,
          }));

          const { error: membersError } = await supabase
            .from('table_group_members')
            .insert(members);

          if (membersError) {
            console.error('Error creating group members:', membersError);
            // No dejar un grupo vacío que luego parezca libre.
            await supabase.from('table_groups').delete().eq('id', groupData.id);
            return undefined;
          }

          // Update local state
          const newGroup: TableGroup = {
            id: groupData.id,
            room_id: roomId,
            label: label || '',
            member_table_ids: tableIds,
            is_active: true,
          };

          set((state) => ({
            tableGroups: [...state.tableGroups, newGroup],
            selectedTableIds: [],
          }));
          return newGroup.id;
        },

        splitGroup: async (groupId) => {
          // Sin cambio optimista: si el servidor no la deshace, la unión sigue
          // visible y coherente con la base de datos.
          const { data: split, error } = await createClient().rpc('ui_split_group', { p_group_id: groupId });

          if (error) {
            console.error('Error splitting group:', error);
            await notifyError('No se pudo separar las mesas', error);
            return false;
          }
          if (split !== true) return false; // otra reserva viva usa la unión

          set((state) => ({
            tableGroups: state.tableGroups.filter((g) => g.id !== groupId),
          }));
          return true;
        },

        setZoom: (zoom) => set({ zoom: Math.max(0.3, Math.min(2, zoom)) }),
        setPan: (panX, panY) => set({ panX, panY }),
        resetView: () => set({ zoom: 1, panX: 0, panY: 0 }),
      }),
      {
        name: 'floor-store',
        partialize: (state) => ({
          occupiedSince: state.occupiedSince,
          mode: state.mode,
          zoom: state.zoom,
        }),
      }
    )
  )
);
