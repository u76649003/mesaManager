package com.mesamanager.native_app.ui.service

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

/** Reservas con más de este umbral de minutos de retraso se muestran como alertas. */
const val DELAY_THRESHOLD_MINUTES = 15

/**
 * Turnos de servicio mostrados como chips en la cabecera de Servicio.
 * Cada turno acota las reservas de "Próximas llegadas" por su hora de inicio.
 */
enum class ServiceShift(val label: String, val startTime: String, val endTime: String) {
    DESAYUNO("Desayuno", "07:00", "12:00"),
    COMIDA("Comida", "12:00", "16:30"),
    CENA("Cena", "16:30", "21:30"),
    NOCHE("Noche", "21:30", "07:00");

    companion object {
        fun current(): ServiceShift {
            val now = java.time.LocalTime.now()
            return entries.firstOrNull { shift ->
                val s = java.time.LocalTime.parse(shift.startTime)
                val e = java.time.LocalTime.parse(shift.endTime)
                if (e > s) now >= s && now < e else now >= s || now < e
            } ?: DESAYUNO
        }
    }
}

class ServiceViewModel : ViewModel() {
    private val floorRepo = FloorRepository()
    private val reservationRepo = ReservationRepository()

    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val tables = MutableStateFlow<List<Table>>(emptyList())
    val shifts = MutableStateFlow<List<Shift>>(emptyList())
    val selectedRoomId = MutableStateFlow("")
    val selectedShift = MutableStateFlow(ServiceShift.current())
    val selectedDate = MutableStateFlow(
        Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    val selectedTableIds = MutableStateFlow<List<String>>(emptyList())
    val showNewReservation = MutableStateFlow(false)
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)
    val upcomingReservations = MutableStateFlow<List<Reservation>>(emptyList())
    val overdueReservations = MutableStateFlow<List<Reservation>>(emptyList())
    val currentTime = MutableStateFlow(getCurrentTimeString())

    private var allUpcomingReservations: List<Reservation> = emptyList()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            try {
                val r = floorRepo.getRooms()
                rooms.value = r
                if (selectedRoomId.value.isEmpty() && r.isNotEmpty()) {
                    selectedRoomId.value = r[0].id
                }
                tables.value = floorRepo.getAllTables()
                shifts.value = floorRepo.getShifts()
                allUpcomingReservations = reservationRepo
                    .getReservationsByDate(selectedDate.value)
                    .filter { it.status in listOf("confirmed", "pending") }
                    .sortedBy { it.time }
                currentTime.value = getCurrentTimeString()
                applyShiftFilter()
                applyOverdueFilter()
            } catch (e: Exception) {
                errorMessage.value = e.message
            } finally {
                isLoading.value = false
            }
        }
    }

    fun selectRoom(id: String) {
        selectedRoomId.value = id
        selectedTableIds.value = emptyList()
    }

    fun selectShift(shift: ServiceShift) {
        selectedShift.value = shift
        applyShiftFilter()
        applyOverdueFilter()
    }

    fun toggleTableSelection(id: String) {
        val current = selectedTableIds.value
        selectedTableIds.value = if (current.contains(id)) current - id else current + id
    }

    fun setDate(date: String) {
        selectedDate.value = date
        viewModelScope.launch {
            try {
                allUpcomingReservations = reservationRepo
                    .getReservationsByDate(date)
                    .filter { it.status in listOf("confirmed", "pending") }
                    .sortedBy { it.time }
                currentTime.value = getCurrentTimeString()
                applyShiftFilter()
                applyOverdueFilter()
            } catch (e: Exception) {
                errorMessage.value = e.message
            }
        }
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
                tables.value = floorRepo.getAllTables()
            } catch (e: Exception) {
                errorMessage.value = e.message
            }
        }
    }

    fun markArrived(reservationId: String) {
        viewModelScope.launch {
            try {
                reservationRepo.updateReservationStatus(reservationId, "seated")
                reloadReservations()
            } catch (e: Exception) {
                errorMessage.value = e.message
            }
        }
    }

    fun markNoShow(reservationId: String) {
        viewModelScope.launch {
            try {
                reservationRepo.updateReservationStatus(reservationId, "no_show")
                reloadReservations()
            } catch (e: Exception) {
                errorMessage.value = e.message
            }
        }
    }

    fun cancelReservation(reservationId: String) {
        viewModelScope.launch {
            try {
                reservationRepo.cancelReservation(reservationId)
                reloadReservations()
            } catch (e: Exception) {
                errorMessage.value = e.message
            }
        }
    }

    fun postpone(reservationId: String, minutes: Int) {
        viewModelScope.launch {
            try {
                val reservation = allUpcomingReservations.find { it.id == reservationId } ?: return@launch
                val newTime = addMinutesToTime(reservation.time, minutes)
                reservationRepo.updateReservationFields(reservationId, mapOf("time" to newTime))
                reloadReservations()
            } catch (e: Exception) {
                errorMessage.value = e.message
            }
        }
    }

    private suspend fun reloadReservations() {
        allUpcomingReservations = reservationRepo
            .getReservationsByDate(selectedDate.value)
            .filter { it.status in listOf("confirmed", "pending") }
            .sortedBy { it.time }
        currentTime.value = getCurrentTimeString()
        applyShiftFilter()
        applyOverdueFilter()
    }

    private fun applyShiftFilter() {
        val shift = selectedShift.value
        upcomingReservations.value = allUpcomingReservations.filter { reservation ->
            isTimeInShift(reservation.time, shift.startTime, shift.endTime)
        }
    }

    private fun applyOverdueFilter() {
        val nowMinutes = parseTimeMinutes(getCurrentTimeString()) ?: return
        val thresholdMinutes = nowMinutes - DELAY_THRESHOLD_MINUTES
        overdueReservations.value = allUpcomingReservations.filter { reservation ->
            val resMinutes = parseTimeMinutes(reservation.time) ?: return@filter false
            resMinutes < thresholdMinutes
        }
    }
}

private fun getCurrentTimeString(): String {
    val now = java.time.LocalTime.now()
    return String.format("%02d:%02d", now.hour, now.minute)
}

private fun addMinutesToTime(time: String, minutes: Int): String {
    return try {
        val lt = java.time.LocalTime.parse(time.take(5))
        val newTime = lt.plusMinutes(minutes.toLong())
        String.format("%02d:%02d", newTime.hour, newTime.minute)
    } catch (e: Exception) {
        time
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
