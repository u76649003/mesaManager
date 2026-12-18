package com.mesamanager.native_app.ui.agenda

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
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

class AgendaViewModel : ViewModel() {
    private val reservationRepo = ReservationRepository()
    private val floorRepo = FloorRepository()

    val selectedDate = MutableStateFlow(
        Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    private val weekReservations = MutableStateFlow<List<Reservation>>(emptyList())
    val selectedReservation = MutableStateFlow<Reservation?>(null)
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)

    // Filter options + selection (null = show everything)
    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val shifts = MutableStateFlow<List<Shift>>(emptyList())
    val selectedRoomId = MutableStateFlow<String?>(null)
    val selectedShiftId = MutableStateFlow<String?>(null)

    private var request: kotlinx.coroutines.Job? = null

    /** Reservations for the selected week after applying room + shift filters. */
    val filteredWeekReservations = combine(
        weekReservations, selectedRoomId, selectedShiftId, shifts,
    ) { res, roomId, shiftId, shiftList ->
        applyFilters(res, roomId, shiftId, shiftList)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun selectRoomFilter(roomId: String?) {
        selectedRoomId.value = roomId
    }

    fun selectShiftFilter(shiftId: String?) {
        selectedShiftId.value = shiftId
    }

    fun setDate(date: String) {
        selectedDate.value = date
        retry()
    }

    // One snapshot for both tabs. Cancel superseded requests on rapid date changes.
    fun retry() {
        request?.cancel()
        request = viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            reportFailure({ errorMessage.value = "No se pudo cargar la agenda. Vuelve a intentarlo." }) {
                val date = kotlinx.datetime.LocalDate.parse(selectedDate.value)
                val monday = date.plus(-date.dayOfWeek.ordinal, DateTimeUnit.DAY)
                rooms.value = floorRepo.getRooms()
                shifts.value = floorRepo.getShifts()
                weekReservations.value = reservationRepo.getAllReservations(
                    monday.toString(), monday.plus(6, DateTimeUnit.DAY).toString()
                )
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

    fun updateParty(row: Reservation, people: Int) {
        if (!pendingUpdates.add(row.id)) return
        viewModelScope.launch {
            try {
                reportFailure({
                    errorMessage.value = "No se pudo editar. Comprueba permisos, plazas y cambios recientes."
                }) {
                    reservationRepo.updateParty(row.id, people, row.updated_at)
                    retry()
                }
            } finally {
                pendingUpdates.remove(row.id)
            }
        }
    }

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
}

// ---------------------------------------------------------------------------
// Filtering helpers
// ---------------------------------------------------------------------------

private fun applyFilters(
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

private fun parseTimeMinutes(raw: String): Int? {
    val parts = raw.trim().split(":")
    if (parts.size < 2) return null
    val hours = parts[0].toIntOrNull() ?: return null
    val minutes = parts[1].toIntOrNull() ?: return null
    return hours * 60 + minutes
}

private fun isTimeInShift(time: String, start: String, end: String): Boolean {
    val t = parseTimeMinutes(time) ?: return true
    val s = parseTimeMinutes(start) ?: return true
    val e = parseTimeMinutes(end) ?: return true
    return if (e > s) t in s until e else t >= s || t < e
}
