package com.mesamanager.native_app.ui.reservation

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationPayload
import com.mesamanager.native_app.data.repository.CreateOutcome
import com.mesamanager.native_app.data.repository.IdempotentCreator
import com.mesamanager.native_app.data.repository.KeyValueStore
import com.mesamanager.native_app.data.repository.ReservationIntents
import com.mesamanager.native_app.data.repository.ReservationRepository
import com.mesamanager.native_app.data.repository.validDuration
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

class ReservationViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = ReservationRepository()
    private val floorRepo = FloorRepository()

    // La clave del alta sobrevive a cerrar la hoja o la app hasta que el servidor confirma.
    private val intents = ReservationIntents(
        store = app.getSharedPreferences("reservation_intents", Context.MODE_PRIVATE).let { prefs ->
            object : KeyValueStore {
                override fun get(key: String) = prefs.getString(key, null)
                override fun put(key: String, value: String) { prefs.edit().putString(key, value).commit() }
                override fun remove(key: String) { prefs.edit().remove(key).commit() }
            }
        },
        now = { Clock.System.now().toString() },
    )
    private val creator = IdempotentCreator(repo::createReservationClassified, repo::findCreatedSince)

    val rooms = MutableStateFlow<List<Room>>(emptyList())
    val tables = MutableStateFlow<List<Table>>(emptyList())
    val shifts = MutableStateFlow<List<Shift>>(emptyList())

    val guestName = MutableStateFlow("")
    val guestPhone = MutableStateFlow("")
    val notes = MutableStateFlow("")
    val partySize = MutableStateFlow(2)
    val selectedDate = MutableStateFlow(
        Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    val selectedTime = MutableStateFlow("")
    val selectedRoomId = MutableStateFlow("")
    val selectedTableIds = MutableStateFlow<List<String>>(emptyList())
    val durationMinutes = MutableStateFlow(90)

    val uiState = MutableStateFlow<ReservationUiState>(ReservationUiState.Idle)

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            try {
                rooms.value = floorRepo.getRooms()
                tables.value = floorRepo.getAllTables()
                shifts.value = floorRepo.getShifts()
                val preselected = tables.value.find { it.id == selectedTableIds.value.firstOrNull() }
                if (selectedRoomId.value.isEmpty()) {
                    selectedRoomId.value = preselected?.room_id ?: rooms.value.firstOrNull()?.id.orEmpty()
                }
            } catch (_: Exception) {
                uiState.value = ReservationUiState.Error("No se pudieron cargar las mesas.")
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
        if (uiState.value == ReservationUiState.Saving || uiState.value is ReservationUiState.Success) return
        viewModelScope.launch {
            if (guestName.value.isBlank() || selectedDate.value.isEmpty() || selectedTime.value.isEmpty()) {
                uiState.value = ReservationUiState.Error("Faltan datos obligatorios")
                return@launch
            }
            if (!validDuration(durationMinutes.value)) {
                uiState.value = ReservationUiState.Error("La duración debe estar entre 15 y 720 minutos")
                return@launch
            }
            uiState.value = ReservationUiState.Saving
            try {
                val tableIds = selectedTableIds.value
                val roomId = selectedRoomId.value.ifBlank { null }
                // Varias mesas: grupo real (reutilizado si ya existe) en vez de reservar solo la primera.
                val groupId = if (tableIds.size > 1) {
                    val room = tables.value.find { it.id == tableIds[0] }?.room_id ?: roomId
                        ?: error("Sin sala para el grupo")
                    val label = tableIds.mapNotNull { id -> tables.value.find { it.id == id }?.label }.joinToString("+")
                    floorRepo.findOrCreateGroup(room, tableIds, label)
                } else null
                val payload = ReservationPayload(
                    guest_name = guestName.value.trim(),
                    guest_phone = guestPhone.value.ifBlank { null },
                    party_size = partySize.value,
                    date = selectedDate.value,
                    time = selectedTime.value,
                    duration_minutes = durationMinutes.value,
                    table_id = if (groupId == null) tableIds.firstOrNull() else null,
                    group_id = groupId,
                    room_id = roomId,
                    notes = notes.value.ifBlank { null },
                )
                val actor = SupabaseClient.client.auth.currentUserOrNull()?.id ?: "anon"
                val slot = intents.slot(actor, "android-sheet")
                val claimed = intents.claim(slot, payload)
                val outcome = creator.create(
                    payload,
                    claimed.intent,
                    previous = if (claimed.resumed) claimed.intent.body else null,
                )
                uiState.value = when (outcome) {
                    is CreateOutcome.Created -> {
                        // Liberar antes de cualquier aviso para no repetirlo en otro intento.
                        intents.release(slot, claimed.intent.id)
                        guestName.value = ""
                        guestPhone.value = ""
                        notes.value = ""
                        ReservationUiState.Success(reconciled = outcome.reconciled)
                    }
                    CreateOutcome.KeyReused -> ReservationUiState.KeyReused(slot, claimed.intent.id)
                    CreateOutcome.TableConflict -> {
                        intents.release(slot, claimed.intent.id)
                        ReservationUiState.Error("Mesa ya reservada en ese intervalo. Elige otra mesa.")
                    }
                    is CreateOutcome.Failed -> {
                        if (!outcome.retryable) intents.release(slot, claimed.intent.id)
                        ReservationUiState.Error(
                            when {
                                // La clave se conserva: el siguiente Guardar comprueba antes de enviar.
                                outcome.unverified -> "No se ha podido comprobar si la reserva se guardó y no se ha vuelto a enviar para no duplicarla. Revisa las reservas cuando vuelva la conexión o pulsa Guardar de nuevo."
                                outcome.retryable -> "Sin conexión: no se pudo confirmar el alta. Pulsa Guardar de nuevo; no se duplicará."
                                else -> "No se pudo guardar la reserva: ${outcome.message}"
                            }
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState.value = ReservationUiState.Error("No se pudo unir las mesas. Revisa la conexión y vuelve a guardar.")
            }
        }
    }

    /** Tras un 409 el usuario decide descartar la clave y empezar un alta nueva. */
    fun discardPendingIntent(slot: String, id: String) {
        intents.release(slot, id)
        uiState.value = ReservationUiState.Idle
    }

    fun resetState() {
        uiState.value = ReservationUiState.Idle
    }
}

sealed class ReservationUiState {
    object Idle : ReservationUiState()
    object Saving : ReservationUiState()
    data class Success(val reconciled: Boolean = false) : ReservationUiState()
    /** 409: la clave ya creó una reserva con los datos anteriores. */
    data class KeyReused(val slot: String, val intentId: String) : ReservationUiState()
    data class Error(val message: String) : ReservationUiState()
}
