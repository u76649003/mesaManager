'use client';

import { useEffect, useMemo, useState, useRef } from 'react';
import { motion, AnimatePresence } from 'framer-motion';
import { useForm } from 'react-hook-form';
import { useReservationStore } from '@/stores/useReservationStore';
import { useFloorStore } from '@/stores/useFloorStore';
import {
  X, User, Phone, Mail, Users, Calendar, Clock, FileText,
  AlertTriangle, ChevronDown, ChevronUp, CheckCircle, Map,
} from 'lucide-react';
import { format, parseISO } from 'date-fns';
import { es } from 'date-fns/locale';
import { cn } from '@/lib/utils';
import { toast } from 'sonner';
import type { Table, TableGroup, Waiter } from '@/types';
import { createClient } from '@/lib/supabase/client';
import { sendReservationConfirmationEmail, sendPaymentRequestEmail } from '@/app/actions/emails';
import { useIsMobile } from '@/hooks/useIsMobile';
import {
  claimIntent, createReservationWithRetry, intentSlot, isTransient, releaseIntent, validateDuration,
  type ReservationRequestPayload, type ReservationRow,
} from '@/lib/reservationRequest';
import { mergeById, resolveReservationTables, tableFieldsForUpdate } from '@/lib/reservationTables';

const OFFLINE_MESSAGE = 'Sin conexión: no se ha enviado la reserva. Revisa la red y pulsa Guardar de nuevo.';

/** Postgres devuelve TIME como HH:MM:SS; el formulario y los huecos usan HH:MM. */
const toHHMM = (t?: string | null) => (t ? t.slice(0, 5) : '');

interface FormValues {
  guest_name:        string;
  guest_phone:       string;
  guest_email:       string;
  party_size:        number;
  date:              string;
  time:              string;
  duration_minutes:  number;
  shift_id:          string;
  waiter_id:         string;
  notes:             string;
  send_email:        boolean;
  is_prepayment:     boolean;
  prepayment_amount: number;
  prepayment_reason: string;
  payment_method:    'online' | 'bizum';
  bizum_phone:       string;
  bizum_name:        string;
  custom_message:    string;
}

export function ReservationModal() {
  const {
    isModalOpen,
    editingReservation,
    prefillTableIds,
    selectedDate,
    selectedTime,
    shifts,
    reservations,
    closeModal,
    addReservation,
    updateReservation,
    removeReservation,
  } = useReservationStore();

  const {
    rooms, tables: storeTables, tableGroups: storeGroups, fetchRooms,
    mergeTables, splitGroup, selectTable, toggleTableSelection, clearMultiSelection,
  } = useFloorStore();

  // QA F1/F2: la store del plano solo tiene el salón abierto en el plano, y en la
  // Agenda abierta por URL está vacía. El modal carga todas las mesas y uniones
  // activas del restaurante al abrirse y las une a las de la store.
  const [floorStatus, setFloorStatus] = useState<'loading' | 'ready' | 'error'>('loading');
  const [loadedTables, setLoadedTables] = useState<Table[]>([]);
  const [loadedGroups, setLoadedGroups] = useState<TableGroup[]>([]);
  const tables = useMemo(() => mergeById(storeTables, loadedTables), [storeTables, loadedTables]);
  const tableGroups = useMemo(() => mergeById(storeGroups, loadedGroups), [storeGroups, loadedGroups]);

  const isMobile = useIsMobile();

  const [selectedTables, setSelectedTables]           = useState<string[]>([]);
  // true solo cuando el usuario cambia las mesas; si no, la edición no envía mesas.
  const [tablesTouched, setTablesTouched]             = useState(false);
  // Edición cuya unión aún no se conoce: no es "sin mesa".
  const [initialTablesUnknown, setInitialTablesUnknown] = useState(false);
  const [waiters, setWaiters]                         = useState<Waiter[]>([]);
  const [createdPrepaymentRes, setCreatedPrepaymentRes] = useState<any>(null);
  const [activeRoomId, setActiveRoomId]               = useState<string>('');
  const [showContactDetails, setShowContactDetails]   = useState(false);
  const [showAdvanced, setShowAdvanced]               = useState(false);
  const [showMapPicker, setShowMapPicker]             = useState(false);
  const [isMessageManuallyEdited, setIsMessageManuallyEdited] = useState(false);

  /* ── Waiters ─────────────────────────────────────── */
  useEffect(() => {
    if (!isModalOpen) return;
    (async () => {
      try {
        const { createClient } = await import('@/lib/supabase/client');
        const supabase = createClient();
        const { data } = await supabase.from('waiters').select('*').eq('is_active', true).order('name');
        setWaiters(data || []);
      } catch { /* ignore */ }
    })();
  }, [isModalOpen]);

  /* ── Mesas y uniones del restaurante (F1/F2) ───────── */
  useEffect(() => {
    if (!isModalOpen) return;
    let cancelled = false;
    setFloorStatus('loading');
    (async () => {
      try {
        const supabase = createClient();
        if (useFloorStore.getState().rooms.length === 0) await fetchRooms();
        const [tablesRes, groupsRes] = await Promise.all([
          supabase.from('tables').select('*, table_type:table_types(*)').eq('is_active', true).order('sort_order', { ascending: true }),
          supabase.from('table_groups').select('id, room_id, label, is_active, table_group_members(table_id)').eq('is_active', true),
        ]);
        if (tablesRes.error) throw tablesRes.error;
        if (groupsRes.error) throw groupsRes.error;
        type GroupRow = { id: string; room_id: string; label: string | null; is_active: boolean; table_group_members: { table_id: string }[] | null };
        const toGroup = (g: GroupRow): TableGroup => ({
          id: g.id, room_id: g.room_id, label: g.label || '', is_active: g.is_active,
          member_table_ids: (g.table_group_members || []).map((m) => m.table_id),
        });
        const groups = ((groupsRes.data || []) as GroupRow[]).map(toGroup);
        // La unión de la reserva que se edita, aunque ya no figure como activa.
        const ownGroupId = useReservationStore.getState().editingReservation?.group_id;
        if (ownGroupId && !groups.some((g) => g.id === ownGroupId)) {
          const { data: own, error: ownError } = await supabase
            .from('table_groups').select('id, room_id, label, is_active, table_group_members(table_id)')
            .eq('id', ownGroupId).maybeSingle();
          if (ownError) throw ownError;
          if (own) groups.push(toGroup(own as GroupRow));
        }
        if (cancelled) return;
        setLoadedTables((tablesRes.data || []) as Table[]);
        setLoadedGroups(groups);
        setFloorStatus('ready');
      } catch (err) {
        console.error('Error loading tables for reservation modal:', err);
        if (!cancelled) setFloorStatus('error');
      }
    })();
    return () => { cancelled = true; };
  }, [isModalOpen, editingReservation?.id]); // eslint-disable-line

  /* ── Form ────────────────────────────────────────── */
  const {
    register, handleSubmit, reset, watch, setValue,
    formState: { errors, isSubmitting },
  } = useForm<FormValues>({
    defaultValues: {
      date: selectedDate, duration_minutes: 90, party_size: 2,
      guest_name: '', guest_phone: '', guest_email: '',
      time: toHHMM(useReservationStore.getState().selectedTime),
      shift_id: '', waiter_id: '', notes: '',
      send_email: false, is_prepayment: false,
      prepayment_amount: 20, prepayment_reason: '',
      payment_method: 'online', bizum_phone: '600000000',
      bizum_name: 'La Terrazza Restaurant', custom_message: '',
    },
  });

  const watchDate           = watch('date');
  const watchTime           = watch('time');
  const watchShiftId        = watch('shift_id');
  const watchIsPrepayment   = watch('is_prepayment');
  const watchSendEmail      = watch('send_email');
  const watchGuestName      = watch('guest_name') || '';
  const watchPartySize      = watch('party_size') || 2;
  const watchPrepaymentAmount = watch('prepayment_amount') || 20;
  const watchDuration       = watch('duration_minutes') || 90;
  const watchPaymentMethod  = watch('payment_method');

  /* ── Init form on open ───────────────────────────── */
  useEffect(() => {
    setIsMessageManuallyEdited(false);
    setTablesTouched(false);
    let initialTables: string[] = [];
    let unknown = false;

    if (editingReservation) {
      reset({
        guest_name: editingReservation.guest_name,
        guest_phone: editingReservation.guest_phone ?? '',
        guest_email: editingReservation.guest_email ?? '',
        party_size: editingReservation.party_size,
        date: editingReservation.date,
        time: toHHMM(editingReservation.time),
        duration_minutes: editingReservation.duration_minutes,
        shift_id: editingReservation.shift_id ?? '',
        waiter_id: editingReservation.waiter_id ?? '',
        notes: editingReservation.notes ?? '',
        send_email: editingReservation.send_email ?? false,
        is_prepayment: editingReservation.is_prepayment ?? false,
        prepayment_amount: editingReservation.prepayment_amount ?? 20,
        prepayment_reason: editingReservation.prepayment_reason ?? '',
        payment_method: editingReservation.payment_method ?? 'online',
        bizum_phone: editingReservation.bizum_phone ?? '600000000',
        bizum_name: editingReservation.bizum_name ?? 'La Terrazza Restaurant',
        custom_message: '',
      });
      const resolved = resolveReservationTables(editingReservation, tableGroups);
      unknown = resolved === null;
      initialTables = resolved ?? [];
    } else {
      reset({
        date: selectedDate, duration_minutes: 90, party_size: 2,
        guest_name: '', guest_phone: '', guest_email: '',
        time: toHHMM(selectedTime),
        shift_id: '', waiter_id: '', notes: '',
        send_email: false, is_prepayment: false,
        prepayment_amount: 20, prepayment_reason: '',
        payment_method: 'online', bizum_phone: '600000000',
        bizum_name: 'La Terrazza Restaurant', custom_message: '',
      });
      initialTables = prefillTableIds ?? [];
    }

    setSelectedTables(initialTables);
    setInitialTablesUnknown(unknown);

    let defaultRoomId = editingReservation?.room_id ?? '';
    if (initialTables.length > 0) {
      const t = tables.find((tab) => tab.id === initialTables[0]);
      if (t) defaultRoomId = t.room_id;
    }
    if (!defaultRoomId || !rooms.some((r) => r.id === defaultRoomId)) {
      defaultRoomId = useReservationStore.getState().selectedRoomId || (rooms[0]?.id ?? '');
    }
    setActiveRoomId(defaultRoomId);
    setShowContactDetails(false);
    setShowAdvanced(false);
    setShowMapPicker(false);
  }, [editingReservation, prefillTableIds, isModalOpen]); // eslint-disable-line

  /* ── Mesas de la reserva cuando llegan los datos (F1) ── */
  useEffect(() => {
    if (!isModalOpen || !editingReservation || tablesTouched || !initialTablesUnknown) return;
    const resolved = resolveReservationTables(editingReservation, tableGroups);
    if (resolved === null) return;
    setSelectedTables(resolved);
    setInitialTablesUnknown(false);
    const t = tables.find((tab) => tab.id === resolved[0]);
    if (t) setActiveRoomId(t.room_id);
  }, [tableGroups, tables, isModalOpen, editingReservation, tablesTouched, initialTablesUnknown]);

  /* ── Sala por defecto cuando llegan las salas ───────── */
  useEffect(() => {
    if (!isModalOpen || activeRoomId || rooms.length === 0) return;
    setActiveRoomId(useReservationStore.getState().selectedRoomId || rooms[0].id);
  }, [isModalOpen, rooms, activeRoomId]);

  /** Cambio de mesas hecho por el usuario: solo entonces la edición las envía. */
  const chooseTables = (ids: string[]) => {
    setSelectedTables(ids);
    setTablesTouched(true);
    setInitialTablesUnknown(false);
  };

  /* ── Sync selected tables → floor store (visual preview) ── */
  useEffect(() => {
    if (!isModalOpen) {
      clearMultiSelection();
      selectTable(null);
      return;
    }
    clearMultiSelection();
    if (selectedTables.length === 1) {
      selectTable(selectedTables[0]);
    } else if (selectedTables.length > 1) {
      selectedTables.forEach((id) => toggleTableSelection(id));
    } else {
      selectTable(null);
    }
  }, [selectedTables, isModalOpen]); // eslint-disable-line

  /* ── Cleanup on close ────────────────────────────── */
  useEffect(() => {
    if (!isModalOpen) {
      clearMultiSelection();
      selectTable(null);
    }
  }, [isModalOpen]); // eslint-disable-line

  /* ── Auto-set shift from time ────────────────────── */
  useEffect(() => {
    if (!watchTime || !shifts || shifts.length === 0) return;
    const matchingShift = shifts.find(
      (s) => s.is_active && watchTime >= s.start_time && watchTime <= s.end_time
    );
    if (matchingShift) setValue('shift_id', matchingShift.id);
  }, [watchTime, shifts, setValue]);

  /* ── Auto-set time from shift ────────────────────── */
  useEffect(() => {
    if (!watchShiftId) return;
    const shift = shifts.find((s) => s.id === watchShiftId);
    if (!shift) return;
    const [sh, sm] = shift.start_time.split(':').map(Number);
    const [eh, em] = shift.end_time.split(':').map(Number);
    const startMin = sh * 60 + sm;
    let endMin = eh * 60 + em;
    if (endMin <= startMin) endMin += 1440;
    if (watchTime) {
      const [th, tm] = watchTime.split(':').map(Number);
      const timeMin = th * 60 + tm;
      if (!(timeMin >= startMin && timeMin <= endMin)) setValue('time', toHHMM(shift.start_time));
    } else {
      setValue('time', toHHMM(shift.start_time));
    }
  }, [watchShiftId, setValue, shifts]); // eslint-disable-line

  /* ── Auto-set party_size from selected tables ─────── */
  useEffect(() => {
    if (!editingReservation && selectedTables.length > 0) {
      const sumCap = selectedTables.reduce((sum, id) => {
        const t = tables.find((t) => t.id === id);
        return sum + (t?.capacity ?? t?.table_type?.capacity ?? 4);
      }, 0);
      if (sumCap > 0) setValue('party_size', sumCap);
    }
  }, [selectedTables, tables, setValue, editingReservation]);

  /* ── Auto-generate email message ────────────────── */
  useEffect(() => {
    if (isMessageManuallyEdited) return;
    const d = watchDate || '';
    const t = watchTime?.slice(0, 5) || '';
    let msg = '';
    if (watchIsPrepayment) {
      if (watchPaymentMethod === 'bizum') {
        msg = `Hola ${watchGuestName}, para confirmar tu reserva de ${watchPartySize} personas el ${d} a las ${t}, realiza un Bizum de ${watchPrepaymentAmount} € al teléfono ${watch('bizum_phone') || ''} (Beneficiario: ${watch('bizum_name') || ''}).`;
      } else {
        msg = `Hola ${watchGuestName}, para confirmar tu reserva de ${watchPartySize} personas el ${d} a las ${t}, realiza el pago de garantía de ${watchPrepaymentAmount} € en la pasarela de pago seguro.`;
      }
    } else if (watchSendEmail) {
      msg = `Hola ${watchGuestName}, tu reserva para el ${d} a las ${t} para ${watchPartySize} personas ha sido confirmada. ¡Te esperamos!`;
    }
    setValue('custom_message', msg);
  }, [watchIsPrepayment, watchSendEmail, watchGuestName, watchDate, watchTime, watchPartySize, watchPrepaymentAmount, watchPaymentMethod, watch('bizum_phone'), watch('bizum_name'), isMessageManuallyEdited, setValue]); // eslint-disable-line

  /* ── Room change ─────────────────────────────────── */
  const handleRoomChange = (roomId: string) => {
    setActiveRoomId(roomId);
    const kept = selectedTables.filter((tid) => {
      const tab = tables.find((t) => t.id === tid);
      return tab && tab.room_id === roomId;
    });
    // Mirar otro salón sin mesas elegidas no es un cambio de mesas.
    if (kept.length !== selectedTables.length) chooseTables(kept);
  };

  /* ── Close ───────────────────────────────────────── */
  const handleClose = () => {
    setCreatedPrepaymentRes(null);
    closeModal();
  };

  /* ── Availability helpers ────────────────────────── */
  const isTableReservedAtSlot = (tableId: string) => {
    if (!watchDate || !watchTime) return false;
    const getMin = (t: string) => { const [h, m] = t.split(':').map(Number); return h * 60 + m; };
    const targetStart = getMin(watchTime);
    const targetEnd = targetStart + Number(watchDuration);
    return reservations.some((r) => {
      if (r.date !== watchDate) return false;
      if (r.status === 'cancelled' || r.status === 'no_show') return false;
      if (r.is_prepayment && r.payment_status === 'pending') return false;
      if (editingReservation && r.id === editingReservation.id) return false;
      const resStart = getMin(r.time);
      const resEnd = resStart + (r.duration_minutes || 90);
      if (!(targetStart < resEnd && targetEnd > resStart)) return false;
      if (r.table_id === tableId) return true;
      if (r.group_id) {
        const group = tableGroups.find((g) => g.id === r.group_id);
        return group?.member_table_ids.includes(tableId) ?? false;
      }
      return false;
    });
  };

  const isDateClosed = (dateStr: string) => {
    if (!shifts || shifts.length === 0) return false;
    const parts = dateStr.split('-');
    if (parts.length !== 3) return false;
    const date = new Date(Number(parts[0]), Number(parts[1]) - 1, Number(parts[2]));
    const dow = date.getDay() === 0 ? 7 : date.getDay();
    return !shifts.filter((s) => s.is_active).some((s) => s.days_of_week.includes(dow));
  };

  const isClosedDaySelected = watchDate ? isDateClosed(watchDate) : false;

  /* ── Time slots ──────────────────────────────────── */
  const getTimeSlots = () => {
    if (!shifts || shifts.length === 0) return [];
    const slots: string[] = [];
    const activeShifts = watchShiftId
      ? shifts.filter((s) => s.id === watchShiftId && s.is_active)
      : shifts.filter((s) => s.is_active);
    activeShifts.forEach((shift) => {
      const [sh, sm] = shift.start_time.split(':').map(Number);
      const [eh, em] = shift.end_time.split(':').map(Number);
      let startMin = sh * 60 + sm;
      let endMin = eh * 60 + em;
      if (endMin <= startMin) endMin += 1440;
      for (let m = startMin; m <= endMin; m += 15) {
        const h2 = Math.floor((m % 1440) / 60);
        const m2 = m % 60;
        const str = `${String(h2).padStart(2, '0')}:${String(m2).padStart(2, '0')}`;
        if (!slots.includes(str)) slots.push(str);
      }
    });
    return slots.sort();
  };

  /* ── Computed suggestions ────────────────────────── */
  const getSuggestions = () => {
    const singles = tables
      .filter((t) => t.is_active && t.room_id === activeRoomId && !isTableReservedAtSlot(t.id))
      .filter((t) => (t.capacity ?? t.table_type?.capacity ?? 4) >= watchPartySize)
      .sort((a, b) => {
        const ca = a.capacity ?? a.table_type?.capacity ?? 4;
        const cb = b.capacity ?? b.table_type?.capacity ?? 4;
        return ca - cb;
      })
      .slice(0, 5);

    const groups = tableGroups
      .filter((g) => {
        const members = tables.filter((t) => g.member_table_ids.includes(t.id));
        if (members.length < 2) return false;
        const totalCap = members.reduce((s, t) => s + (t.capacity ?? t.table_type?.capacity ?? 4), 0);
        if (totalCap < watchPartySize) return false;
        return members.every((t) => !isTableReservedAtSlot(t.id));
      })
      .slice(0, 3);

    return { singles, groups };
  };

  /* ── Selection helpers ───────────────────────────── */
  const selectSingleTable = (tableId: string) => {
    chooseTables([tableId]);
    const t = tables.find((t) => t.id === tableId);
    if (t) setActiveRoomId(t.room_id);
  };

  const selectGroup = (groupId: string) => {
    const group = tableGroups.find((g) => g.id === groupId);
    if (!group) return;
    chooseTables(group.member_table_ids);
    const t = tables.find((t) => group.member_table_ids.includes(t.id));
    if (t) setActiveRoomId(t.room_id);
  };

  const toggleMapTable = (tableId: string) => {
    if (selectedTables.includes(tableId)) {
      chooseTables(selectedTables.filter((id) => id !== tableId));
    } else {
      chooseTables([...selectedTables, tableId]);
    }
  };

  /* ── Summary helpers ─────────────────────────────── */
  const getSelectionLabel = () => {
    if (selectedTables.length === 0) {
      if (initialTablesUnknown) return floorStatus === 'error' ? 'Mesas actuales (sin cambios)' : 'Cargando mesas…';
      return 'Sin mesa';
    }
    if (selectedTables.length === 1) {
      const t = tables.find((t) => t.id === selectedTables[0]);
      return t ? `Mesa ${t.label}` : 'Mesa';
    }
    const labels = tables
      .filter((t) => selectedTables.includes(t.id))
      .map((t) => t.label)
      .join(' + ');
    return `Mesas ${labels}`;
  };

  const getCapacityLabel = () => {
    if (selectedTables.length === 0) return '';
    const totalCap = selectedTables.reduce((sum, id) => {
      const t = tables.find((t) => t.id === id);
      return sum + (t?.capacity ?? t?.table_type?.capacity ?? 4);
    }, 0);
    return `${totalCap} plazas`;
  };

  const dateLabel = (() => {
    try {
      return watchDate ? format(parseISO(watchDate), "EEE d 'de' MMM", { locale: es }) : '—';
    } catch { return watchDate || '—'; }
  })();

  /* ── Submit ──────────────────────────────────────── */
  const onSubmit = async (data: FormValues) => {
    if (typeof navigator !== 'undefined' && navigator.onLine === false) {
      toast.error(OFFLINE_MESSAGE);
      return;
    }
    const durationError = validateDuration(Number(data.duration_minutes ?? 90));
    if (durationError) {
      toast.error(durationError);
      return;
    }
    // Al editar, las mesas solo se envían si el usuario las cambió (QA F1). Si no,
    // el servidor conserva las suyas y comprueba los solapes si cambia la hora.
    const sendTables = !editingReservation || tablesTouched;
    for (const tableId of sendTables ? selectedTables : []) {
      if (isTableReservedAtSlot(tableId)) {
        const conflictingTable = tables.find((t) => t.id === tableId);
        toast.error(`La Mesa ${conflictingTable?.label || 'seleccionada'} ya está reservada en ese intervalo.`);
        return;
      }
    }

    let finalTableId: string | undefined;
    let finalGroupId: string | undefined;
    let createdGroupId: string | undefined;

    const sameMembers = (g: { member_table_ids: string[] }) =>
      g.member_table_ids.length === selectedTables.length && selectedTables.every((id) => g.member_table_ids.includes(id));

    if (sendTables && selectedTables.length > 1) {
      // Reutilizar la unión activa con exactamente esas mesas (la de la propia
      // reserva u otra libre). Si no hay ninguna en local, mergeTables reutiliza la
      // del servidor (otro cliente o un reintento) o crea una nueva, para que la
      // clave del alta siga describiendo el mismo cuerpo.
      const existing = (editingReservation?.group_id && tableGroups.find((g) => g.id === editingReservation.group_id && sameMembers(g)))
        || tableGroups.find(sameMembers);
      if (existing) {
        finalGroupId = existing.id;
      } else {
        const groupsBefore = new Set(useFloorStore.getState().tableGroups.map((g) => g.id));
        const labels = tables.filter((t) => selectedTables.includes(t.id)).map((t) => t.label).join('+');
        finalGroupId = await mergeTables(selectedTables, labels);
        if (!finalGroupId) {
          toast.error('No se pudo unir las mesas. Revisa la conexión y vuelve a guardar.');
          return;
        }
        // Solo se deshace al fallar si la creó este intento.
        if (!groupsBefore.has(finalGroupId)) createdGroupId = finalGroupId;
      }
    } else if (sendTables && selectedTables.length === 1) {
      finalTableId = selectedTables[0];
    }

    const firstTable = tables.find((t) => selectedTables.includes(t.id));
    const targetRoomId = firstTable?.room_id || useReservationStore.getState().selectedRoomId || undefined;

    if (editingReservation) {
      // custom_message no es columna de reservations: solo viaja en el correo.
      const { custom_message: _customMessage, ...fields } = data;
      // Primero la reserva; la unión antigua solo se deshace si el cambio se guardó.
      // Así un fallo no deja la reserva apuntando a un grupo deshecho.
      const saved = await updateReservation(editingReservation.id, {
        ...fields,
        time: toHHMM(fields.time),
        guest_phone: data.guest_phone || undefined,
        guest_email: data.guest_email || undefined,
        ...tableFieldsForUpdate({ touched: sendTables, tableId: finalTableId, groupId: finalGroupId, roomId: targetRoomId }),
        waiter_id: data.waiter_id || null,
        send_email: data.send_email,
        is_prepayment: data.is_prepayment,
        prepayment_amount: data.prepayment_amount,
        prepayment_reason: data.prepayment_reason,
        payment_method: data.payment_method,
        bizum_phone: data.bizum_phone,
        bizum_name: data.bizum_name,
      });

      if (!saved) {
        // Deshacer la unión creada para este intento; la reserva conserva la suya.
        if (createdGroupId) await splitGroup(createdGroupId);
        return;
      }

      if (sendTables && editingReservation.group_id && editingReservation.group_id !== finalGroupId) {
        // El servidor la mantiene si otra reserva viva la usa.
        await splitGroup(editingReservation.group_id);
      }

      if ((data.send_email || data.is_prepayment) && data.guest_email) {
        const updatedRes = useReservationStore.getState().reservations.find((r) => r.id === editingReservation.id);
        if (updatedRes) {
          const roomName = rooms.find((r) => r.id === updatedRes.room_id)?.name || 'Principal';
          if (updatedRes.is_prepayment && updatedRes.payment_status === 'pending') {
            const origin = typeof window !== 'undefined' && !window.location.origin.includes('localhost') ? window.location.origin : 'https://mesa-manager.vercel.app';
            await sendPaymentRequestEmail(updatedRes, `${origin}/payment/${updatedRes.id}`, data.custom_message);
          } else {
            await sendReservationConfirmationEmail(updatedRes, roomName, data.custom_message);
          }
        }
      }
      handleClose();
    } else {
      const supabase = createClient();
      // Sin red, getUser y la lectura del perfil fallan: avisar en vez de no hacer nada.
      let userId: string;
      let tenantId: string;
      try {
        const { data: userData, error: userError } = await supabase.auth.getUser();
        if (!userData.user) {
          toast.error(userError && isTransient({ message: userError.message }, (userError as { status?: number }).status ?? 0)
            ? OFFLINE_MESSAGE
            : 'Tu sesión ha caducado. Vuelve a iniciar sesión para guardar la reserva.');
          return;
        }
        const { data: profile, error: profileError, status } = await supabase
          .from('user_profiles').select('tenant_id').eq('id', userData.user.id).single();
        if (!profile) {
          toast.error(profileError && isTransient(profileError, status) ? OFFLINE_MESSAGE : 'No se ha podido cargar tu restaurante. Recarga la página.');
          return;
        }
        userId = userData.user.id;
        tenantId = profile.tenant_id;
      } catch {
        toast.error(OFFLINE_MESSAGE);
        return;
      }

      const sanitized: any = {
        guest_name: data.guest_name, guest_phone: data.guest_phone || null,
        guest_email: data.guest_email || null, party_size: data.party_size,
        date: data.date, time: toHHMM(data.time), duration_minutes: data.duration_minutes ?? 90,
        notes: data.notes || null, status: data.is_prepayment ? 'pending' : 'confirmed',
        table_id: finalTableId || null, group_id: finalGroupId || null,
        shift_id: data.shift_id || null, room_id: targetRoomId || null,
        tenant_id: tenantId, send_email: data.send_email,
        is_prepayment: data.is_prepayment, prepayment_amount: data.prepayment_amount || 0,
        prepayment_reason: data.prepayment_reason || null,
        payment_status: data.is_prepayment ? 'pending' : 'no_payment_required',
      };
      if (data.is_prepayment) {
        sanitized.payment_method = data.payment_method;
        sanitized.bizum_phone = data.bizum_phone || null;
        sanitized.bizum_name = data.bizum_name || null;
      }
      if (data.waiter_id) sanitized.waiter_id = data.waiter_id;

      const { tenant_id: _tenantId, ...rpcPayload } = sanitized;

      // Clave estable hasta que el servidor confirme: un reintento tras perder la
      // respuesta (o tras recargar la página) no crea una segunda reserva.
      const slot = intentSlot(tenantId, userId, 'web-modal');
      const { intent, resumed } = claimIntent(localStorage, slot, rpcPayload);
      const outcome = await createReservationWithRetry(
        {
          rpc: async (body) => {
            const r = await supabase.rpc('ui_create_reservation', { p_data: body });
            return { data: r.data, error: r.error, status: r.status };
          },
          findExisting: async (body, since) => {
            const sinceMs = new Date(since).getTime() - 10 * 60_000; // margen de reloj
            const { data: rows, error: findError } = await supabase
              .from('reservations')
              .select('*')
              .eq('date', body.date)
              .eq('guest_name', body.guest_name.trim())
              .eq('party_size', body.party_size)
              .gte('created_at', new Date(sinceMs).toISOString());
            if (findError) throw findError;
            return (rows ?? []) as ReservationRow[];
          },
        },
        rpcPayload as ReservationRequestPayload,
        {
          requestId: intent.id,
          startedAt: intent.startedAt,
          previousBody: resumed ? (intent.body as ReservationRequestPayload) : undefined,
        },
      );

      if (outcome.kind === 'conflict' && outcome.reason === 'key_reused') {
        // 409: la clave ya creó una reserva con los datos anteriores.
        await useReservationStore.getState().fetchReservations();
        if (window.confirm('Ya existe una reserva creada con los datos anteriores de este alta. Revísala en la agenda.\n\n¿Descartar este reintento para empezar un alta nueva? No se enviará nada ahora.')) {
          releaseIntent(localStorage, slot, intent.id);
        }
        return;
      }
      if (outcome.kind === 'conflict') {
        releaseIntent(localStorage, slot, intent.id);
        toast.error('La mesa ya fue reservada por otro empleado en ese intervalo. Elige otra mesa o un horario diferente.');
        return;
      }
      if (outcome.kind === 'failed') {
        if (outcome.unverified) {
          // La clave se conserva: el siguiente Guardar vuelve a comprobar antes de enviar.
          toast.error('No se ha podido comprobar si la reserva se guardó y no se ha vuelto a enviar para no duplicarla. Revisa la agenda cuando vuelva la conexión o pulsa Guardar de nuevo.');
        } else if (outcome.retryable) {
          toast.error('Sin conexión: no se ha podido confirmar el alta. Pulsa Guardar de nuevo; no se duplicará.');
        } else {
          releaseIntent(localStorage, slot, intent.id);
          toast.error('Error al guardar la reserva: ' + outcome.message);
        }
        return;
      }

      // Confirmada: liberar la clave antes de enviar avisos para no repetirlos.
      releaseIntent(localStorage, slot, intent.id);
      const rpcData = outcome.row;
      if (outcome.reconciled) toast.info('La reserva ya se había guardado; no se ha duplicado.');

      await useReservationStore.getState().fetchReservations();

      const insertedData: any = rpcData;
      if ((data.send_email || data.is_prepayment) && data.guest_email) {
        const roomName = rooms.find((r) => r.id === insertedData.room_id)?.name || 'Principal';
        if (data.is_prepayment) {
          const origin = typeof window !== 'undefined' && !window.location.origin.includes('localhost') ? window.location.origin : 'https://mesa-manager.vercel.app';
          await sendPaymentRequestEmail(insertedData, `${origin}/payment/${insertedData.id}`, data.custom_message);
        } else {
          await sendReservationConfirmationEmail(insertedData, roomName, data.custom_message);
        }
      }

      if (data.is_prepayment) {
        setCreatedPrepaymentRes(insertedData);
      } else {
        handleClose();
      }
    }
  };

  /* ── Map picker — plano visual a escala ─────────── */
  const renderMapPicker = () => {
    const roomTables = tables.filter((t) => t.is_active && t.room_id === activeRoomId);

    // Dimensiones de mesa según capacidad (misma lógica que FloorCanvas)
    const getDim = (cap: number) => {
      if (cap <= 2) return { w: 72, h: 72 };
      if (cap <= 4) return { w: 90, h: 90 };
      if (cap <= 6) return { w: 120, h: 80 };
      return { w: 150, h: 90 };
    };

    // Calcular bounding box del conjunto de mesas
    const CONTAINER_W = 390;
    const CONTAINER_H = 300;
    const PAD = 16;

    let scale = 1;
    let offsetX = 0;
    let offsetY = 0;

    if (roomTables.length > 0) {
      const minX = Math.min(...roomTables.map((t) => t.position_x));
      const minY = Math.min(...roomTables.map((t) => t.position_y));
      const maxX = Math.max(...roomTables.map((t) => { const { w } = getDim(t.capacity ?? t.table_type?.capacity ?? 4); return t.position_x + w; }));
      const maxY = Math.max(...roomTables.map((t) => { const { h } = getDim(t.capacity ?? t.table_type?.capacity ?? 4); return t.position_y + h; }));
      const contentW = maxX - minX;
      const contentH = maxY - minY;
      scale = Math.min((CONTAINER_W - PAD * 2) / contentW, (CONTAINER_H - PAD * 2) / contentH, 1);
      offsetX = PAD - minX * scale;
      offsetY = PAD - minY * scale;
    }

    // Contorno de grupo seleccionado
    const selTs = roomTables.filter((t) => selectedTables.includes(t.id));
    let groupOverlay: React.ReactNode = null;
    if (selTs.length >= 2) {
      const pad = 10;
      const gMinX = Math.min(...selTs.map((t) => t.position_x)) * scale + offsetX - pad;
      const gMinY = Math.min(...selTs.map((t) => t.position_y)) * scale + offsetY - pad;
      const gMaxX = Math.max(...selTs.map((t) => { const { w } = getDim(t.capacity ?? t.table_type?.capacity ?? 4); return t.position_x + w; })) * scale + offsetX + pad;
      const gMaxY = Math.max(...selTs.map((t) => { const { h } = getDim(t.capacity ?? t.table_type?.capacity ?? 4); return t.position_y + h; })) * scale + offsetY + pad;
      const totalCap = selTs.reduce((s, t) => s + (t.capacity ?? t.table_type?.capacity ?? 4), 0);
      const groupLabel = selTs.map((t) => t.label).join(' + ') + ' · ' + totalCap + ' plazas';
      groupOverlay = (
        <div
          style={{
            position: 'absolute',
            left: gMinX, top: gMinY,
            width: gMaxX - gMinX, height: gMaxY - gMinY,
            border: '2.5px dashed #15803d',
            borderRadius: 12,
            pointerEvents: 'none',
            zIndex: 10,
          }}
        >
          <span style={{
            position: 'absolute', top: -11, left: '50%',
            transform: 'translateX(-50%)',
            background: '#15803d', color: 'white',
            fontSize: 9, fontWeight: 900,
            padding: '1px 8px', borderRadius: 20, whiteSpace: 'nowrap',
          }}>{groupLabel}</span>
        </div>
      );
    }

    return (
      <div className="border-2 border-stone-200 rounded-2xl overflow-hidden bg-stone-50">
        {/* Room tabs */}
        <div className="flex gap-1.5 p-2 border-b border-stone-200 overflow-x-auto">
          {rooms.map((r) => (
            <button
              key={r.id}
              type="button"
              onClick={() => handleRoomChange(r.id)}
              className={cn(
                'px-3 py-1.5 rounded-xl text-xs font-black whitespace-nowrap transition-all cursor-pointer shrink-0 border-2',
                activeRoomId === r.id
                  ? 'bg-green-800 border-green-800 text-white'
                  : 'bg-white border-stone-200 text-slate-600 hover:bg-stone-100'
              )}
            >
              {r.name}
            </button>
          ))}
        </div>

        {/* Plano visual a escala */}
        <div
          className="relative bg-white overflow-hidden"
          style={{ width: '100%', height: CONTAINER_H }}
        >
          {roomTables.length === 0 && (
            <p className="absolute inset-0 flex items-center justify-center text-slate-400 text-xs font-bold">
              {floorStatus === 'loading' ? 'Cargando mesas…' : floorStatus === 'error' ? 'No se han podido cargar las mesas' : 'Sin mesas en este salón'}
            </p>
          )}
          {groupOverlay}
          {roomTables.map((table) => {
            const isSelected = selectedTables.includes(table.id);
            const isOccupied = isTableReservedAtSlot(table.id);
            const cap = table.capacity ?? table.table_type?.capacity ?? 4;
            const { w, h } = getDim(cap);
            const shape = table.table_type?.shape;
            const isCircle = shape === 'circle' || shape === 'oval';
            const left = table.position_x * scale + offsetX;
            const top  = table.position_y * scale + offsetY;
            const tw   = w * scale;
            const th   = h * scale;
            return (
              <button
                key={table.id}
                type="button"
                title={`Mesa ${table.label} · ${cap}p`}
                onClick={() => {
                  if (isOccupied) {
                    toast.warning(`Mesa ${table.label} ya reservada en este intervalo.`);
                    return;
                  }
                  toggleMapTable(table.id);
                }}
                style={{
                  position: 'absolute',
                  left, top, width: tw, height: th,
                  borderRadius: isCircle ? '50%' : 10 * scale,
                  transform: table.rotation ? `rotate(${table.rotation}deg)` : undefined,
                  transition: 'background 0.15s, border-color 0.15s',
                  cursor: isOccupied ? 'not-allowed' : 'pointer',
                  zIndex: 5,
                  display: 'flex',
                  flexDirection: 'column',
                  alignItems: 'center',
                  justifyContent: 'center',
                  gap: 1,
                  border: isSelected ? '2.5px solid #15803d' : isOccupied ? '2px solid #fca5a5' : '2px solid #d1d5db',
                  background: isSelected ? '#15803d' : isOccupied ? '#fff1f2' : '#ffffff',
                  color: isSelected ? '#ffffff' : isOccupied ? '#ef4444' : '#374151',
                  boxShadow: isSelected ? '0 2px 8px rgba(21,128,61,0.25)' : '0 1px 3px rgba(0,0,0,0.08)',
                }}
              >
                <span style={{ fontSize: Math.max(9, 13 * scale), fontWeight: 900, lineHeight: 1 }}>{table.label}</span>
                <span style={{ fontSize: Math.max(7, 9 * scale), fontWeight: 700, opacity: 0.8, lineHeight: 1 }}>{cap}p</span>
              </button>
            );
          })}
        </div>

        {/* Resumen selección */}
        {selectedTables.length > 0 && (
          <div className="px-3 py-2 border-t border-stone-200">
            <div className="flex items-center justify-between bg-green-50 border border-green-200 rounded-xl px-3 py-2">
              <span className="text-green-900 text-xs font-black">{getSelectionLabel()} · {getCapacityLabel()}</span>
              <button
                type="button"
                onClick={() => chooseTables([])}
                className="text-xs text-green-700 hover:text-green-900 font-extrabold cursor-pointer"
              >
                Limpiar
              </button>
            </div>
          </div>
        )}

        {/* Leyenda */}
        <div className="flex gap-3 px-3 pb-2 pt-1">
          <span className="flex items-center gap-1 text-[9px] font-bold text-slate-400">
            <span className="w-3 h-3 rounded-sm bg-green-800 inline-block" /> Seleccionada
          </span>
          <span className="flex items-center gap-1 text-[9px] font-bold text-slate-400">
            <span className="w-3 h-3 rounded-sm bg-red-50 border border-red-300 inline-block" /> Ocupada
          </span>
          <span className="flex items-center gap-1 text-[9px] font-bold text-slate-400">
            <span className="w-3 h-3 rounded-sm bg-white border border-gray-300 inline-block" /> Libre
          </span>
        </div>
      </div>
    );
  };

  /* ── Prepayment success screen ───────────────────── */
  const renderSuccessContent = () => {
    if (!createdPrepaymentRes) return null;
    const isBizum = createdPrepaymentRes.payment_method === 'bizum';
    return (
      <div className="p-6 text-center space-y-5 overflow-y-auto flex-1">
        <div className="w-16 h-16 bg-green-100 rounded-full flex items-center justify-center mx-auto text-green-700 shadow-inner">
          <CheckCircle size={32} />
        </div>
        <div>
          <h3 className="text-slate-900 font-black text-xl">¡Reserva Registrada!</h3>
          <p className="text-slate-500 text-xs font-bold mt-1">
            Pendiente de pago ({isBizum ? 'Bizum' : 'Tarjeta'})
          </p>
        </div>
        <div className="bg-stone-50 border-2 border-stone-200 rounded-2xl p-4 text-left space-y-3 text-xs font-bold text-slate-700">
          <div className="flex justify-between border-b border-stone-200 pb-2">
            <span className="text-slate-500">CLIENTE</span>
            <span className="text-slate-900 font-black">{createdPrepaymentRes.guest_name}</span>
          </div>
          <div className="flex justify-between border-b border-stone-200 pb-2">
            <span className="text-slate-500">FECHA Y HORA</span>
            <span className="text-slate-900 font-black">{createdPrepaymentRes.date} · {createdPrepaymentRes.time.slice(0, 5)}</span>
          </div>
          <div className="flex justify-between">
            <span className="text-slate-500">IMPORTE</span>
            <span className="text-green-700 font-black text-sm">{createdPrepaymentRes.prepayment_amount} €</span>
          </div>
        </div>
        <button
          type="button"
          onClick={handleClose}
          className="w-full py-3.5 bg-green-800 hover:bg-green-700 text-white font-black rounded-2xl transition-all text-sm shadow-md cursor-pointer"
        >
          Volver al panel
        </button>
      </div>
    );
  };

  /* ── Render ──────────────────────────────────────── */
  if (!isModalOpen) return null;

  const timeSlots = getTimeSlots();
  const { singles, groups: suggestedGroups } = getSuggestions();
  const hasSuggestions = singles.length > 0 || suggestedGroups.length > 0;

  const isSelectedSingle = selectedTables.length === 1;
  const isSelectedGroup  = selectedTables.length > 1;
  const selectedSingleId = isSelectedSingle ? selectedTables[0] : null;
  const selectedGroupMembers = isSelectedGroup ? selectedTables : [];

  const panelCls = isMobile
    ? 'fixed inset-0 z-[10001] flex flex-col bg-stone-50'
    : 'fixed top-0 right-0 h-screen z-[10001] flex flex-col bg-stone-50 shadow-[-8px_0_32px_rgba(0,0,0,0.12)] border-l-2 border-stone-200 w-[440px]';

  const inputCls = (hasError: boolean) =>
    cn(
      'w-full px-4 py-3 rounded-2xl bg-white border-2 text-slate-900 text-sm placeholder:text-slate-400 focus:outline-none transition-all font-bold',
      hasError
        ? 'border-red-500 focus:ring-4 focus:ring-red-100'
        : 'border-stone-300 focus:ring-4 focus:ring-green-100 focus:border-green-700 hover:border-stone-400'
    );

  return (
    <AnimatePresence>
      {isModalOpen && (
        <>
          {/* Backdrop — solo en móvil */}
          {isMobile && (
            <motion.div
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0 }}
              className="fixed inset-0 bg-black/50 backdrop-blur-sm z-[10000]"
              onClick={handleClose}
            />
          )}

          {/* Panel */}
          <motion.div
            initial={isMobile ? { opacity: 0, y: 40 } : { opacity: 0, x: 60 }}
            animate={isMobile ? { opacity: 1, y: 0 }  : { opacity: 1, x: 0 }}
            exit={isMobile  ? { opacity: 0, y: 40 }  : { opacity: 0, x: 60 }}
            transition={{ type: 'spring', stiffness: 380, damping: 32 }}
            className={panelCls}
          >
            {/* ── Header ── */}
            <div className="flex items-center justify-between px-5 py-4 border-b-2 border-stone-200 shrink-0">
              <div>
                <h2 className="text-slate-900 font-black text-lg tracking-tight" style={{ fontFamily: 'var(--font-title)' }}>
                  {editingReservation ? 'Editar reserva' : 'Nueva reserva'}
                </h2>
                <p className="text-slate-500 text-xs font-bold mt-0.5 capitalize">{dateLabel}</p>
              </div>
              <button
                type="button"
                onClick={handleClose}
                className="w-9 h-9 rounded-xl bg-stone-100 border-2 border-stone-200 flex items-center justify-center text-slate-600 hover:text-slate-900 hover:bg-stone-200 transition-colors cursor-pointer"
              >
                <X size={18} />
              </button>
            </div>

            {/* ── Body ── */}
            {createdPrepaymentRes ? renderSuccessContent() : (
              <form onSubmit={handleSubmit(onSubmit)} className="flex flex-col flex-1 min-h-0">
                <div className="flex-1 overflow-y-auto px-5 py-4 space-y-5">

                  {/* 1. Fecha + Personas + Hora + Zona */}
                  <div className="space-y-3">
                    {/* Fecha */}
                    <div>
                      <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Fecha</label>
                      <input
                        {...register('date', { required: 'Selecciona una fecha' })}
                        type="date"
                        className={inputCls(!!errors.date)}
                      />
                      {errors.date && <p className="text-red-600 text-xs font-black mt-1">{errors.date.message}</p>}
                    </div>

                    {/* Personas · Hora · Zona en fila */}
                    <div className="grid grid-cols-3 gap-2.5">
                      {/* Pax stepper */}
                      <div>
                        <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Personas</label>
                        <div className="flex items-center bg-white border-2 border-stone-300 rounded-2xl overflow-hidden">
                          <button
                            type="button"
                            onClick={() => setValue('party_size', Math.max(1, watchPartySize - 1))}
                            className="w-10 flex items-center justify-center text-slate-600 hover:text-slate-900 hover:bg-stone-50 transition-colors cursor-pointer text-lg font-black"
                          >
                            −
                          </button>
                          <span className="flex-1 text-center text-slate-900 font-black text-sm">{watchPartySize}</span>
                          <button
                            type="button"
                            onClick={() => setValue('party_size', Math.min(100, watchPartySize + 1))}
                            className="w-10 flex items-center justify-center text-slate-600 hover:text-slate-900 hover:bg-stone-50 transition-colors cursor-pointer text-lg font-black"
                          >
                            +
                          </button>
                        </div>
                      </div>

                      {/* Hora */}
                      <div>
                        <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Hora</label>
                        {timeSlots.length > 0 ? (
                          <select
                            {...register('time', { required: 'Selecciona hora' })}
                            className={cn(inputCls(!!errors.time), 'py-2.5')}
                          >
                            <option value="">Hora...</option>
                            {timeSlots.map((t) => (
                              <option key={t} value={t}>{t}</option>
                            ))}
                          </select>
                        ) : (
                          <input
                            {...register('time', { required: 'Selecciona hora' })}
                            type="time"
                            className={cn(inputCls(!!errors.time), 'py-2.5')}
                          />
                        )}
                      </div>

                      {/* Zona */}
                      <div>
                        <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Zona</label>
                        <select
                          value={activeRoomId}
                          onChange={(e) => handleRoomChange(e.target.value)}
                          className={cn(inputCls(false), 'py-2.5')}
                        >
                          {rooms.map((r) => (
                            <option key={r.id} value={r.id}>{r.name}</option>
                          ))}
                        </select>
                      </div>
                    </div>
                  </div>

                  {/* 2. Mesas disponibles */}
                  <div className="space-y-2">
                    <div className="flex items-center justify-between">
                      <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider">Mesas disponibles</label>
                      <button
                        type="button"
                        onClick={() => setShowMapPicker((v) => !v)}
                        className="flex items-center gap-1 text-[10px] font-black text-green-700 hover:text-green-900 cursor-pointer"
                      >
                        <Map size={11} />
                        {showMapPicker ? 'Ocultar plano' : 'Elegir en el plano'}
                      </button>
                    </div>

                    {showMapPicker && (
                      <motion.div
                        initial={{ opacity: 0, height: 0 }}
                        animate={{ opacity: 1, height: 'auto' }}
                        exit={{ opacity: 0, height: 0 }}
                      >
                        {renderMapPicker()}
                      </motion.div>
                    )}

                    {!showMapPicker && (
                      <div className="space-y-2">
                        {floorStatus === 'loading' && tables.length === 0 && (
                          <p className="text-xs text-slate-400 font-bold text-center py-3">Cargando mesas…</p>
                        )}
                        {floorStatus === 'error' && tables.length === 0 && (
                          <div className="p-3 bg-red-50 border-2 border-red-200 rounded-2xl text-xs text-red-800 font-bold text-center">
                            No se han podido cargar las mesas. Cierra y vuelve a abrir la reserva.
                          </div>
                        )}
                        {!hasSuggestions && watchDate && watchTime && !(floorStatus !== 'ready' && tables.length === 0) && (
                          <div className="p-3 bg-amber-50 border-2 border-amber-200 rounded-2xl text-xs text-amber-800 font-bold text-center">
                            Sin mesas disponibles para {watchPartySize} personas a las {watchTime}.<br />
                            <span className="text-amber-700">Prueba otra hora o zona.</span>
                          </div>
                        )}
                        {!watchDate || !watchTime ? (
                          <p className="text-xs text-slate-400 font-bold text-center py-3">
                            Elige fecha y hora para ver disponibilidad
                          </p>
                        ) : null}

                        {/* Mesas individuales */}
                        {singles.map((table, idx) => {
                          const cap = table.capacity ?? table.table_type?.capacity ?? 4;
                          const roomName = rooms.find((r) => r.id === table.room_id)?.name ?? '';
                          const isSelected = isSelectedSingle && selectedSingleId === table.id;
                          const isBest = idx === 0;
                          return (
                            <button
                              key={table.id}
                              type="button"
                              onClick={() => selectSingleTable(table.id)}
                              className={cn(
                                'w-full text-left p-3.5 rounded-2xl border-2 transition-all cursor-pointer flex items-center gap-3',
                                isSelected
                                  ? 'bg-green-50 border-green-700 shadow-sm'
                                  : 'bg-white border-stone-200 hover:border-stone-300 hover:bg-stone-50'
                              )}
                            >
                              {/* Radio indicator */}
                              <div className={cn(
                                'w-5 h-5 rounded-full border-2 flex items-center justify-center shrink-0',
                                isSelected ? 'border-green-700 bg-green-700' : 'border-stone-300'
                              )}>
                                {isSelected && <div className="w-2 h-2 rounded-full bg-white" />}
                              </div>

                              <div className="flex-1 min-w-0">
                                <div className="flex items-center gap-2">
                                  <span className="font-black text-sm text-slate-900">
                                    {roomName} · Mesa {table.label}
                                  </span>
                                  {isBest && (
                                    <span className="text-[9px] font-black px-2 py-0.5 rounded-full bg-green-100 text-green-800 uppercase tracking-wide">
                                      Recomendada
                                    </span>
                                  )}
                                </div>
                                <span className="text-xs text-slate-500 font-bold">{cap} plazas</span>
                              </div>
                            </button>
                          );
                        })}

                        {/* Grupos de mesas */}
                        {suggestedGroups.map((group) => {
                          const members = tables.filter((t) => group.member_table_ids.includes(t.id));
                          const totalCap = members.reduce((s, t) => s + (t.capacity ?? t.table_type?.capacity ?? 4), 0);
                          const labels = members.map((t) => t.label).join(' y ');
                          const roomName = rooms.find((r) => r.id === members[0]?.room_id)?.name ?? '';
                          const isSelected = isSelectedGroup && group.member_table_ids.every((id) => selectedGroupMembers.includes(id)) && selectedGroupMembers.length === group.member_table_ids.length;
                          return (
                            <button
                              key={group.id}
                              type="button"
                              onClick={() => selectGroup(group.id)}
                              className={cn(
                                'w-full text-left p-3.5 rounded-2xl border-2 transition-all cursor-pointer flex items-center gap-3',
                                isSelected
                                  ? 'bg-green-50 border-green-700 shadow-sm'
                                  : 'bg-white border-stone-200 hover:border-stone-300 hover:bg-stone-50'
                              )}
                            >
                              <div className={cn(
                                'w-5 h-5 rounded-full border-2 flex items-center justify-center shrink-0',
                                isSelected ? 'border-green-700 bg-green-700' : 'border-stone-300'
                              )}>
                                {isSelected && <div className="w-2 h-2 rounded-full bg-white" />}
                              </div>
                              <div className="flex-1 min-w-0">
                                <div className="flex items-center gap-2 flex-wrap">
                                  <span className="font-black text-sm text-slate-900">
                                    {roomName} · Mesas {labels}
                                  </span>
                                  <span className="text-[9px] font-black px-2 py-0.5 rounded-full bg-blue-100 text-blue-800 uppercase tracking-wide">
                                    Mesas unidas
                                  </span>
                                </div>
                                <span className="text-xs text-slate-500 font-bold">{totalCap} plazas · Mesas unidas</span>
                              </div>
                            </button>
                          );
                        })}

                        {/* Sin selección - abrir plano */}
                        <button
                          type="button"
                          onClick={() => setShowMapPicker(true)}
                          className={cn(
                            'w-full text-left p-3.5 rounded-2xl border-2 transition-all cursor-pointer flex items-center gap-3',
                            selectedTables.length === 0 && !hasSuggestions
                              ? 'bg-green-50 border-green-700'
                              : 'bg-white border-stone-200 hover:border-stone-300 hover:bg-stone-50'
                          )}
                        >
                          <div className={cn(
                            'w-5 h-5 rounded-full border-2 flex items-center justify-center shrink-0',
                            selectedTables.length === 0 && !hasSuggestions ? 'border-green-700 bg-green-700' : 'border-stone-300'
                          )}>
                            {selectedTables.length === 0 && !hasSuggestions && <div className="w-2 h-2 rounded-full bg-white" />}
                          </div>
                          <div className="flex-1 min-w-0">
                            <div className="flex items-center gap-1.5">
                              <Map size={14} className="text-slate-500 shrink-0" />
                              <span className="font-black text-sm text-slate-700">Elegir mesas en el plano</span>
                            </div>
                            <span className="text-xs text-slate-400 font-bold">Selección manual</span>
                          </div>
                        </button>
                      </div>
                    )}
                  </div>

                  {/* 3. Nombre */}
                  <div>
                    <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Nombre del cliente</label>
                    <input
                      {...register('guest_name', { required: 'Obligatorio', minLength: { value: 2, message: 'Mínimo 2 letras' } })}
                      placeholder="Ej. Carmen García"
                      className={inputCls(!!errors.guest_name)}
                    />
                    {errors.guest_name && <p className="text-red-600 text-xs font-black mt-1">{errors.guest_name.message}</p>}
                  </div>

                  {/* 4. Duración y turno (compacto) */}
                  <div className="grid grid-cols-2 gap-2.5">
                    <div>
                      <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Duración</label>
                      <select {...register('duration_minutes', { valueAsNumber: true })} className={cn(inputCls(false), 'py-2.5')}>
                        {[60, 90, 120, 150, 180].map((m) => (
                          <option key={m} value={m}>{m} min</option>
                        ))}
                      </select>
                    </div>
                    {shifts.length > 0 && (
                      <div>
                        <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Turno</label>
                        <select {...register('shift_id')} className={cn(inputCls(false), 'py-2.5')}>
                          <option value="">Cualquier turno</option>
                          {shifts.map((s) => (
                            <option key={s.id} value={s.id}>{s.name}</option>
                          ))}
                        </select>
                      </div>
                    )}
                  </div>

                  {/* 5. Teléfono y notas (desplegable) */}
                  <div className="border-2 border-stone-200 rounded-2xl overflow-hidden">
                    <button
                      type="button"
                      onClick={() => setShowContactDetails((v) => !v)}
                      className="w-full flex items-center justify-between px-4 py-3 bg-white hover:bg-stone-50 transition-colors cursor-pointer"
                    >
                      <div className="flex items-center gap-2 text-slate-700 text-sm font-black">
                        <Phone size={15} />
                        <span>Teléfono y notas</span>
                      </div>
                      {showContactDetails ? <ChevronUp size={16} className="text-slate-400" /> : <ChevronDown size={16} className="text-slate-400" />}
                    </button>
                    <AnimatePresence>
                      {showContactDetails && (
                        <motion.div
                          initial={{ height: 0, opacity: 0 }}
                          animate={{ height: 'auto', opacity: 1 }}
                          exit={{ height: 0, opacity: 0 }}
                          className="border-t-2 border-stone-200 px-4 py-4 space-y-3 bg-stone-50"
                        >
                          <div className="grid grid-cols-2 gap-2.5">
                            <div>
                              <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Teléfono</label>
                              <input {...register('guest_phone')} placeholder="+34 600 000 000" className={inputCls(false)} />
                            </div>
                            <div>
                              <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">
                                {watchIsPrepayment ? 'Email (obligatorio)' : 'Email (opcional)'}
                              </label>
                              <input
                                {...register('guest_email', {
                                  required: watchIsPrepayment ? 'Obligatorio para pre-pago' : false,
                                  pattern: { value: /^[^@]+@[^@]+\.[^@]+$/, message: 'Formato incorrecto' },
                                })}
                                type="email"
                                placeholder="email@ejemplo.es"
                                className={inputCls(!!errors.guest_email)}
                              />
                              {errors.guest_email && <p className="text-red-600 text-[10px] font-black mt-0.5">{errors.guest_email.message}</p>}
                            </div>
                          </div>
                          <div>
                            <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Notas</label>
                            <textarea
                              {...register('notes')}
                              placeholder="Alergias, trona, mesa con vista..."
                              rows={2}
                              className={cn(inputCls(false), 'resize-none')}
                            />
                          </div>
                          {waiters.length > 0 && (
                            <div>
                              <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Camarero</label>
                              <select {...register('waiter_id')} className={cn(inputCls(false), 'py-2.5')}>
                                <option value="">Sin asignar</option>
                                {waiters.map((w) => (
                                  <option key={w.id} value={w.id}>{w.name}</option>
                                ))}
                              </select>
                            </div>
                          )}
                        </motion.div>
                      )}
                    </AnimatePresence>
                  </div>

                  {/* 6. Email / Pre-pago avanzado (desplegable) */}
                  <div className="border-2 border-stone-200 rounded-2xl overflow-hidden">
                    <button
                      type="button"
                      onClick={() => setShowAdvanced((v) => !v)}
                      className="w-full flex items-center justify-between px-4 py-3 bg-white hover:bg-stone-50 transition-colors cursor-pointer"
                    >
                      <div className="flex items-center gap-2 text-slate-700 text-sm font-black">
                        <Mail size={15} />
                        <span>Correo y pre-pago</span>
                      </div>
                      {showAdvanced ? <ChevronUp size={16} className="text-slate-400" /> : <ChevronDown size={16} className="text-slate-400" />}
                    </button>
                    <AnimatePresence>
                      {showAdvanced && (
                        <motion.div
                          initial={{ height: 0, opacity: 0 }}
                          animate={{ height: 'auto', opacity: 1 }}
                          exit={{ height: 0, opacity: 0 }}
                          className="border-t-2 border-stone-200 px-4 py-4 space-y-3 bg-stone-50"
                        >
                          <div className="flex flex-col gap-2.5">
                            <label className="flex items-center gap-2 text-xs font-black text-slate-700 cursor-pointer select-none">
                              <input type="checkbox" {...register('send_email')} className="w-4 h-4 rounded text-green-700 border-stone-300 cursor-pointer" />
                              <span>📧 Enviar correo de confirmación</span>
                            </label>
                            <label className="flex items-center gap-2 text-xs font-black text-slate-700 cursor-pointer select-none">
                              <input type="checkbox" {...register('is_prepayment')} className="w-4 h-4 rounded text-green-700 border-stone-300 cursor-pointer" />
                              <span>💳 Solicitar pre-pago</span>
                            </label>
                          </div>

                          {(watchSendEmail || watchIsPrepayment) && (
                            <div>
                              <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Mensaje del correo</label>
                              <textarea
                                {...register('custom_message')}
                                onChange={(e) => { register('custom_message').onChange(e); setIsMessageManuallyEdited(true); }}
                                rows={3}
                                className={cn(inputCls(false), 'resize-none text-xs')}
                              />
                              <div className="flex justify-between items-center px-1 mt-1">
                                <span className="text-[10px] text-slate-400 font-bold">
                                  {isMessageManuallyEdited ? '✍️ Modificado' : '🤖 Automático'}
                                </span>
                                {isMessageManuallyEdited && (
                                  <button type="button" onClick={() => setIsMessageManuallyEdited(false)} className="text-[10px] text-green-700 font-black cursor-pointer">
                                    Restablecer
                                  </button>
                                )}
                              </div>
                            </div>
                          )}

                          {watchIsPrepayment && (
                            <div className="space-y-3 border-t border-stone-200 pt-3">
                              <div className="p-3 bg-amber-50 border border-amber-200 rounded-xl text-[10px] text-amber-800 font-bold flex gap-2">
                                <AlertTriangle size={14} className="shrink-0 mt-0.5 text-amber-600" />
                                <span>El correo es obligatorio para pre-pago. La reserva queda pendiente hasta confirmar el pago.</span>
                              </div>
                              <select {...register('payment_method')} className={cn(inputCls(false), 'py-2.5')}>
                                <option value="online">💳 Stripe · Tarjeta y Bizum si está disponible</option>
                                <option value="bizum">📲 Bizum manual</option>
                              </select>
                              <div className="grid grid-cols-2 gap-2.5">
                                <div>
                                  <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Importe (€)</label>
                                  <input type="number" step="0.01" min="0.01" {...register('prepayment_amount', { required: watchIsPrepayment, min: 0.01, valueAsNumber: true })} className={inputCls(!!errors.prepayment_amount)} />
                                </div>
                                <div>
                                  <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Motivo</label>
                                  <input type="text" placeholder="Ej. Mesa grande" {...register('prepayment_reason', { required: watchIsPrepayment })} className={inputCls(!!errors.prepayment_reason)} />
                                </div>
                              </div>
                              {watchPaymentMethod === 'bizum' && (
                                <div className="grid grid-cols-2 gap-2.5">
                                  <div>
                                    <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Tel. Bizum</label>
                                    <input type="text" {...register('bizum_phone', { required: watchPaymentMethod === 'bizum' })} className={inputCls(!!errors.bizum_phone)} />
                                  </div>
                                  <div>
                                    <label className="text-[10px] font-black text-slate-500 uppercase tracking-wider block mb-1">Beneficiario</label>
                                    <input type="text" {...register('bizum_name', { required: watchPaymentMethod === 'bizum' })} className={inputCls(!!errors.bizum_name)} />
                                  </div>
                                </div>
                              )}
                            </div>
                          )}
                        </motion.div>
                      )}
                    </AnimatePresence>
                  </div>

                  {isClosedDaySelected && (
                    <div className="p-3 bg-red-50 border-2 border-red-200 text-red-700 text-xs font-black rounded-2xl flex items-center gap-2">
                      🔴 El restaurante está cerrado en esta fecha.
                    </div>
                  )}

                  {/* Eliminar reserva (edición) */}
                  {editingReservation && (
                    <button
                      type="button"
                      onClick={async () => {
                        if (window.confirm('¿Eliminar esta reserva?')) {
                          await removeReservation(editingReservation.id);
                          handleClose();
                        }
                      }}
                      className="w-full py-3 bg-red-50 hover:bg-red-100 border-2 border-red-200 text-red-700 rounded-2xl text-xs font-black transition-colors cursor-pointer"
                    >
                      🗑️ Eliminar reserva
                    </button>
                  )}
                </div>

                {/* ── Resumen + Guardar (pie fijo) ── */}
                <div className="shrink-0 border-t-2 border-stone-200 bg-white px-5 py-4 space-y-3">
                  {/* Resumen */}
                  <div className="flex items-center gap-1.5 text-xs font-bold text-slate-600 flex-wrap">
                    <span className="capitalize">{dateLabel}</span>
                    {watchTime && <><span className="text-stone-300">·</span><span>{watchTime.slice(0, 5)}</span></>}
                    <span className="text-stone-300">·</span>
                    <span>{watchPartySize} personas</span>
                    {selectedTables.length > 0 && (
                      <>
                        <span className="text-stone-300">·</span>
                        <span className="text-green-800 font-black">{getSelectionLabel()}</span>
                        {selectedTables.length > 1 && (
                          <span className="text-green-700">· {getCapacityLabel()}</span>
                        )}
                      </>
                    )}
                  </div>

                  {/* Botón guardar */}
                  <motion.button
                    type="submit"
                    disabled={isSubmitting || isClosedDaySelected}
                    whileHover={{ scale: 1.01 }}
                    whileTap={{ scale: 0.98 }}
                    className="w-full py-4 rounded-2xl bg-green-800 border-2 border-green-800 text-white font-black text-sm shadow-md hover:bg-green-700 transition-all disabled:opacity-50 cursor-pointer flex items-center justify-center gap-2"
                  >
                    {isSubmitting ? 'Guardando...' : editingReservation ? 'Actualizar reserva' : 'Guardar reserva'}
                  </motion.button>
                </div>
              </form>
            )}
          </motion.div>
        </>
      )}
    </AnimatePresence>
  );
}
