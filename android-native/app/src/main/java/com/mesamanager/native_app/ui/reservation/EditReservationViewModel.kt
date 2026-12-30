package com.mesamanager.native_app.ui.reservation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.EditFailure
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

sealed class EditOutcome {
    data class Saved(val reservation: Reservation) : EditOutcome()
    object NoChanges : EditOutcome()
    data class Conflict(val keys: Set<String>, val latest: Reservation, val latestTables: OriginalTables) : EditOutcome()
    data class Failed(val message: String) : EditOutcome()
}

/**
 * Guardado de una edición, sin Android ni supabase-kt para poder probarlo.
 * 1) p_data con solo lo cambiado; 2) relectura y comprobación de cambios ajenos;
 * 3) ui_update_reservation. [force] envía aunque otra persona haya cambiado los mismos campos.
 */
class ReservationEditor(
    private val read: suspend (String) -> Reservation?,
    private val update: suspend (String, JsonObject) -> Reservation,
) {
    suspend fun save(
        base: Reservation,
        baseTables: OriginalTables,
        form: EditForm,
        roomOf: (String) -> String?,
        groupMembers: Map<String, List<String>>?,
        force: Boolean = false,
    ): EditOutcome {
        editBlockedReason(form)?.let { return EditOutcome.Failed(it) }
        val data = buildEditData(base, baseTables, form, roomOf)
        if (data.isEmpty()) return EditOutcome.NoChanges

        val latest = try {
            read(base.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Sin relectura no se envía: no se sabe si otra persona la ha cambiado.
            return EditOutcome.Failed(EDIT_OFFLINE)
        } ?: return EditOutcome.Failed("La reserva ya no existe o no tienes permiso para verla.")

        val latestTables = originalTables(latest, groupMembers)
        when (val check = checkBeforeSave(base, baseTables, latest, latestTables, changedKeys(base, baseTables, form))) {
            is EditCheck.NotEditable -> return EditOutcome.Failed(notEditableMessage(check.status))
            is EditCheck.Conflict -> if (!force) return EditOutcome.Conflict(check.keys, latest, latestTables)
            EditCheck.Proceed -> Unit
        }

        return try {
            EditOutcome.Saved(update(base.id, data))
        } catch (e: CancellationException) {
            throw e
        } catch (e: EditFailure) {
            EditOutcome.Failed(updateErrorMessage(e.statusCode, e.message, e.isNetwork))
        } catch (e: Exception) {
            EditOutcome.Failed(updateErrorMessage(null, e.message, isNetwork = false).let {
                if (it == EDIT_OFFLINE) "No se pudo actualizar la reserva. Vuelve a intentarlo." else it
            })
        }
    }
}

sealed class EditUiState {
    object Idle : EditUiState()
    object Saving : EditUiState()
    data class Saved(val reservation: Reservation) : EditUiState()
    data class Conflict(val message: String) : EditUiState()
}

class EditReservationViewModel : ViewModel() {
    private val repo = ReservationRepository()
    private val floorRepo = FloorRepository()
    private val editor = ReservationEditor(repo::getReservation, repo::updateReservation)

    val rooms = MutableStateFlow<List<Room>>(emptyList())
    /** null: catálogo no cargado (no se puede cambiar de mesa, pero se conservan las actuales). */
    val tables = MutableStateFlow<List<Table>?>(null)
    val catalogError = MutableStateFlow<String?>(null)

    val form = MutableStateFlow<EditForm?>(null)
    val selectedRoomId = MutableStateFlow("")
    val uiState = MutableStateFlow<EditUiState>(EditUiState.Idle)
    val saveError = MutableStateFlow<String?>(null)

    private var base: Reservation? = null
    private var baseTables: OriginalTables = OriginalTables.Unknown
    private var groupMembers: Map<String, List<String>>? = null
    private var conflictLatest: Pair<Reservation, OriginalTables>? = null

    val original: Reservation? get() = base
    val originalTables: OriginalTables get() = baseTables

    fun start(reservation: Reservation, members: Map<String, List<String>>?) {
        if (base?.id == reservation.id) return
        groupMembers = members
        reset(reservation, originalTables(reservation, members))
        loadCatalog()
    }

    private fun reset(reservation: Reservation, tablesNow: OriginalTables) {
        base = reservation
        baseTables = tablesNow
        form.value = EditForm.from(reservation, tablesNow)
        selectedRoomId.value = reservation.room_id.orEmpty()
        tables.value?.let { syncRoom(it) }
    }

    fun loadCatalog() {
        viewModelScope.launch {
            try {
                rooms.value = floorRepo.getRooms()
                val loaded = floorRepo.getReservationTables()
                tables.value = loaded
                syncRoom(loaded)
                catalogError.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                catalogError.value = "No se pudieron cargar las mesas. Puedes editar los demás datos; las mesas actuales se conservan."
            }
        }
    }

    private fun syncRoom(loaded: List<Table>) {
        val first = form.value?.tableIds?.firstNotNullOfOrNull { id -> loaded.find { it.id == id } }
        if (first != null) selectedRoomId.value = first.room_id
        else if (selectedRoomId.value.isEmpty()) selectedRoomId.value = rooms.value.firstOrNull()?.id.orEmpty()
    }

    fun canEditTables(): Boolean =
        base?.status in TABLE_EDITABLE_STATUSES && baseTables is OriginalTables.Known && tables.value != null

    fun edit(transform: (EditForm) -> EditForm) {
        form.value = form.value?.let(transform)
        saveError.value = null
    }

    fun selectRoom(id: String) {
        selectedRoomId.value = id
    }

    /** Las mesas que no están en el catálogo (p. ej. inactivas) se conservan hasta "Quitar mesas". */
    fun toggleTable(id: String) {
        if (!canEditTables()) return
        val catalog = tables.value ?: return
        val table = catalog.find { it.id == id } ?: return
        edit { f ->
            val current = f.tableIds ?: return@edit f
            val next = when {
                id in current -> current - id
                // Una sola sala por reserva, como en el alta: otra sala empieza una selección nueva.
                current.mapNotNull { c -> catalog.find { it.id == c } }.any { it.room_id != table.room_id } -> listOf(id)
                else -> current + id
            }
            f.copy(tableIds = next)
        }
    }

    fun clearTables() {
        if (!canEditTables()) return
        edit { it.copy(tableIds = emptyList()) }
    }

    fun save(force: Boolean = false) {
        val reservation = base ?: return
        val current = form.value ?: return
        if (uiState.value == EditUiState.Saving) return
        saveError.value = null
        uiState.value = EditUiState.Saving
        viewModelScope.launch {
            val catalog = tables.value.orEmpty()
            val outcome = editor.save(
                reservation, baseTables, current,
                roomOf = { id -> catalog.find { it.id == id }?.room_id },
                groupMembers = groupMembers,
                force = force,
            )
            uiState.value = when (outcome) {
                is EditOutcome.Saved -> EditUiState.Saved(outcome.reservation)
                EditOutcome.NoChanges -> {
                    saveError.value = "No hay cambios que guardar."
                    EditUiState.Idle
                }
                is EditOutcome.Conflict -> {
                    conflictLatest = outcome.latest to outcome.latestTables
                    EditUiState.Conflict(conflictMessage(outcome.keys))
                }
                is EditOutcome.Failed -> {
                    saveError.value = outcome.message
                    EditUiState.Idle
                }
            }
        }
    }

    /** Tras un conflicto: descarta lo escrito y muestra la reserva como está ahora. */
    fun useLatest() {
        conflictLatest?.let { (latest, latestTables) -> reset(latest, latestTables) }
        conflictLatest = null
        uiState.value = EditUiState.Idle
        saveError.value = "Se han cargado los datos actuales de la reserva."
    }

    /**
     * Al cerrar la hoja (guardada o no) se olvida el borrador: la próxima vez se parte de la
     * reserva recién cargada, no de una base antigua, y no se arrastra un estado Saved.
     */
    fun close() {
        base = null
        baseTables = OriginalTables.Unknown
        conflictLatest = null
        form.value = null
        saveError.value = null
        uiState.value = EditUiState.Idle
    }

    fun dismissConflict() {
        uiState.value = EditUiState.Idle
    }
}
