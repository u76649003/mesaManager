package com.mesamanager.native_app.ui.service

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.model.Waiter
import com.mesamanager.native_app.data.model.withResolvedCapacity
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
import com.mesamanager.native_app.data.repository.WaiterRepository
import com.mesamanager.native_app.ui.Handoff
import com.mesamanager.native_app.ui.isTimeInShift
import com.mesamanager.native_app.ui.reportFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

private val fallbackShifts = listOf(
    Shift("breakfast", "Desayuno", "07:00", "12:00", days_of_week = listOf(1, 2, 3, 4, 5, 6, 7)),
    Shift("lunch", "Comida", "12:00", "16:30", days_of_week = listOf(1, 2, 3, 4, 5, 6, 7)),
    Shift("dinner", "Cena", "16:30", "21:30", days_of_week = listOf(1, 2, 3, 4, 5, 6, 7)),
    Shift("night", "Noche", "21:30", "07:00", days_of_week = listOf(1, 2, 3, 4, 5, 6, 7)),
)

internal fun List<Reservation>.arrivals(shift: Shift, roomId: String, tables: List<Table>): List<Reservation> =
    filter { reservation ->
        val room = reservation.room_id ?: tables.find { it.id == reservation.table_id }?.room_id
        (room == null || room == roomId) &&
            reservation.status in listOf("confirmed", "pending") &&
            isTimeInShift(reservation.time, shift.start_time, shift.end_time)
    }.sortedBy { it.time }

/**
 * Table states for the selected slot: a table becomes `reserved` when an
 * active reservation overlaps that slot (date + time + `duration_minutes`,
 * web parity), including the member tables of a group reservation. Tables
 * physically in `occupied`/`cleaning`/`blocked` keep their state, and a
 * seated reservation paints the table `occupied`.
 */
internal fun List<Table>.forShift(
    arrivals: List<Reservation>,
    groupMembers: Map<String, List<String>> = emptyMap(),
): List<Table> {
    val stateByTable = mutableMapOf<String, String>()
    arrivals.forEach { reservation ->
        val tableIds = listOfNotNull(reservation.table_id) +
            (reservation.group_id?.let { groupMembers[it].orEmpty() } ?: emptyList())
        val state = if (reservation.status == "seated") "occupied" else "reserved"
        tableIds.forEach { id ->
            if (state == "occupied" || stateByTable[id] == null) stateByTable[id] = state
        }
    }
    return map { table ->
        when {
            table.status !in listOf("available", "reserved") -> table
            stateByTable[table.id] != null -> table.copy(status = stateByTable[table.id]!!)
            else -> table.copy(status = "available")
        }
    }
}

class ServiceViewModel(private val savedStateHandle: SavedStateHandle) : ViewModel() {
    private val floorRepo = FloorRepository()
    private val reservationRepo = ReservationRepository()
    private val waiterRepo = WaiterRepository()

    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val tables = MutableStateFlow<List<Table>>(emptyList())
    val shifts = MutableStateFlow(fallbackShifts)
    val selectedRoomId = MutableStateFlow(savedStateHandle.get<String>(KEY_ROOM) ?: "")
    val selectedShift = MutableStateFlow<Shift?>(null)
    val selectedDate = MutableStateFlow(
        savedStateHandle.get<String>(KEY_DATE)
            ?: Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )

    /**
     * Selected 30-minute slot of the shift; null means "Tiempo real" (the
     * current wall-clock time), the same default the web plan uses.
     */
    val selectedSlot = MutableStateFlow(savedStateHandle.get<String>(KEY_SLOT))
    val selectedTableIds = MutableStateFlow<List<String>>(emptyList())
    val showNewReservation = MutableStateFlow(false)
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)
    val reservations = MutableStateFlow<List<Reservation>>(emptyList())

    /** All waiters (active and inactive) to label table assignments (issue #27, P3). */
    val waiters = MutableStateFlow<List<Waiter>>(emptyList())

    /** group_id -> member table ids, to resolve group reservations (web parity). */
    val groupMembers = MutableStateFlow<Map<String, List<String>>>(emptyMap())

    private var request: kotlinx.coroutines.Job? = null

    fun load() {
        request?.cancel()
        request = viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            reportFailure({ errorMessage.value = "No se pudo cargar el servicio. Vuelve a intentarlo." }) {
                // Agenda -> Service handoff: open the plan with the same date and filters.
                val handoff = Handoff.takeToService()
                handoff?.date?.takeIf { it.isNotBlank() }?.let {
                    selectedDate.value = it
                    persist(KEY_DATE, it)
                }
                rooms.value = floorRepo.getRooms()
                when {
                    handoff?.roomId != null && rooms.value.any { it.id == handoff.roomId } ->
                        selectRoom(handoff.roomId!!)
                    rooms.value.none { it.id == selectedRoomId.value } ->
                        selectRoom(rooms.value.firstOrNull()?.id.orEmpty())
                }
                // Explicit capacity, then table_type.capacity, then 4 (web parity).
                tables.value = floorRepo.getAllTables().map { it.withResolvedCapacity() }
                groupMembers.value = floorRepo.getTableGroupMembers()
                shifts.value = floorRepo.getShifts().ifEmpty { fallbackShifts }
                val savedShiftId = savedStateHandle.get<String>(KEY_SHIFT)
                val now = java.time.LocalTime.now().toString()
                val wantedShiftId = handoff?.shiftId ?: selectedShift.value?.id ?: savedShiftId
                val resolvedShift = shifts.value.find { it.id == wantedShiftId }
                    ?: shifts.value.find { isTimeInShift(now, it.start_time, it.end_time) }
                    ?: shifts.value.first()
                // A slot only makes sense inside its own shift (web resets it too).
                if (savedShiftId != null && savedShiftId != resolvedShift.id) selectSlot(null)
                selectedShift.value = resolvedShift
                persist(KEY_SHIFT, selectedShift.value?.id)
                reservations.value = reservationRepo.getReservationsByDate(selectedDate.value)
                // Labels only: the plan still loads if waiters cannot be read.
                waiters.value = try {
                    waiterRepo.getAllWaiters()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    emptyList()
                }
            }
            isLoading.value = false
        }
    }

    fun selectRoom(id: String) {
        selectedRoomId.value = id
        persist(KEY_ROOM, id)
        selectedTableIds.value = emptyList()
    }

    fun selectShift(shift: Shift) {
        selectedShift.value = shift
        persist(KEY_SHIFT, shift.id)
        // The slot belongs to the previous shift's timeline (web resets it too).
        selectSlot(null)
    }

    /** null = "Tiempo real"; otherwise an "HH:mm" slot of the selected shift. */
    fun selectSlot(slot: String?) {
        selectedSlot.value = slot
        persist(KEY_SLOT, slot)
    }

    fun toggleTableSelection(id: String) {
        val current = selectedTableIds.value
        selectedTableIds.value = if (current.contains(id)) current - id else current + id
    }

    fun setDate(date: String) {
        selectedDate.value = date
        persist(KEY_DATE, date)
        reservations.value = emptyList()
        load()
    }

    fun openNewReservation() {
        showNewReservation.value = true
    }

    fun closeNewReservation() {
        showNewReservation.value = false
    }

    fun updateTableStatus(tableId: String, status: String) {
        viewModelScope.launch {
            try {
                floorRepo.updateTableStatus(tableId, status)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage.value = if (e.message?.contains("table_has_seated_reservation") == true) {
                    "La mesa tiene una reserva sentada. Complétala desde Agenda."
                } else {
                    "No se pudo cambiar el estado de la mesa. Vuelve a intentarlo."
                }
                return@launch
            }
            reportFailure({ errorMessage.value = "No se pudo cargar el servicio. Vuelve a intentarlo." }) {
                tables.value = floorRepo.getAllTables().map { it.withResolvedCapacity() }
            }
        }
    }

    fun markArrived(reservationId: String) {
        viewModelScope.launch {
            try {
                reservationRepo.updateReservationStatus(reservationId, "seated")
                load()
            } catch (_: Exception) {
                errorMessage.value = "No se pudo registrar la llegada."
            }
        }
    }

    private fun persist(key: String, value: String?) {
        if (value == null) savedStateHandle.remove<String>(key) else savedStateHandle[key] = value
    }

    companion object {
        private const val KEY_DATE = "service_selected_date"
        private const val KEY_ROOM = "service_selected_room"
        private const val KEY_SHIFT = "service_selected_shift"
        private const val KEY_SLOT = "service_selected_slot"
    }
}
