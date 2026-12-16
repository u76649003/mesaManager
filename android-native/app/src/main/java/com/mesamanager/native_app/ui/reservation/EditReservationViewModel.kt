package com.mesamanager.native_app.ui.reservation

import com.mesamanager.native_app.util.SafeErrors

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// UI state
// ---------------------------------------------------------------------------

sealed class EditReservationUiState {
    object Idle    : EditReservationUiState()
    object Saving  : EditReservationUiState()
    object Success : EditReservationUiState()
    data class Error(val message: String) : EditReservationUiState()
}

// ---------------------------------------------------------------------------
// ViewModel
// ---------------------------------------------------------------------------

class EditReservationViewModel : ViewModel() {

    private val repo      = ReservationRepository()
    private val floorRepo = FloorRepository()

    // ---- source of truth for the original reservation ----
    private var originalReservation: Reservation? = null

    // ---- editable fields ----
    val guestName    = MutableStateFlow("")
    val guestPhone   = MutableStateFlow("")
    val guestEmail   = MutableStateFlow("")
    val partySize    = MutableStateFlow(2)
    val selectedDate = MutableStateFlow("")
    val selectedTime = MutableStateFlow("")
    val selectedRoomId   = MutableStateFlow<String?>(null)
    val selectedTableId  = MutableStateFlow<String?>(null)
    val notes        = MutableStateFlow("")

    // ---- supporting data ----
    val rooms  = MutableStateFlow<List<Room>>(emptyList())
    val tables = MutableStateFlow<List<Table>>(emptyList())

    val uiState = MutableStateFlow<EditReservationUiState>(EditReservationUiState.Idle)

    // ----------------------------------------------------------------
    // Initialisation
    // ----------------------------------------------------------------

    fun prefill(reservation: Reservation) {
        originalReservation = reservation
        guestName.value   = reservation.guest_name
        guestPhone.value  = reservation.guest_phone  ?: ""
        guestEmail.value  = reservation.guest_email  ?: ""
        partySize.value   = reservation.party_size
        selectedDate.value = reservation.date
        selectedTime.value = reservation.time
        selectedRoomId.value  = reservation.room_id
        selectedTableId.value = reservation.table_id
        notes.value       = reservation.notes ?: ""

        viewModelScope.launch {
            rooms.value  = floorRepo.getRooms()
            tables.value = floorRepo.getAllTables()
        }
    }

    // ----------------------------------------------------------------
    // Dirty check: true only when at least one field differs
    // ----------------------------------------------------------------

    fun hasChanges(): Boolean {
        val orig = originalReservation ?: return false
        return guestName.value   != orig.guest_name         ||
               guestPhone.value  != (orig.guest_phone  ?: "") ||
               guestEmail.value  != (orig.guest_email  ?: "") ||
               partySize.value   != orig.party_size          ||
               selectedDate.value != orig.date               ||
               selectedTime.value != orig.time               ||
               selectedRoomId.value  != orig.room_id         ||
               selectedTableId.value != orig.table_id        ||
               notes.value       != (orig.notes ?: "")
    }

    // ----------------------------------------------------------------
    // Tables available for the selected room
    // ----------------------------------------------------------------

    fun tablesForRoom(): List<Table> =
        tables.value.filter { it.room_id == selectedRoomId.value }

    // ----------------------------------------------------------------
    // Save
    // ----------------------------------------------------------------

    fun save() {
        val orig = originalReservation ?: return
        if (!hasChanges()) return

        viewModelScope.launch {
            uiState.value = EditReservationUiState.Saving
            try {
                val fields = buildMap<String, String> {
                    if (guestName.value  != orig.guest_name)         put("guest_name",  guestName.value)
                    if (guestPhone.value != (orig.guest_phone ?: "")) put("guest_phone", guestPhone.value.ifBlank { "" })
                    if (guestEmail.value != (orig.guest_email ?: "")) put("guest_email", guestEmail.value.ifBlank { "" })
                    if (partySize.value  != orig.party_size)          put("party_size",  partySize.value.toString())
                    if (selectedDate.value != orig.date)              put("date",        selectedDate.value)
                    if (selectedTime.value != orig.time)              put("time",        selectedTime.value)
                    if (selectedRoomId.value  != orig.room_id)        put("room_id",     selectedRoomId.value  ?: "")
                    if (selectedTableId.value != orig.table_id)       put("table_id",    selectedTableId.value ?: "")
                    if (notes.value != (orig.notes ?: ""))            put("notes",       notes.value)
                }
                repo.updateReservationFields(orig.id, fields)
                uiState.value = EditReservationUiState.Success
            } catch (e: Exception) {
                val msg = when {
                    e.message?.contains("table_conflict") == true ->
                        "Mesa ya reservada en ese intervalo. Elige otra mesa."
                    else -> SafeErrors.userMessage(e, "Error al guardar")
                }
                uiState.value = EditReservationUiState.Error(msg)
            }
        }
    }

    fun resetState() {
        uiState.value = EditReservationUiState.Idle
    }
}
