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

    /** Salas/mesas could not be read: shown in the sheet with Reintentar (issue 24). */
    val catalogError = MutableStateFlow<String?>(null)

    /** Last save error, kept next to Guardar until the next attempt (issue 24). */
    val saveError = MutableStateFlow<String?>(null)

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
                catalogError.value = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                catalogError.value = CATALOG_ERROR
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
        if (uiState.value == ReservationUiState.Saving || uiState.value is ReservationUiState.Success) return
        saveError.value = null
        viewModelScope.launch {
            if (guestName.value.isBlank() || selectedDate.value.isEmpty() || selectedTime.value.isEmpty()) {
                fail("Faltan datos obligatorios")
                return@launch
            }
            if (!validDuration(durationMinutes.value)) {
                fail("La duración debe estar entre 15 y 720 minutos")
                return@launch
            }
            uiState.value = ReservationUiState.Saving
            try {
                val tableIds = selectedTableIds.value.distinct()
                val roomId = selectedRoomId.value.ifBlank { null }
                    ?: tables.value.find { it.id == tableIds.firstOrNull() }?.room_id
                val payload = ReservationPayload(
                    guest_name = guestName.value.trim(),
                    guest_phone = guestPhone.value.ifBlank { null },
                    party_size = partySize.value,
                    date = selectedDate.value,
                    time = selectedTime.value,
                    duration_minutes = durationMinutes.value,
                    // Varias mesas: el servidor valida que son del restaurante y de una sola sala y
                    // reutiliza o crea el grupo en la misma transacción que la reserva (#51).
                    table_id = tableIds.singleOrNull(),
                    table_ids = if (tableIds.size > 1) tableIds.sorted() else null,
                    expected_table_ids = if (tableIds.size > 1) tableIds.sorted() else null,
                    group_id = null,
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
                val next = when (outcome) {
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
                                outcome.message.contains("invalid_table") ||
                                    outcome.message.contains("invalid_room") ||
                                    outcome.message.contains("invalid_group") ->
                                    "Las mesas elegidas no son de una misma sala de este restaurante o ya no están activas. Actualiza el plano y vuelve a elegirlas."
                                outcome.message.contains("capacity") ->
                                    "Las mesas elegidas no tienen plazas para ese número de personas."
                                else -> "No se pudo guardar la reserva: ${outcome.message}"
                            }
                        )
                    }
                }
                if (next is ReservationUiState.Error) saveError.value = next.message
                uiState.value = next
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("No se pudo guardar la reserva. Revisa la conexión y vuelve a guardar.")
            }
        }
    }

    private fun fail(message: String) {
        saveError.value = message
        uiState.value = ReservationUiState.Error(message)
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

internal const val CATALOG_ERROR =
    "No se pudieron cargar las salas y mesas. Puedes guardar sin mesa o reintentar."

sealed class ReservationUiState {
    object Idle : ReservationUiState()
    object Saving : ReservationUiState()
    data class Success(val reconciled: Boolean = false) : ReservationUiState()
    /** 409: la clave ya creó una reserva con los datos anteriores. */
    data class KeyReused(val slot: String, val intentId: String) : ReservationUiState()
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
