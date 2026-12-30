package com.mesamanager.native_app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.RoomSetting
import com.mesamanager.native_app.data.model.ShiftSetting
import com.mesamanager.native_app.data.model.TableTypeSetting
import com.mesamanager.native_app.data.model.TenantSettings
import com.mesamanager.native_app.data.repository.AuthRepository
import com.mesamanager.native_app.data.repository.SettingsRepository
import com.mesamanager.native_app.data.repository.TenantSettingsUpdate
import com.mesamanager.native_app.ui.reportFailure
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class SettingsViewModel : ViewModel() {
    private val repo = SettingsRepository()
    private val auth = AuthRepository()

    val settings = MutableStateFlow<TenantSettings?>(null)
    val shifts = MutableStateFlow<List<ShiftSetting>>(emptyList())
    val rooms = MutableStateFlow<List<RoomSetting>>(emptyList())
    val tableTypes = MutableStateFlow<List<TableTypeSetting>>(emptyList())
    val isLoading = MutableStateFlow(false)
    val isSaving = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)
    val infoMessage = MutableStateFlow<String?>(null)

    val userEmail: String? get() = auth.currentUser()?.email

    private var loadJob: Job? = null

    /** User whose settings are on screen (issue 24: never show another session's data). */
    private var loadedFor: String? = null

    init {
        load()
    }

    fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            val user = auth.currentUser()?.id
            // Same user: keep what is on screen while reloading, so a failed read does
            // not hide the assistant name. Another user: drop everything first.
            if (!sameSession(loadedFor, user)) {
                settings.value = null
                shifts.value = emptyList()
                rooms.value = emptyList()
                tableTypes.value = emptyList()
            }
            loadedFor = user
            reportFailure({ errorMessage.value = "No se pudo leer la configuración del restaurante. Revisa la sesión y el acceso a Ajustes." }) {
                val read = repo.getSettings()
                if (auth.currentUser()?.id == user) settings.value = read
            }
            reportFailure({
                if (settings.value != null) errorMessage.value = "No se pudieron cargar los turnos, salas o tipos de mesa."
            }) {
                shifts.value = repo.getShifts()
                rooms.value = repo.getRooms()
                tableTypes.value = repo.getTableTypes()
            }
            isLoading.value = false
        }
    }

    fun clearMessages() {
        errorMessage.value = null
        infoMessage.value = null
    }

    /**
     * Saves only the fields of the calling section (QA C7). Fields left null are not sent
     * as values, so the server keeps whatever another screen (e.g. Bizum in Reservas)
     * stored meanwhile.
     */
    fun saveTenant(
        gracePeriodMinutes: Int? = null,
        assistantName: String? = null,
        bizumPhone: String? = null,
        bizumName: String? = null,
        onDone: () -> Unit = {},
    ) {
        val update = TenantSettingsUpdate(gracePeriodMinutes, assistantName, bizumPhone, bizumName)
        if (update.isEmpty()) return
        mutate("Ajustes guardados", onDone) {
            repo.updateTenantSettings(update)
            settings.value = repo.getSettings()
        }
    }

    fun saveShift(
        id: String?, name: String, start: String, end: String, days: Set<Int>, active: Boolean,
        onDone: () -> Unit,
    ) = mutate("Turno guardado", onDone) {
        repo.saveShift(id, name.trim(), start, end, days.toList(), active)
        shifts.value = repo.getShifts()
    }

    fun saveRoom(
        id: String?, name: String, description: String, width: Int, height: Int, color: String,
        onDone: () -> Unit,
    ) = mutate("Sala guardada", onDone) {
        repo.saveRoom(id, name.trim(), description.trim(), width, height, color)
        rooms.value = repo.getRooms()
    }

    fun saveTableType(
        id: String?, name: String, shape: String, capacity: Int, width: Int, height: Int, color: String,
        onDone: () -> Unit,
    ) = mutate("Tipo de mesa guardado", onDone) {
        repo.saveTableType(id, name.trim(), shape, capacity, width, height, color)
        tableTypes.value = repo.getTableTypes()
    }

    fun deleteTableType(id: String) = mutate("Tipo de mesa eliminado", {}) {
        repo.deleteTableType(id)
        tableTypes.value = repo.getTableTypes()
    }

    fun signOut() {
        viewModelScope.launch { runCatching { auth.signOut() } }
    }

    private fun mutate(success: String, onDone: () -> Unit, block: suspend () -> Unit) {
        if (isSaving.value) return
        viewModelScope.launch {
            isSaving.value = true
            clearMessages()
            var ok = false
            reportFailure({ errorMessage.value = "No se pudo guardar. Revisa los datos y la conexión." }) {
                block()
                ok = true
            }
            isSaving.value = false
            if (ok) {
                infoMessage.value = success
                onDone()
            }
        }
    }
}
