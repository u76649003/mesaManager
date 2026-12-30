package com.mesamanager.native_app.ui.agenda

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
import com.mesamanager.native_app.ui.Handoff
import com.mesamanager.native_app.ui.isTimeInShift
import com.mesamanager.native_app.ui.reportFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn

internal fun Reservation.canSeat() = table_id != null || group_id != null

class AgendaViewModel(private val savedStateHandle: SavedStateHandle) : ViewModel() {
    private val reservationRepo = ReservationRepository()
    private val floorRepo = FloorRepository()

    // Persisted with SavedStateHandle so the date and filters survive process
    // recreation / app reload (issue #27, P1).
    val selectedDate = MutableStateFlow(
        savedStateHandle.get<String>(KEY_DATE)
            ?: Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    private val weekReservations = MutableStateFlow<List<Reservation>>(emptyList())

    /** The whole week, without salón/turno filters: input for the availability panel (QA F2). */
    val allWeekReservations: kotlinx.coroutines.flow.StateFlow<List<Reservation>> = weekReservations
    val selectedReservation = MutableStateFlow<Reservation?>(null)
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)

    // Filter options + selection (null = show everything)
    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val shifts = MutableStateFlow<List<Shift>>(emptyList())
    val selectedRoomId = MutableStateFlow(savedStateHandle.get<String>(KEY_ROOM))
    val selectedShiftId = MutableStateFlow(savedStateHandle.get<String>(KEY_SHIFT))

    // Floor data for the availability panel (issue #27, P2).
    val tables = MutableStateFlow<List<Table>>(emptyList())
    val groupMembers = MutableStateFlow<Map<String, List<String>>>(emptyMap())

    private var request: kotlinx.coroutines.Job? = null

    /** Reservations for the selected week after applying room + shift filters. */
    val filteredWeekReservations = combine(
        weekReservations, selectedRoomId, selectedShiftId, shifts,
    ) { res, roomId, shiftId, shiftList ->
        applyFilters(res, roomId, shiftId, shiftList)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun selectRoomFilter(roomId: String?) {
        selectedRoomId.value = roomId
        persist(KEY_ROOM, roomId)
    }

    fun selectShiftFilter(shiftId: String?) {
        selectedShiftId.value = shiftId
        persist(KEY_SHIFT, shiftId)
    }

    fun setDate(date: String) {
        selectedDate.value = date
        persist(KEY_DATE, date)
        retry()
    }

    // One snapshot for both tabs. Cancel superseded requests on rapid date changes.
    fun retry() {
        request?.cancel()
        request = viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            reportFailure({ errorMessage.value = "No se pudo cargar la agenda. Vuelve a intentarlo." }) {
                // Service -> Agenda handoff: adopt the date and filters the plan had.
                Handoff.takeToAgenda()?.let { filters ->
                    filters.date.takeIf { it.isNotBlank() }?.let {
                        selectedDate.value = it
                        persist(KEY_DATE, it)
                    }
                    filters.roomId?.let {
                        selectedRoomId.value = it
                        persist(KEY_ROOM, it)
                    }
                    filters.shiftId?.let {
                        selectedShiftId.value = it
                        persist(KEY_SHIFT, it)
                    }
                }
                val date = kotlinx.datetime.LocalDate.parse(selectedDate.value)
                val monday = date.plus(-date.dayOfWeek.ordinal, DateTimeUnit.DAY)
                rooms.value = floorRepo.getRooms()
                shifts.value = floorRepo.getShifts()
                weekReservations.value = reservationRepo.getAllReservations(
                    monday.toString(), monday.plus(6, DateTimeUnit.DAY).toString()
                )
                tables.value = floorRepo.getAllTables()
                groupMembers.value = floorRepo.getTableGroupMembers()
            }
            isLoading.value = false
        }
    }

    fun selectReservation(r: Reservation) {
        selectedReservation.value = r
    }

    fun dismissDetail() {
        selectedReservation.value = null
    }

    fun cancelReservation(id: String) = updateStatus(id, "cancelled")

    private val pendingUpdates = mutableSetOf<String>()

    fun updateStatus(id: String, status: String) {
        if (!pendingUpdates.add(id)) return
        viewModelScope.launch {
            try {
                reportFailure({
                    errorMessage.value = "No se confirmó el cambio. Recarga la agenda y comprueba el estado y la mesa."
                }) {
                    reservationRepo.updateReservationStatus(id, status)
                    retry()
                }
            } finally {
                pendingUpdates.remove(id)
            }
        }
    }

    private fun persist(key: String, value: String?) {
        if (value == null) savedStateHandle.remove<String>(key) else savedStateHandle[key] = value
    }

    companion object {
        private const val KEY_DATE = "agenda_selected_date"
        private const val KEY_ROOM = "agenda_selected_room"
        private const val KEY_SHIFT = "agenda_selected_shift"
    }
}

// ---------------------------------------------------------------------------
// Filtering helpers
// ---------------------------------------------------------------------------

internal fun applyFilters(
    list: List<Reservation>,
    roomId: String?,
    shiftId: String?,
    shiftList: List<Shift>,
): List<Reservation> {
    val shift = if (shiftId == null) null else shiftList.firstOrNull { it.id == shiftId }
    return list.filter { reservation ->
        val matchesRoom = roomId == null || reservation.room_id == roomId
        val matchesShift = shift == null ||
            isTimeInShift(reservation.time, shift.start_time, shift.end_time)
        matchesRoom && matchesShift
    }
}
