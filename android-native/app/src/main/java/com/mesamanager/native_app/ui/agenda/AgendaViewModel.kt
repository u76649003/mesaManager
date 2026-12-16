package com.mesamanager.native_app.ui.agenda

import com.mesamanager.native_app.util.SafeErrors

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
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

class AgendaViewModel : ViewModel() {
    private val reservationRepo = ReservationRepository()
    private val floorRepo = FloorRepository()

    val selectedDate = MutableStateFlow(
        Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    val reservations = MutableStateFlow<List<Reservation>>(emptyList())
    val weekReservations = MutableStateFlow<List<Reservation>>(emptyList())
    val monthReservations = MutableStateFlow<List<Reservation>>(emptyList())
    val selectedReservation = MutableStateFlow<Reservation?>(null)
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)

    // Filter options + selection (null = show everything)
    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val shifts = MutableStateFlow<List<Shift>>(emptyList())
    val selectedRoomId = MutableStateFlow<String?>(null)
    val selectedShiftId = MutableStateFlow<String?>(null)

    // Track the last week start date that was successfully requested to avoid redundant fetches
    private var lastLoadedWeekStart: String? = null

    /** Reservations for the selected day after applying room + shift filters. */
    val filteredReservations = combine(
        reservations, selectedRoomId, selectedShiftId, shifts,
    ) { res, roomId, shiftId, shiftList ->
        applyFilters(res, roomId, shiftId, shiftList)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Reservations for the selected week after applying room + shift filters. */
    val filteredWeekReservations = combine(
        weekReservations, selectedRoomId, selectedShiftId, shifts,
    ) { res, roomId, shiftId, shiftList ->
        applyFilters(res, roomId, shiftId, shiftList)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        loadFilterOptions()
        loadReservations()
        loadWeek()
    }

    fun selectRoomFilter(roomId: String?) {
        selectedRoomId.value = roomId
    }

    fun selectShiftFilter(shiftId: String?) {
        selectedShiftId.value = shiftId
    }

    fun loadFilterOptions() {
        viewModelScope.launch {
            try {
                rooms.value = floorRepo.getRooms()
                shifts.value = floorRepo.getShifts()
            } catch (e: Exception) {
                if (errorMessage.value == null) errorMessage.value = SafeErrors.userMessage(e)
            }
        }
    }

    fun retry() {
        errorMessage.value = null
        loadFilterOptions()
        loadReservations()
        loadWeek(forceRefresh = true)
    }

    fun setDate(date: String) {
        selectedDate.value = date
        loadReservations()
        // Only reload the week when the date moves to a different week
        val newWeekStart = weekStartFor(date)
        if (newWeekStart != lastLoadedWeekStart) loadWeek()
    }

    fun loadReservations() {
        viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            try {
                reservations.value = reservationRepo.getReservationsByDate(selectedDate.value)
            } catch (e: Exception) {
                errorMessage.value = SafeErrors.userMessage(e)
            } finally {
                isLoading.value = false
            }
        }
    }

    /**
     * Loads week reservations for the week containing [selectedDate].
     * Pass [forceRefresh] = true after mutations so stale data doesn't linger.
     * Without forceRefresh, skips the network call if the same week was already loaded.
     */
    fun loadWeek(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            try {
                val base = kotlinx.datetime.LocalDate.parse(selectedDate.value)
                // Find Monday of the week containing selectedDate (Mon=0 … Sun=6)
                val dayOfWeek = base.dayOfWeek.ordinal
                val monday = base.plus(-dayOfWeek, DateTimeUnit.DAY)
                val mondayStr = monday.toString()

                if (!forceRefresh && mondayStr == lastLoadedWeekStart) return@launch
                lastLoadedWeekStart = mondayStr

                val sunday = monday.plus(6, DateTimeUnit.DAY)
                weekReservations.value = reservationRepo.getAllReservations(
                    startDate = mondayStr,
                    endDate = sunday.toString(),
                )
            } catch (e: Exception) {
                errorMessage.value = SafeErrors.userMessage(e)
            }
        }
    }

    fun selectReservation(r: Reservation) {
        selectedReservation.value = r
    }

    fun dismissDetail() {
        selectedReservation.value = null
    }

    fun cancelReservation(id: String) {
        viewModelScope.launch {
            try {
                reservationRepo.cancelReservation(id)
            } catch (e: Exception) {
                errorMessage.value = SafeErrors.userMessage(e)
            }
            loadReservations()
            loadWeek(forceRefresh = true)
        }
    }

    fun updateStatus(id: String, status: String) {
        viewModelScope.launch {
            try {
                reservationRepo.updateReservationStatus(id, status)
            } catch (e: Exception) {
                errorMessage.value = SafeErrors.userMessage(e)
            }
            loadReservations()
            loadWeek(forceRefresh = true)
        }
    }

    fun refreshAfterCreate() {
        loadReservations()
        loadWeek(forceRefresh = true)
    }

    fun loadMonth(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            try {
                val base = kotlinx.datetime.LocalDate.parse(selectedDate.value)
                val firstDay = kotlinx.datetime.LocalDate(base.year, base.monthNumber, 1)
                // Last day: first day of next month minus 1
                val nextMonth = firstDay.plus(32, DateTimeUnit.DAY)
                val lastDay = kotlinx.datetime.LocalDate(nextMonth.year, nextMonth.monthNumber, 1)
                    .plus(-1, DateTimeUnit.DAY)
                monthReservations.value = reservationRepo.getAllReservations(
                    startDate = firstDay.toString(),
                    endDate = lastDay.toString(),
                )
            } catch (e: Exception) {
                errorMessage.value = SafeErrors.userMessage(e)
            }
        }
    }

    fun requestPrepayment(id: String, amount: Int) {
        viewModelScope.launch {
            try {
                reservationRepo.requestPrepayment(id, amount)
            } catch (e: Exception) {
                errorMessage.value = SafeErrors.userMessage(e)
            }
            loadReservations()
        }
    }

    fun registerPayment(id: String, amount: Int, @Suppress("UNUSED_PARAMETER") method: String) {
        viewModelScope.launch {
            try {
                reservationRepo.registerPayment(id, amount)
            } catch (e: Exception) {
                errorMessage.value = SafeErrors.userMessage(e)
            }
            loadReservations()
        }
    }
}

// ---------------------------------------------------------------------------
// Week-start helper (used by setDate to decide if a week reload is needed)
// ---------------------------------------------------------------------------

private fun weekStartFor(dateStr: String): String? = try {
    val base = kotlinx.datetime.LocalDate.parse(dateStr)
    base.plus(-base.dayOfWeek.ordinal, DateTimeUnit.DAY).toString()
} catch (_: Exception) { null }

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
