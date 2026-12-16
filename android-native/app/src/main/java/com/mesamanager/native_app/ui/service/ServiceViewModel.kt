package com.mesamanager.native_app.ui.service

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
import com.mesamanager.native_app.ui.reportFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

private val fallbackShifts = listOf(
    Shift("breakfast", "Desayuno", "07:00", "12:00"),
    Shift("lunch", "Comida", "12:00", "16:30"),
    Shift("dinner", "Cena", "16:30", "21:30"),
    Shift("night", "Noche", "21:30", "07:00"),
)

internal fun List<Reservation>.arrivals(shift: Shift, roomId: String, tables: List<Table>): List<Reservation> =
    filter { reservation ->
        val room = reservation.room_id ?: tables.find { it.id == reservation.table_id }?.room_id
        (room == null || room == roomId) &&
            reservation.status in listOf("confirmed", "pending") &&
            isTimeInShift(reservation.time, shift.start_time, shift.end_time)
    }.sortedBy { it.time }

internal fun List<Table>.forShift(arrivals: List<Reservation>): List<Table> {
    val reserved = arrivals.mapNotNull { it.table_id }.toSet()
    return map { table ->
        when {
            table.status !in listOf("available", "reserved") -> table
            table.id in reserved -> table.copy(status = "reserved")
            else -> table.copy(status = "available")
        }
    }
}

class ServiceViewModel : ViewModel() {
    private val floorRepo = FloorRepository()
    private val reservationRepo = ReservationRepository()

    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val tables = MutableStateFlow<List<Table>>(emptyList())
    val shifts = MutableStateFlow(fallbackShifts)
    val selectedRoomId = MutableStateFlow("")
    val selectedShift = MutableStateFlow<Shift?>(null)
    val selectedDate = MutableStateFlow(
        Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    val selectedTableIds = MutableStateFlow<List<String>>(emptyList())
    val showNewReservation = MutableStateFlow(false)
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)
    val reservations = MutableStateFlow<List<Reservation>>(emptyList())
    private var request: kotlinx.coroutines.Job? = null

    fun load() {
        request?.cancel()
        request = viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            reportFailure({ errorMessage.value = "No se pudo cargar el servicio. Vuelve a intentarlo." }) {
                rooms.value = floorRepo.getRooms()
                if (rooms.value.none { it.id == selectedRoomId.value }) {
                    selectRoom(rooms.value.firstOrNull()?.id.orEmpty())
                }
                tables.value = floorRepo.getAllTables()
                shifts.value = floorRepo.getShifts().ifEmpty { fallbackShifts }
                val now = java.time.LocalTime.now().toString()
                selectedShift.value = shifts.value.find { it.id == selectedShift.value?.id }
                    ?: shifts.value.find { isTimeInShift(now, it.start_time, it.end_time) }
                    ?: shifts.value.first()
                reservations.value = reservationRepo.getReservationsByDate(selectedDate.value)
            }
            isLoading.value = false
        }
    }

    fun selectRoom(id: String) {
        selectedRoomId.value = id
        selectedTableIds.value = emptyList()
    }

    fun selectShift(shift: Shift) {
        selectedShift.value = shift
    }

    fun toggleTableSelection(id: String) {
        val current = selectedTableIds.value
        selectedTableIds.value = if (current.contains(id)) current - id else current + id
    }

    fun setDate(date: String) {
        selectedDate.value = date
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
                tables.value = floorRepo.getAllTables()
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
