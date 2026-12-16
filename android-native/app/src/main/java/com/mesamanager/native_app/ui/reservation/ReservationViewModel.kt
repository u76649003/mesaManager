package com.mesamanager.native_app.ui.reservation

import com.mesamanager.native_app.util.SafeErrors

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationPayload
import com.mesamanager.native_app.data.repository.ReservationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

class ReservationViewModel : ViewModel() {
    private val repo = ReservationRepository()
    private val floorRepo = FloorRepository()

    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val tables = MutableStateFlow<List<Table>>(emptyList())
    val shifts = MutableStateFlow<List<Shift>>(emptyList())

    val guestName = MutableStateFlow("")
    val guestPhone = MutableStateFlow("")
    val guestEmail = MutableStateFlow("")
    val notes = MutableStateFlow("")
    val partySize = MutableStateFlow(2)
    val durationMinutes = MutableStateFlow(90)
    val sendEmail = MutableStateFlow(false)
    val selectedDate = MutableStateFlow(
        Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    val selectedTime = MutableStateFlow("")
    val selectedRoomId = MutableStateFlow("")
    val selectedTableIds = MutableStateFlow<List<String>>(emptyList())

    val uiState = MutableStateFlow<ReservationUiState>(ReservationUiState.Idle)

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            rooms.value = floorRepo.getRooms()
            tables.value = floorRepo.getAllTables()
            shifts.value = floorRepo.getShifts()
            if (selectedRoomId.value.isEmpty() && rooms.value.isNotEmpty()) {
                selectedRoomId.value = rooms.value[0].id
            }
        }
    }

    fun prefill(date: String, tableIds: List<String> = emptyList()) {
        selectedDate.value = date
        selectedTableIds.value = tableIds
        if (tableIds.isNotEmpty()) {
            val room = tables.value.find { it.id == tableIds[0] }?.room_id ?: ""
            if (room.isNotEmpty()) selectedRoomId.value = room
        }
    }

    fun toggleTable(id: String) {
        val current = selectedTableIds.value
        selectedTableIds.value = if (current.contains(id)) current - id else current + id
    }

    fun save() {
        viewModelScope.launch {
            if (guestName.value.isBlank() || selectedDate.value.isEmpty() || selectedTime.value.isEmpty()) {
                uiState.value = ReservationUiState.Error("Faltan datos obligatorios")
                return@launch
            }
            uiState.value = ReservationUiState.Saving
            try {
                val payload = ReservationPayload(
                    guest_name = guestName.value,
                    guest_phone = guestPhone.value.ifBlank { null },
                    guest_email = guestEmail.value.ifBlank { null },
                    party_size = partySize.value,
                    date = selectedDate.value,
                    time = selectedTime.value,
                    duration_minutes = durationMinutes.value,
                    table_id = selectedTableIds.value.firstOrNull(),
                    table_ids = selectedTableIds.value.ifEmpty { null },
                    room_id = selectedRoomId.value.ifBlank { null },
                    notes = notes.value.ifBlank { null },
                    send_email = sendEmail.value,
                )
                repo.createReservation(payload)
                uiState.value = ReservationUiState.Success
            } catch (e: Exception) {
                val msg = when {
                    e.message?.contains("table_conflict") == true ->
                        "Mesa ya reservada en ese intervalo. Elige otra mesa."
                    else -> SafeErrors.userMessage(e, "Error al guardar")
                }
                uiState.value = ReservationUiState.Error(msg)
            }
        }
    }

    fun resetState() {
        uiState.value = ReservationUiState.Idle
    }
}

sealed class ReservationUiState {
    object Idle : ReservationUiState()
    object Saving : ReservationUiState()
    object Success : ReservationUiState()
    data class Error(val message: String) : ReservationUiState()
}
