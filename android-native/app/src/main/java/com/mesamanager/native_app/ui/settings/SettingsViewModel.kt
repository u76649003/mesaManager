package com.mesamanager.native_app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.RoomSetting
import com.mesamanager.native_app.data.model.ShiftSetting
import com.mesamanager.native_app.data.model.TableTypeSetting
import com.mesamanager.native_app.data.model.TenantSettings
import com.mesamanager.native_app.data.repository.AuthRepository
import com.mesamanager.native_app.data.repository.SettingsRepository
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

    init {
        load()
    }

    fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            reportFailure({ errorMessage.value = "No se pudieron cargar los ajustes. Comprueba la conexión." }) {
                settings.value = repo.getSettings()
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

    /** Tenant-wide fields are saved together (ui_update_tenant_settings), like the web form. */
    fun saveTenant(
        gracePeriodMinutes: Int? = null,
        assistantName: String? = null,
        bizumPhone: String? = null,
        bizumName: String? = null,
        onDone: () -> Unit = {},
    ) {
        val current = settings.value ?: return
        mutate("Ajustes guardados", onDone) {
            repo.updateTenantSettings(
                gracePeriodMinutes = gracePeriodMinutes ?: current.grace_period_minutes,
                assistantName = assistantName ?: current.assistant_name.orEmpty(),
                bizumPhone = bizumPhone ?: current.bizum_phone.orEmpty(),
                bizumName = bizumName ?: current.bizum_name.orEmpty(),
            )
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
