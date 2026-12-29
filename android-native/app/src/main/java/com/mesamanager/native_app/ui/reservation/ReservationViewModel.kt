package com.mesamanager.native_app.ui.reservation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationPayload
import com.mesamanager.native_app.data.repository.ReservationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

class ReservationViewModel : ViewModel() {
    private val repo = ReservationRepository()
    val reservationConflict = repo.conflict
    private val floorRepo = FloorRepository()

    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val tables = MutableStateFlow<List<Table>>(emptyList())
    val shifts = MutableStateFlow<List<Shift>>(emptyList())

    val guestName = MutableStateFlow("")
    val guestPhone = MutableStateFlow("")
    val notes = MutableStateFlow("")
    val duration = MutableStateFlow("90")
    val partySize = MutableStateFlow(2)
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
            try {
                rooms.value = floorRepo.getRooms()
                tables.value = floorRepo.getReservationTables()
                selectTables(selectedTableIds.value)
                shifts.value = floorRepo.getShifts()
            } catch (_: Exception) {
                uiState.value = ReservationUiState.Error("No se pudieron cargar las mesas.")
            }
        }
    }

    fun prefill(date: String, tableIds: List<String> = emptyList()) {
        selectedDate.value = date
        selectTables(tableIds)
    }

    fun selectRoom(id: String) {
        val next = TableSelection(selectedRoomId.value, selectedTableIds.value, partySize.value).inRoom(id)
        selectedRoomId.value = next.room
        selectedTableIds.value = next.ids
    }

    private fun selectTables(ids: List<String>) {
        if (tables.value.isEmpty()) {
            selectedTableIds.value = ids
            if (selectedRoomId.value.isEmpty()) selectedRoomId.value = rooms.value.firstOrNull()?.id.orEmpty()
            return
        }
        val selection = resolveTables(tables.value, ids, selectedRoomId.value.ifEmpty {
            rooms.value.firstOrNull()?.id.orEmpty()
        }, partySize.value)
        selectedRoomId.value = selection.room
        selectedTableIds.value = selection.ids
        partySize.value = selection.people
    }

    fun toggleTable(id: String) {
        val current = selectedTableIds.value
        selectTables(if (id in current) current - id else current + id)
    }

    fun save() {
        if (uiState.value == ReservationUiState.Saving || uiState.value == ReservationUiState.Success) return
        viewModelScope.launch {
            if (guestName.value.isBlank() || selectedDate.value.isEmpty() || selectedTime.value.isEmpty()) {
                uiState.value = ReservationUiState.Error("Faltan datos obligatorios")
                return@launch
            }
            uiState.value = ReservationUiState.Saving
            try {
                val minutes = duration.value.toIntOrNull() ?: 0
                if (minutes !in 15..720) {
                    uiState.value = ReservationUiState.Error("Indica entre 15 y 720 minutos.")
                    return@launch
                }
                val ids = selectedTableIds.value
                val payload = ReservationPayload(
                    guest_name = guestName.value,
                    duration_minutes = minutes,
                    guest_phone = guestPhone.value.ifBlank { null },
                    party_size = partySize.value,
                    date = selectedDate.value,
                    time = selectedTime.value,
                    table_id = ids.singleOrNull(),
                    room_id = selectedRoomId.value.ifBlank { null },
                    notes = notes.value.ifBlank { null },
                )
                // Varias mesas: se reutiliza el grupo activo con exactamente esas mesas o, si no
                // existe, el servidor lo crea en la misma transacción a partir de table_ids.
                val group = if (ids.size > 1) {
                    floorRepo.reservationGroups(payload.room_id.orEmpty()).firstOrNull { it.matches(ids) }
                } else null
                val sorted = ids.sorted()
                repo.createReservation(
                    payload.copy(group_id = group?.id, table_ids = sorted, expected_table_ids = sorted)
                )
                guestName.value = ""
                guestPhone.value = ""
                notes.value = ""
                uiState.value = ReservationUiState.Success
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = when {
                    e.message?.contains("table_conflict") == true ->
                        "Mesa ya reservada en ese intervalo. Elige otra mesa."
                    e.message?.contains("allocation_changed") == true -> "El grupo ha cambiado. Recarga el plano."
                    e.message?.contains("capacity") == true -> "No hay plazas suficientes. Recarga las mesas."
                    e.message?.contains("invalid_table") == true ||
                        e.message?.contains("invalid_room") == true ||
                        e.message?.contains("invalid_group") == true ->
                        "Las mesas elegidas ya no están disponibles en esta sala. Recarga el plano."
                    else -> "No se pudo confirmar el alta. Consulta la agenda antes de repetirla."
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

internal val Table.places: Int get() = capacity ?: table_type?.capacity ?: 4

internal data class TableSelection(val room: String, val ids: List<String>, val people: Int) {
    fun inRoom(id: String) = if (room == id) this else copy(room = id, ids = emptyList())
}

internal fun resolveTables(tables: List<Table>, ids: List<String>, room: String, people: Int): TableSelection {
    val byId = tables.associateBy { it.id }
    val selected = ids.distinct().mapNotNull(byId::get)
    val zone = selected.firstOrNull()?.room_id ?: room
    val inZone = selected.filter { it.room_id == zone }
    val capacity = inZone.sumOf { it.places }
    return TableSelection(zone, inZone.map { it.id }, if (capacity > 0) capacity else people)
}
