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

class ServiceViewModel : ViewModel() {
    private val floorRepo = FloorRepository()
    private val reservationRepo = ReservationRepository()

    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val tables = MutableStateFlow<List<Table>>(emptyList())
    val shifts = MutableStateFlow<List<Shift>>(emptyList())
    val selectedRoomId = MutableStateFlow("")
    val selectedDate = MutableStateFlow(
        Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    val selectedTableIds = MutableStateFlow<List<String>>(emptyList())
    val showNewReservation = MutableStateFlow(false)
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)
    val upcomingReservations = MutableStateFlow<List<Reservation>>(emptyList())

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
                upcomingReservations.value = reservationRepo
                    .getReservationsByDate(selectedDate.value)
                    .filter { it.status in listOf("confirmed", "pending") }
                    .sortedBy { it.time }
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

    fun toggleTableSelection(id: String) {
        val current = selectedTableIds.value
        selectedTableIds.value = if (current.contains(id)) current - id else current + id
    }

    fun setDate(date: String) {
        selectedDate.value = date
        viewModelScope.launch {
            try {
                upcomingReservations.value = reservationRepo
                    .getReservationsByDate(date)
                    .filter { it.status in listOf("confirmed", "pending") }
                    .sortedBy { it.time }
            } catch (_: Exception) {}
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
                // Reload upcoming reservations
                upcomingReservations.value = reservationRepo
                    .getReservationsByDate(selectedDate.value)
                    .filter { it.status in listOf("confirmed", "pending") }
                    .sortedBy { it.time }
            } catch (e: Exception) {
                errorMessage.value = e.message
            }
        }
    }
}
