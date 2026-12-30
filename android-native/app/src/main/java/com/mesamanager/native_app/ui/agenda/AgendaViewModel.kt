package com.mesamanager.native_app.ui.agenda

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.model.Waiter
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
import com.mesamanager.native_app.data.repository.WaiterRepository
import com.mesamanager.native_app.ui.Handoff
import com.mesamanager.native_app.ui.isTimeInShift
import com.mesamanager.native_app.ui.reportFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

internal fun Reservation.canSeat() = table_id != null || group_id != null

class AgendaViewModel(private val savedStateHandle: SavedStateHandle) : ViewModel() {
    private val reservationRepo = ReservationRepository()
    private val floorRepo = FloorRepository()
    private val waiterRepo = WaiterRepository()

    // Persisted with SavedStateHandle so the date and filters survive process
    // recreation / app reload (issue #27, P1).
    val selectedDate = MutableStateFlow(
        savedStateHandle.get<String>(KEY_DATE)
            ?: Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    // Reservations of the month grid around selectedDate; it always contains the
    // whole week, so Día, Semana and Mes share one snapshot (issue #27, P3).
    private val weekReservations = MutableStateFlow<List<Reservation>>(emptyList())

    /** The whole week, without salón/turno filters: input for the availability panel (QA F2). */
    val allWeekReservations: kotlinx.coroutines.flow.StateFlow<List<Reservation>> = weekReservations

    /** Día = 0, Semana = 1, Mes = 2; persisted like the date and filters. */
    val selectedTab = MutableStateFlow(savedStateHandle.get<Int>(KEY_TAB) ?: 0)

    /** All waiters (active and inactive) to label assignments (issue #27, P3). */
    val waiters = MutableStateFlow<List<Waiter>>(emptyList())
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

    fun selectTab(tab: Int) {
        selectedTab.value = tab
        savedStateHandle[KEY_TAB] = tab
    }

    /** Month view: open a day in the Día tab with the same filters. */
    fun openDay(date: String) {
        selectTab(0)
        setDate(date)
    }

    /** Month view prev/next: same day one month away (clamped). */
    fun moveMonth(months: Long) {
        shiftMonth(selectedDate.value, months)?.let { setDate(it) }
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
                val (from, to) = agendaLoadRange(selectedDate.value)
                    ?: error("Invalid agenda date")
                rooms.value = floorRepo.getRooms()
                shifts.value = floorRepo.getShifts()
                weekReservations.value = reservationRepo.getAllReservations(from, to)
                // Labels only: the agenda still works if waiters cannot be read.
                waiters.value = try {
                    waiterRepo.getAllWaiters()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    emptyList()
                }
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
        private const val KEY_TAB = "agenda_selected_tab"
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
