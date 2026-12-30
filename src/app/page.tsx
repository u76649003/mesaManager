'use client';

import { useState, useEffect, useCallback, useRef, Suspense } from 'react';
import { useSearchParams } from 'next/navigation';
import { AnimatePresence, motion } from 'framer-motion';
import { AlertTriangle, Clock, X } from 'lucide-react';
import { cn } from '@/lib/utils';
import { useFloorStore } from '@/stores/useFloorStore';
import { useIsMobile } from '@/hooks/useIsMobile';
import { toast } from 'sonner';

import { useReservationStore } from '@/stores/useReservationStore';
import { FloorCanvas } from '@/components/floor/FloorCanvas';
import { TableDetailModal } from '@/components/floor/TableDetailModal';
import { RoomModal } from '@/components/floor/RoomModal';
import { ReservationList } from '@/components/reservations/ReservationList';
import { ReservationModal } from '@/components/reservations/ReservationModal';
import { Sidebar } from '@/components/layout/Sidebar';
import { TopBar } from '@/components/layout/TopBar';
import type { Table, Room } from '@/types';

function DashboardPageInner() {
  const {
    rooms,
    tables,
    fetchRooms,
    fetchTables,
    fetchTableGroups,
    fetchTableTypes,
    selectedTableId,
    selectTable,
    mode,
    setMode,
    tableGroups,
  } = useFloorStore();

  const {
    reservations,
    fetchReservations,
    fetchShifts,
    selectedTime,
    setSelectedTime,
    shifts,
    setSelectedRoom,
    selectedShiftId,
    setSelectedShift,
    selectedDate,
    setSelectedDate,
  } = useReservationStore();

  // Apply ?date= / ?room= / ?time= params from Agenda "Ver plano" (issue #27, P1)
  const searchParams = useSearchParams();
  const pendingRoomRef = useRef<string | null>(null);
  const paramsReadRef = useRef(false);
  // True once the incoming params have been applied: the URL mirror below
  // waits for it so it never writes defaults over them (StrictMode-safe).
  const [urlReady, setUrlReady] = useState(false);
  useEffect(() => {
    const dateParam = searchParams.get('date');
    if (dateParam && /^\d{4}-\d{2}-\d{2}$/.test(dateParam)) {
      setSelectedDate(dateParam);
    }
    if (paramsReadRef.current) return;
    paramsReadRef.current = true;
    const timeParam = searchParams.get('time');
    if (timeParam && /^([01]\d|2[0-3]):[0-5]\d$/.test(timeParam)) {
      setSelectedTime(timeParam);
    }
    const roomParam = searchParams.get('room');
    if (roomParam) pendingRoomRef.current = roomParam;
    setUrlReady(true);
  }, [searchParams, setSelectedDate, setSelectedTime]);

  const [selectedTable, setSelectedTable] = useState<Table | null>(null);
  const isMobile = useIsMobile();

  const [activeRoom, setActiveRoom] = useState<Room | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [activeView, setActiveView] = useState<'map' | 'list'>('map');
  const [showMobileTimeline, setShowMobileTimeline] = useState(false);

  // Switch view on voice assistant command (e.g. open reservations list)
  useEffect(() => {
    const handleSwitchView = (e: Event) => {
      const customEvent = e as CustomEvent<{ view?: 'map' | 'list' }>;
      if (customEvent.detail?.view) {
        setActiveView(customEvent.detail.view);
      }
    };
    window.addEventListener('mm:switch-view', handleSwitchView);
    return () => window.removeEventListener('mm:switch-view', handleSwitchView);
  }, []);

  // --- Overdue Reservation Alert state ---
  // Map of reservationId -> how many minutes of extra grace have been granted
  const [snoozedMinutes, setSnoozedMinutes] = useState<Record<string, number>>({});
  // Queue of overdue reservation IDs waiting to show their popup
  const [overdueQueue, setOverdueQueue] = useState<string[]>([]);
  // Which reservation is currently showing its popup
  const [currentAlert, setCurrentAlert] = useState<string | null>(null);
  const [dismissedAlerts, setDismissedAlerts] = useState<Set<string>>(new Set());
  const [nowTime, setNowTime] = useState(new Date());

  // 1. Initial load: fetch rooms and set the first one active, fetch shifts and reservations
  useEffect(() => {
    async function loadInitialData() {
      setIsLoading(true);
      try {
        const loadedRooms = await fetchRooms();
        if (loadedRooms && loadedRooms.length > 0) {
          // Prefer the salón passed by Agenda's "Ver plano" (?room=) (issue #27)
          const wantedRoomId = pendingRoomRef.current;
          pendingRoomRef.current = null;
          const targetRoom =
            (wantedRoomId && loadedRooms.find((r) => r.id === wantedRoomId)) || loadedRooms[0];
          setActiveRoom(targetRoom);
          
          // Concurrent fetches for the default room and general store data
          await Promise.all([
            fetchTables(targetRoom.id),
            fetchTableGroups(targetRoom.id),
            fetchTableTypes(),
            fetchReservations(),
            fetchShifts(),
          ]);
        }
      } catch (err) {
        console.error('Failed to load initial workspace data:', err);
      } finally {
        setIsLoading(false);
      }
    }

    loadInitialData();
  }, [fetchRooms, fetchTables, fetchTableGroups, fetchTableTypes, fetchReservations, fetchShifts]);

  // Mirror date/room/time into the URL so reload and back/forward keep the plan
  // state (issue #27, P1). Waits for urlReady; the room param is kept until the
  // rooms have loaded so a pending ?room= is not dropped.
  // QA F1: router.replace lanzaba una navegación RSC por cada cambio (dos al
  // cargar: sin room y con room) y Next acababa recargando el documento en
  // bucle al abrir o recargar el plano. history.replaceState solo cambia la
  // URL (Next la sincroniza con useSearchParams sin pedir nada al servidor), y
  // solo se llama si la URL cambia de verdad.
  useEffect(() => {
    if (!urlReady) return;
    const params = new URLSearchParams(window.location.search);
    if (selectedDate) params.set('date', selectedDate);
    else params.delete('date');
    if (activeRoom) params.set('room', activeRoom.id);
    if (selectedTime) params.set('time', selectedTime);
    else params.delete('time');
    const qs = params.toString();
    if (qs === window.location.search.replace(/^\?/, '')) return;
    const url = `${window.location.pathname}${qs ? `?${qs}` : ''}${window.location.hash}`;
    window.history.replaceState(window.history.state, '', url);
  }, [urlReady, selectedDate, activeRoom, selectedTime]);

  // 2. Fetch tables and groups when active room changes
  useEffect(() => {
    if (activeRoom) {
      fetchTables(activeRoom.id);
      fetchTableGroups(activeRoom.id);
      setSelectedRoom(activeRoom.id);
    }
  }, [activeRoom, fetchTables, fetchTableGroups, setSelectedRoom]);

  // Dynamic table mapper to keep reservations and status correct in details drawer
  const getDynamicTable = useCallback((rawTable: Table | null): Table | null => {
    if (!rawTable) return null;
    if (mode === 'edit') return rawTable;

    const activeTime = selectedTime || `${String(new Date().getHours()).padStart(2, '0')}:${String(new Date().getMinutes()).padStart(2, '0')}`;

    const isReservationActive = (res: any) => {
      if (res.date !== selectedDate) return false;
      if (res.status === 'cancelled' || res.status === 'no_show') return false;
      if (res.is_prepayment && res.payment_status === 'pending') return false;
      
      const [resH, resM] = res.time.split(':').map(Number);
      const [selH, selM] = activeTime.split(':').map(Number);
      
      const resStart = resH * 60 + resM;
      const sel = selH * 60 + selM;
      const resEnd = resStart + (res.duration_minutes || 90);
      
      return sel >= resStart && sel < resEnd;
    };

    // Buscar si hay alguna reserva activa para esta mesa a esta hora
    const activeRes = reservations.find((r) => {
      if (!isReservationActive(r)) return false;
      
      if (r.table_id === rawTable.id) return true;
      if (r.group_id) {
        const group = tableGroups.find((g) => g.id === r.group_id);
        return group?.member_table_ids.includes(rawTable.id);
      }
      return false;
    });

    if (activeRes) {
      return {
        ...rawTable,
        status: activeRes.status === 'seated' ? 'occupied' as const : 'reserved' as const,
        current_reservation_id: activeRes.id,
        current_reservation: activeRes,
      };
    }

    const fallbackStatus = selectedTime === null
      ? (rawTable.status ?? 'available')
      : (rawTable.status === 'blocked' ? 'blocked' : 'available');

    return {
      ...rawTable,
      status: fallbackStatus as any,
      current_reservation_id: undefined,
      current_reservation: undefined,
    };
  }, [mode, selectedTime, selectedDate, reservations, tableGroups]);

  // 3. Keep selectedTable synchronized with tables list updates
  useEffect(() => {
    if (selectedTableId) {
      const t = tables.find((t) => t.id === selectedTableId);
      setSelectedTable(getDynamicTable(t ?? null));
    } else {
      setSelectedTable(null);
    }
  }, [selectedTableId, tables, getDynamicTable]);

  // --- Auto-transition tables from cleaning to available after 2 minutes ---
  useEffect(() => {
    const checkCleaningTables = async () => {
      const now = new Date().getTime();
      const cleaningTables = tables.filter((t) => t.status === 'cleaning');
      
      for (const table of cleaningTables) {
        if (!table.updated_at) continue;
        const updatedAtTime = new Date(table.updated_at).getTime();
        const elapsedMs = now - updatedAtTime;
        
        if (elapsedMs >= 2 * 60 * 1000) { // 2 minutes
          await useFloorStore.getState().setTableStatus(table.id, 'available');
        }
      }
    };

    checkCleaningTables();
    const interval = setInterval(checkCleaningTables, 10000);
    return () => clearInterval(interval);
  }, [tables]);



  // --- Overdue detection: runs every 30 seconds ---
  useEffect(() => {
    const check = () => {
      const now = new Date();
      setNowTime(now);
      const todayStr = now.toISOString().slice(0, 10);
      const curMin = now.getHours() * 60 + now.getMinutes();

      // Check 1: Overdue reservations (no show / late arrival)
      const overdue = reservations.filter((r) => {
        if (r.date !== todayStr) return false;
        if (!['pending', 'confirmed'].includes(r.status)) return false;
        const [rh, rm] = r.time.slice(0, 5).split(':').map(Number);
        const reservMin = rh * 60 + rm;
        const grace = 20 + (snoozedMinutes[r.id] || 0);
        return curMin >= reservMin + grace;
      });

      // Check 2: Table is still occupied when next reservation arrives
      const occupiedAlerts = reservations.filter((r) => {
        if (r.date !== todayStr) return false;
        if (r.status !== 'confirmed') return false; // Must be confirmed but not seated yet
        
        const [rh, rm] = r.time.slice(0, 5).split(':').map(Number);
        const reservMin = rh * 60 + rm;
        const grace = (snoozedMinutes[`occupied-${r.id}`] || 0);
        
        // Has the reservation time arrived?
        if (curMin < reservMin + grace) return false;

        // Check if its assigned table(s) are occupied
        const targetTableIds: string[] = [];
        if (r.table_id) {
          targetTableIds.push(r.table_id);
        } else if (r.group_id) {
          const group = tableGroups.find((g) => g.id === r.group_id);
          if (group) {
            targetTableIds.push(...group.member_table_ids);
          }
        }

        if (targetTableIds.length === 0) return false;

        return targetTableIds.some((tid) => {
          const table = tables.find((t) => t.id === tid);
          return table?.status === 'occupied';
        });
      });

      const newQueue: string[] = [];
      
      // Combine alerts (prioritize occupied table alert first)
      occupiedAlerts.forEach((r) => {
        const alertId = `occupied-${r.id}`;
        if (!dismissedAlerts.has(alertId) && alertId !== currentAlert) {
          newQueue.push(alertId);
        }
      });

      overdue.forEach((r) => {
        if (!dismissedAlerts.has(r.id) && r.id !== currentAlert) {
          newQueue.push(r.id);
        }
      });

      if (newQueue.length > 0 && !currentAlert) {
        setCurrentAlert(newQueue[0]);
        setOverdueQueue(newQueue.slice(1));
      } else if (newQueue.length > 0) {
        setOverdueQueue((prev) => {
          const combined = [...new Set([...prev, ...newQueue])];
          return combined.filter((id) => !dismissedAlerts.has(id) && id !== currentAlert);
        });
      }
    };

    check();
    const interval = setInterval(check, 30000);
    return () => clearInterval(interval);
  }, [reservations, tables, tableGroups, snoozedMinutes, dismissedAlerts, currentAlert]);

  const handleSnoozeAlert = useCallback((reservationId: string) => {
    setSnoozedMinutes((prev) => ({ ...prev, [reservationId]: (prev[reservationId] || 0) + 5 }));
    setDismissedAlerts((prev) => { const s = new Set(prev); s.delete(reservationId); return s; });
    setCurrentAlert(null);
    // Show next in queue after a brief moment
    setTimeout(() => {
      setOverdueQueue((prev) => {
        if (prev.length > 0) {
          setCurrentAlert(prev[0]);
          return prev.slice(1);
        }
        return prev;
      });
    }, 300);
  }, []);

  const handleCancelFromAlert = useCallback(async (reservationId: string) => {
    try {
      // Por el RPC de edición (avisa si falla); ya no depende del grant UPDATE.
      await useReservationStore.getState().updateReservation(reservationId, { status: 'cancelled' });
      // Refresh reservations in store
      await (useReservationStore.getState() as any).fetchReservations();
    } catch (e) {
      console.error('Error cancelling overdue reservation:', e);
    }
    setDismissedAlerts((prev) => new Set([...prev, reservationId]));
    setCurrentAlert(null);
    setTimeout(() => {
      setOverdueQueue((prev) => {
        if (prev.length > 0) {
          setCurrentAlert(prev[0]);
          return prev.slice(1);
        }
        return prev;
      });
    }, 300);
  }, []);

  const handleDismissAlert = useCallback((reservationId: string) => {
    setDismissedAlerts((prev) => new Set([...prev, reservationId]));
    setCurrentAlert(null);
    setTimeout(() => {
      setOverdueQueue((prev) => {
        if (prev.length > 0) {
          setCurrentAlert(prev[0]);
          return prev.slice(1);
        }
        return prev;
      });
    }, 300);
  }, []);

  // Encontrar turnos según mediodía / noche
  const getShiftIdByPeriod = (period: 'lunch' | 'dinner') => {
    const activeShifts = shifts.length > 0 ? shifts : [
      { id: 'd1', name: 'Comida', start_time: '13:00', end_time: '17:00', color: '#f59e0b', days_of_week: [1,2,3,4,5,6,7], is_active: true, sort_order: 1, tenant_id: '' },
      { id: 'd2', name: 'Cena', start_time: '20:00', end_time: '23:30', color: '#6366f1', days_of_week: [1,2,3,4,5,6,7], is_active: true, sort_order: 2, tenant_id: '' }
    ];
    
    if (period === 'lunch') {
      const found = activeShifts.find((s) => 
        s.name.toLowerCase().includes('comida') || 
        s.name.toLowerCase().includes('almuerzo') || 
        s.name.toLowerCase().includes('medio') || 
        parseInt(s.start_time.split(':')[0]) < 18
      );
      return found?.id || activeShifts[0]?.id || null;
    } else {
      const found = activeShifts.find((s) => 
        s.name.toLowerCase().includes('cena') || 
        s.name.toLowerCase().includes('noche') || 
        parseInt(s.start_time.split(':')[0]) >= 18
      );
      return found?.id || activeShifts[1]?.id || null;
    }
  };

  // Genera horas cada 30 mins para todos los turnos disponibles
  const getTimeSlots = () => {
    const slots: { time: string; shiftName: string; color: string }[] = [];
    
    // Si no hay turnos guardados, creamos unos por defecto
    const activeShifts = shifts.length > 0 ? shifts : [
      { id: 'd1', name: 'Comida', start_time: '13:00', end_time: '17:00', color: '#f59e0b', days_of_week: [1,2,3,4,5,6,7], is_active: true, sort_order: 1, tenant_id: '' },
      { id: 'd2', name: 'Cena', start_time: '20:00', end_time: '23:30', color: '#6366f1', days_of_week: [1,2,3,4,5,6,7], is_active: true, sort_order: 2, tenant_id: '' }
    ];

    const filteredShifts = selectedShiftId
      ? activeShifts.filter((s) => s.id === selectedShiftId)
      : activeShifts;

    filteredShifts.forEach((s) => {
      let [h, m] = s.start_time.split(':').map(Number);
      const [endH, endM] = s.end_time.split(':').map(Number);
      let currentMin = h * 60 + m;
      let endMin = endH * 60 + endM;

      if (endMin <= currentMin) {
        endMin += 24 * 60;
      }
      
      while (currentMin <= endMin) {
        const slotH = Math.floor(currentMin / 60) % 24;
        const slotM = currentMin % 60;
        const timeStr = `${String(slotH).padStart(2, '0')}:${String(slotM).padStart(2, '0')}`;
        // Evitar duplicados
        if (!slots.some((sl) => sl.time === timeStr)) {
          slots.push({
            time: timeStr,
            shiftName: s.name,
            color: s.color
          });
        }
        currentMin += 15;
      }
    });

    return slots.sort((a, b) => a.time.localeCompare(b.time));
  };

  if (isLoading) {
    return (
      <div className="min-h-screen bg-stone-50 text-slate-900 flex items-center justify-center">
        <div className="text-center space-y-4">
          <div className="w-12 h-12 border-4 border-green-800 border-t-transparent rounded-full animate-spin mx-auto" />
          <p className="text-slate-650 text-sm font-bold">Cargando gestión de sala...</p>
        </div>
      </div>
    );
  }

  if (!activeRoom) {
    return (
      <div className="min-h-screen bg-stone-50 text-slate-900 flex items-center justify-center p-6">
        <div className="text-center space-y-4 max-w-md">
          <h2 className="text-2xl font-black">No se encontraron salones</h2>
          <p className="text-slate-600 font-bold">
            No tienes salones configurados para este restaurante. Ponte en contacto con el administrador o añade un salón.
          </p>
        </div>
      </div>
    );
  }

  return (
    <div className="app-shell">
      {/* Sidebar de navegación */}
      <Sidebar activeRoom={activeRoom} rooms={rooms} onRoomChange={setActiveRoom} />

      {/* Contenido principal */}
      <div className="main-content">
        {/* Top bar con info del turno y controles */}
        <TopBar
          room={activeRoom}
          rooms={rooms}
          onRoomChange={setActiveRoom}
          mode={mode}
          onModeChange={setMode}
          totalTables={tables.filter((t) => t.room_id === activeRoom.id).length}
          occupiedTables={tables.filter((t) => t.room_id === activeRoom.id && t.status === 'occupied').length}
          reservationsToday={reservations.filter((r) => r.date === new Date().toISOString().slice(0, 10)).length}
        />

        {/* Mobile View Toggle */}
        <div className={cn("p-3 bg-white border-b border-slate-200", isMobile ? "flex" : "hidden")}>

          <div className="flex w-full rounded-2xl bg-slate-100 p-1 border border-slate-200 shadow-inner">
            <button
              onClick={() => setActiveView('map')}
              className={cn(
                "flex-1 py-2 text-sm font-black rounded-xl transition-all cursor-pointer text-center",
                activeView === 'map'
                  ? "bg-green-800 text-white shadow-md"
                  : "text-slate-650 hover:text-slate-900"
              )}
            >
              🗺️ Plano de Sala
            </button>
            <button
              onClick={() => setActiveView('list')}
              className={cn(
                "flex-1 py-2 text-sm font-black rounded-xl transition-all cursor-pointer text-center",
                activeView === 'list'
                  ? "bg-green-800 text-white shadow-md"
                  : "text-slate-650 hover:text-slate-900"
              )}
            >
              📅 Lista de Reservas
            </button>
          </div>
        </div>

        {/* Vista dividida: Lista izquierda + Canvas centro + Próximas llegadas derecha */}
        <div className="dashboard-split flex-1 overflow-hidden">
          {/* Columna 1: Lista de Reservas (Izquierda en PC, pestaña en Móvil) */}
          <div className={cn("h-full flex-col overflow-hidden", isMobile ? (activeView === 'list' ? "flex" : "hidden") : "flex")}>

            <ReservationList
              onReservationClick={(res) => {
                if (res.table_id) {
                  const t = tables.find((t) => t.id === res.table_id);
                  if (t) {
                    setSelectedTable(t);
                    selectTable(t.id);
                    setActiveView('map');
                  }
                }
              }}
            />
          </div>

          {/* Columna 2: Plano de Sala y Mandos (Centro en PC, pestaña en Móvil) */}
          <div className={cn("flex-col p-1.5 md:p-3 gap-2 md:gap-3 overflow-hidden flex-1", isMobile ? (activeView === 'map' ? "flex" : "hidden") : "flex")}>

            {/* Cabecera del plano con Leyenda y Selector de Horas (Timeline) */}
            <div className="flex flex-col gap-1.5 md:gap-3 bg-white border-2 border-slate-200 p-2 md:p-3.5 rounded-3xl shadow-sm">
              {/* Botón para colapsar/desplegar controles de horas en móvil */}
              <div className={cn("items-center justify-between w-full px-1 py-0.5", isMobile ? "flex" : "hidden")}>

                <span className="text-[11px] font-black text-slate-800">
                  {selectedTime === null ? '⏰ Tiempo Real' : `⏰ Reservas: ${selectedTime}`}
                </span>
                <button
                  onClick={() => setShowMobileTimeline(!showMobileTimeline)}
                  className="px-3 py-1.5 bg-blue-50 border border-blue-200 text-blue-600 rounded-xl text-[10px] font-black cursor-pointer hover:bg-blue-100 transition-colors"
                >
                  {showMobileTimeline ? '🙈 Ocultar Horas' : '⏰ Filtrar Horas'}
                </button>
              </div>

              {/* Controles de turnos y horas (visibles siempre en desktop, y en móvil solo si está desplegado) */}
              <div className={cn("flex flex-col gap-2 md:gap-3", isMobile ? (showMobileTimeline ? "flex" : "hidden") : "flex")}>
                <div className={cn("flex justify-between gap-1.5 md:gap-3 border-b border-slate-200 pb-1.5 md:pb-2", isMobile ? "flex-col" : "flex-row items-center")}>
                  <div className={isMobile ? "hidden" : "block"}>

                    <StatusLegend />
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5 md:gap-3 justify-between md:justify-start">
                    {/* Filtro de Turno (Todo el día / Medio día / Noche) */}
                    <div className="flex rounded-xl bg-slate-100 p-0.5 md:p-1 gap-1 border border-slate-200 shadow-inner">
                      <button
                        onClick={() => {
                          setSelectedShift(null);
                          setSelectedTime(null);
                        }}
                        className={cn(
                          "px-2 md:px-3 py-1 md:py-1.5 text-[10px] md:text-xs font-black rounded-lg transition-all cursor-pointer",
                          selectedShiftId === null
                            ? "bg-white text-slate-900 shadow-sm"
                            : "text-slate-650 hover:text-slate-950"
                        )}
                      >
                        Todo el día
                      </button>
                      <button
                        onClick={() => {
                          const id = getShiftIdByPeriod('lunch');
                          setSelectedShift(id);
                          setSelectedTime(null);
                        }}
                        className={cn(
                          "px-2 md:px-3 py-1 md:py-1.5 text-[10px] md:text-xs font-black rounded-lg transition-all cursor-pointer",
                          selectedShiftId === getShiftIdByPeriod('lunch')
                            ? "bg-white text-slate-900 shadow-sm"
                            : "text-slate-650 hover:text-slate-950"
                        )}
                      >
                        Medio día
                      </button>
                      <button
                        onClick={() => {
                          const id = getShiftIdByPeriod('dinner');
                          setSelectedShift(id);
                          setSelectedTime(null);
                        }}
                        className={cn(
                          "px-2 md:px-3 py-1 md:py-1.5 text-[10px] md:text-xs font-black rounded-lg transition-all cursor-pointer",
                          selectedShiftId === getShiftIdByPeriod('dinner')
                            ? "bg-white text-slate-900 shadow-sm"
                            : "text-slate-650 hover:text-slate-950"
                        )}
                      >
                        Noche
                      </button>
                    </div>

                    {!isMobile && <div className="hidden lg:block h-6 w-px bg-slate-250" />}


                    <div className="flex items-center gap-1.5">
                      <span className="text-[9px] md:text-[10px] font-black text-slate-500 uppercase tracking-wider hidden sm:inline">Visualizar hora:</span>
                      <button
                        onClick={() => setSelectedTime(null)}
                        className={cn(
                          "px-2.5 md:px-3.5 py-1 md:py-1.5 rounded-xl text-[10px] md:text-xs font-black border-2 transition-all cursor-pointer",
                          selectedTime === null
                            ? "bg-emerald-600 border-emerald-600 text-white shadow-sm"
                            : "bg-slate-100 border-slate-200 text-slate-700 hover:bg-slate-200 hover:text-slate-950"
                        )}
                      >
                        ⏰ {selectedTime === null ? 'Tiempo Real' : 'Restablecer'}
                      </button>
                    </div>
                  </div>
                </div>

                {/* Selector de Horas del Turno (Timeline Scrollable) */}
                <div className="flex flex-col gap-1.5">
                  {(() => {
                    const slots = getTimeSlots();
                    const groups: Record<string, typeof slots> = {};
                    slots.forEach((s) => {
                      if (!groups[s.shiftName]) groups[s.shiftName] = [];
                      groups[s.shiftName].push(s);
                    });

                    return Object.entries(groups).map(([shiftName, shiftSlots]) => (
                      <div key={shiftName} className="flex flex-col gap-0.5">
                        {selectedShiftId === null && (
                          <span className={cn("text-[8px] md:text-[10px] font-black text-slate-400 uppercase tracking-wider pl-1.5", isMobile ? "hidden" : "block")}>

                            Turno {shiftName}
                          </span>
                        )}
                        <div className="flex items-center gap-1 md:gap-1.5 overflow-x-auto pb-0.5 md:pb-1.5 scrollbar-thin scrollbar-thumb-slate-800 scrollbar-track-transparent">
                          {shiftSlots.map((slot) => {
                            const isActive = selectedTime === slot.time;
                            return (
                              <button
                                key={slot.time}
                                onClick={() => setSelectedTime(slot.time)}
                                className={cn(
                                  "px-2.5 md:px-3.5 py-1 md:py-1.5 rounded-xl border text-[10px] md:text-xs font-bold transition-all shrink-0 flex items-center gap-1 md:gap-1.5",
                                  isActive
                                    ? "bg-green-800 border-green-800 text-white shadow-md cursor-pointer border-2"
                                    : "bg-white border-slate-300 text-slate-700 hover:bg-slate-100 hover:text-slate-950 cursor-pointer border-2"
                                )}
                              >
                                <div
                                  className="w-1.5 h-1.5 rounded-full"
                                  style={{ backgroundColor: slot.color }}
                                />
                                <span>{slot.time}</span>
                              </button>
                            );
                          })}
                        </div>
                      </div>
                    ));
                  })()}
                </div>
              </div>
            </div>

            {/* Canvas del plano */}
            <FloorCanvas
              room={activeRoom}
              onRoomChange={setActiveRoom}
              onTableClick={(table) => setSelectedTable(table)}
            />
          </div>

          {/* Columna 3: Próximas llegadas (solo desktop) */}
          <ProximasLlegadas
            reservations={reservations}
            tables={tables}
            onReservationClick={(res) => {
              if (res.table_id) {
                const t = tables.find((t) => t.id === res.table_id);
                if (t) { setSelectedTable(t); selectTable(t.id); }
              }
            }}
          />
        </div>
      </div>

      {/* Modales */}
      <TableDetailModal
        table={selectedTable}
        onClose={() => {
          setSelectedTable(null);
          selectTable(null);
        }}
      />
      <ReservationModal />
      <RoomModal onRoomChange={setActiveRoom} />

      {/* Overdue Reservation Alert Popup */}
      <AnimatePresence>
        {currentAlert && (() => {
          const isOccupiedAlert = currentAlert.startsWith('occupied-');
          const resId = isOccupiedAlert ? currentAlert.slice(9) : currentAlert;
          const res = reservations.find((r) => r.id === resId);
          if (!res) return null;
          
          const grace = snoozedMinutes[currentAlert] || 0;
          const [rh, rm] = res.time.slice(0, 5).split(':').map(Number);
          const resMin = rh * 60 + rm;
          const nowMin = nowTime.getHours() * 60 + nowTime.getMinutes();
          const minutesLate = nowMin - resMin;
          const remaining = overdueQueue.length;

          // Find the table label(s) and any occupied table ID
          let tableLabel = '—';
          let conflictingTableId: string | null = null;
          if (res.table_id) {
            const t = tables.find((tbl) => tbl.id === res.table_id);
            tableLabel = t ? `Mesa ${t.label}` : '—';
            if (t?.status === 'occupied') {
              conflictingTableId = t.id;
            }
          } else if (res.group_id) {
            const group = tableGroups.find((g) => g.id === res.group_id);
            if (group) {
              const memberLabels = tables
                .filter((tbl) => group.member_table_ids.includes(tbl.id))
                .map((tbl) => tbl.label)
                .join('+');
              tableLabel = memberLabels ? `Mesas ${memberLabels}` : '—';
              
              const occupiedMember = tables.find((tbl) => group.member_table_ids.includes(tbl.id) && tbl.status === 'occupied');
              if (occupiedMember) {
                conflictingTableId = occupiedMember.id;
              }
            }
          }

          return (
            <motion.div
              key={currentAlert}
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0 }}
              className="fixed inset-0 z-[999] flex items-center justify-center"
              style={{ background: 'rgba(0,0,0,0.55)', backdropFilter: 'blur(4px)' }}
            >
              <motion.div
                initial={{ scale: 0.88, opacity: 0, y: 24 }}
                animate={{ scale: 1, opacity: 1, y: 0 }}
                exit={{ scale: 0.88, opacity: 0, y: 24 }}
                transition={{ type: 'spring', stiffness: 340, damping: 28 }}
                className="bg-white rounded-3xl shadow-2xl border-2 border-orange-200 w-full max-w-md mx-4 overflow-hidden"
              >
                {/* Header */}
                <div className={cn(
                  "px-6 py-5 flex items-start justify-between text-white",
                  isOccupiedAlert 
                    ? "bg-gradient-to-r from-red-650 to-orange-600 border-b border-red-100" 
                    : "bg-gradient-to-r from-orange-500 to-red-500"
                )}>
                  <div className="flex items-center gap-3">
                    <div className="w-11 h-11 bg-white/20 rounded-2xl flex items-center justify-center">
                      <AlertTriangle size={22} className="text-white" />
                    </div>
                    <div>
                      <p className="font-black text-sm uppercase tracking-wider">
                        {isOccupiedAlert ? '⚠️ Mesa Sigue Ocupada' : '⚠️ Reserva Sin Sentar'}
                      </p>
                      <p className="text-orange-100 text-xs font-bold mt-0.5">
                        {isOccupiedAlert 
                          ? `Debía sentarse a las ${res.time.slice(0, 5)}`
                          : `Lleva ${minutesLate} min de retraso`}
                      </p>
                    </div>
                  </div>
                  {remaining > 0 && (
                    <div className="bg-white/20 text-white text-[10px] font-black px-2.5 py-1 rounded-xl uppercase tracking-wider">
                      +{remaining} más
                    </div>
                  )}
                </div>

                {/* Body */}
                <div className="px-6 py-5">
                  <div className="flex items-center gap-4 mb-5">
                    <div className="w-14 h-14 bg-orange-100 rounded-2xl flex items-center justify-center shrink-0">
                      <span className="text-2xl font-black text-orange-600">
                        {res.guest_name.charAt(0).toUpperCase()}
                      </span>
                    </div>
                    <div className="flex-1 min-w-0">
                      <p className="font-black text-slate-900 text-lg leading-tight truncate">{res.guest_name}</p>
                      <p className="text-slate-500 text-sm font-bold">{res.reservation_number}</p>
                    </div>
                  </div>

                  {isOccupiedAlert ? (
                    <div className="bg-red-50 border border-red-200 rounded-2xl p-4 mb-5 text-red-950 text-xs font-semibold leading-relaxed">
                      ❌ La <strong>{tableLabel}</strong> asignada a esta reserva sigue en servicio y ocupada por comensales anteriores.
                      <p className="mt-2 text-[11px] text-slate-505 font-extrabold">
                        Puedes posponer la llegada de la reserva 5 minutos o liberar la mesa anterior directamente para mandarla a limpieza.
                      </p>
                    </div>
                  ) : (
                    <div className="grid grid-cols-3 gap-3 mb-5">
                      <div className="bg-slate-50 rounded-2xl p-3 text-center border border-slate-200">
                        <Clock size={14} className="text-slate-400 mx-auto mb-1" />
                        <p className="font-black text-slate-900 text-sm">{res.time.slice(0, 5)}</p>
                        <p className="text-slate-400 text-[10px] font-bold uppercase tracking-wide">Hora</p>
                      </div>
                      <div className="bg-slate-50 rounded-2xl p-3 text-center border border-slate-200">
                        <span className="text-sm block mb-1">👥</span>
                        <p className="font-black text-slate-900 text-sm">{res.party_size}</p>
                        <p className="text-slate-400 text-[10px] font-bold uppercase tracking-wide">Personas</p>
                      </div>
                      <div className="bg-slate-50 rounded-2xl p-3 text-center border border-slate-200">
                        <span className="text-sm block mb-1">🪑</span>
                        <p className="font-black text-slate-900 text-sm truncate">{tableLabel}</p>
                        <p className="text-slate-400 text-[10px] font-bold uppercase tracking-wide">Mesa</p>
                      </div>
                    </div>
                  )}

                  {grace > 0 && !isOccupiedAlert && (
                    <div className="bg-amber-50 border border-amber-200 rounded-2xl px-4 py-2.5 mb-4 text-center">
                      <p className="text-amber-700 text-xs font-black">⏱ Tiempo extra concedido: +{grace} min</p>
                    </div>
                  )}

                  {grace > 0 && isOccupiedAlert && (
                    <div className="bg-amber-50 border border-amber-200 rounded-2xl px-4 py-2.5 mb-4 text-center">
                      <p className="text-amber-700 text-xs font-black">⏱ Espera de mesa pospuesta: +{grace} min</p>
                    </div>
                  )}

                  {res.notes && (
                    <div className="bg-blue-50 border border-blue-200 rounded-2xl px-4 py-2.5 mb-4">
                      <p className="text-blue-700 text-xs font-bold">📝 {res.notes}</p>
                    </div>
                  )}

                  {/* Actions */}
                  <div className="flex flex-col gap-2.5">
                    <button
                      onClick={() => handleSnoozeAlert(currentAlert)}
                      className="w-full py-3.5 bg-amber-500 hover:bg-amber-600 text-white font-black rounded-2xl transition-colors text-sm flex items-center justify-center gap-2 shadow-sm cursor-pointer"
                    >
                      <Clock size={16} />
                      Posponer llegada +5 min
                    </button>

                    {isOccupiedAlert && conflictingTableId && (
                      <button
                        onClick={async () => {
                          const floorStore = useFloorStore.getState();
                          await floorStore.clearTable(conflictingTableId!);
                          toast.success('Mesa anterior liberada e iniciada en limpieza.');
                          handleDismissAlert(currentAlert);
                        }}
                        className="w-full py-3.5 bg-emerald-600 hover:bg-emerald-700 text-white font-black rounded-2xl transition-colors text-sm flex items-center justify-center gap-2 shadow-sm cursor-pointer"
                      >
                        ✅ Liberar y Limpiar Mesa Anterior
                      </button>
                    )}

                    {!isOccupiedAlert && (
                      <button
                        onClick={() => handleCancelFromAlert(res.id)}
                        className="w-full py-3.5 bg-red-600 hover:bg-red-700 text-white font-black rounded-2xl transition-colors text-sm flex items-center justify-center gap-2 shadow-sm cursor-pointer"
                      >
                        <X size={16} />
                        Cancelar reserva
                      </button>
                    )}

                    <button
                      onClick={() => handleDismissAlert(currentAlert)}
                      className="w-full py-2.5 bg-slate-100 hover:bg-slate-200 text-slate-655 font-black rounded-2xl transition-colors text-xs cursor-pointer"
                    >
                      Ignorar esta vez
                    </button>
                  </div>
                </div>
              </motion.div>
            </motion.div>
          );
        })()}
      </AnimatePresence>
    </div>
  );
}

export default function DashboardPage() {
  return (
    <Suspense>
      <DashboardPageInner />
    </Suspense>
  );
}

interface ProximasLlegadasProps {
  reservations: any[];
  tables: any[];
  onReservationClick: (res: any) => void;
}

function ProximasLlegadas({ reservations, tables, onReservationClick }: ProximasLlegadasProps) {
  const todayStr = new Date().toISOString().slice(0, 10);
  const nowMin = new Date().getHours() * 60 + new Date().getMinutes();

  const upcoming = reservations
    .filter((r) => {
      if (r.date !== todayStr) return false;
      if (r.status === 'cancelled' || r.status === 'no_show' || r.status === 'completed') return false;
      const [h, m] = r.time.slice(0, 5).split(':').map(Number);
      const rMin = h * 60 + m;
      return rMin >= nowMin - 30 && rMin <= nowMin + 180; // -30 min to +3 hours
    })
    .sort((a, b) => a.time.localeCompare(b.time))
    .slice(0, 12);

  const getStatusBadge = (status: string) => {
    switch (status) {
      case 'confirmed': return { label: 'Confirmada', bg: 'bg-amber-100', text: 'text-amber-800' };
      case 'seated':    return { label: 'En sala',    bg: 'bg-red-100',   text: 'text-red-800' };
      case 'pending':   return { label: 'Pendiente',  bg: 'bg-slate-100', text: 'text-slate-700' };
      default:          return { label: status,       bg: 'bg-slate-100', text: 'text-slate-700' };
    }
  };

  return (
    <div className="hidden xl:flex flex-col w-[220px] shrink-0 border-l-2 border-stone-200 bg-stone-50 overflow-hidden">
      <div className="px-4 py-3 border-b border-stone-200">
        <h3 className="text-xs font-black text-slate-700 uppercase tracking-wider">Próximas llegadas</h3>
        <p className="text-[10px] text-slate-400 font-bold mt-0.5">Próximas 3 horas</p>
      </div>
      <div className="flex-1 overflow-y-auto py-2">
        {upcoming.length === 0 ? (
          <div className="px-4 py-6 text-center">
            <p className="text-slate-400 text-xs font-bold">Sin llegadas próximas</p>
          </div>
        ) : (
          <ul className="space-y-1 px-2">
            {upcoming.map((res) => {
              const badge = getStatusBadge(res.status);
              const tableLabel = res.table_id
                ? tables.find((t: any) => t.id === res.table_id)?.label ?? '—'
                : '—';
              return (
                <li key={res.id}>
                  <button
                    onClick={() => onReservationClick(res)}
                    className="w-full text-left px-3 py-2.5 rounded-2xl hover:bg-stone-100 transition-colors border-2 border-transparent hover:border-stone-200 cursor-pointer"
                  >
                    <div className="flex items-center justify-between gap-1 mb-1">
                      <span className="text-sm font-black text-slate-900">{res.time.slice(0, 5)}</span>
                      <span className={cn('text-[9px] font-black px-1.5 py-0.5 rounded-lg uppercase tracking-wide', badge.bg, badge.text)}>
                        {badge.label}
                      </span>
                    </div>
                    <p className="text-xs font-bold text-slate-700 truncate leading-tight">{res.guest_name}</p>
                    <div className="flex items-center gap-2 mt-0.5">
                      <span className="text-[10px] text-slate-400 font-bold">👥 {res.party_size}</span>
                      {tableLabel !== '—' && (
                        <span className="text-[10px] text-slate-400 font-bold">· M{tableLabel}</span>
                      )}
                    </div>
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </div>
    </div>
  );
}

function StatusLegend() {
  const statuses = [
    { label: 'Disponible', color: '#22c55e' },
    { label: 'Ocupada',    color: '#ef4444' },
    { label: 'Reservada',  color: '#f59e0b' },
    { label: 'Limpieza',   color: '#8b5cf6' },
    { label: 'Bloqueada',  color: '#6b7280' },
  ];

  return (
    <div className="flex items-center gap-4 px-1">
      {statuses.map((s) => (
        <div key={s.label} className="flex items-center gap-1.5">
          <div className="w-2.5 h-2.5 rounded-full" style={{ backgroundColor: s.color }} />
          <span className="text-slate-700 text-xs font-black">{s.label}</span>
        </div>
      ))}
    </div>
  );
}
