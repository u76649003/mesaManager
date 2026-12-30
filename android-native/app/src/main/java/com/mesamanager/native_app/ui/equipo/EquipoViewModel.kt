package com.mesamanager.native_app.ui.equipo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Waiter
import com.mesamanager.native_app.data.repository.SettingsRepository
import com.mesamanager.native_app.data.repository.WaiterRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class EquipoViewModel : ViewModel() {
    private val repo = WaiterRepository()
    private val settingsRepo = SettingsRepository()

    /** Every waiter, active or not; the screen applies [filter] (issue #27, P3). */
    val waiters = MutableStateFlow<List<Waiter>>(emptyList())
    val filter = MutableStateFlow(WaiterFilter.ACTIVE)
    val isLoading = MutableStateFlow(false)
    val isSaving = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)
    val infoMessage = MutableStateFlow<String?>(null)
    val showForm = MutableStateFlow(false)
    val editingWaiter = MutableStateFlow<Waiter?>(null)

    /** Role from ui_get_settings: owner/manager manage waiters, others read (issue #36). */
    val role = MutableStateFlow<String?>(null)
    val roleError = MutableStateFlow(false)

    private val canManage get() = canManageWaiters(role.value)

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            try {
                waiters.value = repo.getAllWaiters()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage.value = "No se pudo cargar el equipo. Vuelve a intentarlo."
            }
            try {
                role.value = settingsRepo.getSettings().role
                roleError.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Unknown role: read-only, never assume the user may write.
                role.value = null
                roleError.value = true
            }
            isLoading.value = false
        }
    }

    fun selectFilter(value: WaiterFilter) {
        filter.value = value
    }

    fun showCreate() {
        if (!canManage) return
        editingWaiter.value = null
        errorMessage.value = null
        showForm.value = true
    }

    fun showEdit(waiter: Waiter) {
        if (!canManage) return
        editingWaiter.value = waiter
        errorMessage.value = null
        showForm.value = true
    }

    fun dismissForm() {
        showForm.value = false
        editingWaiter.value = null
        errorMessage.value = null
    }

    fun save(name: String, phone: String?, email: String?, color: String) {
        val existing = editingWaiter.value
        write(if (existing == null) "Camarero dado de alta" else "Cambios guardados") {
            if (existing == null) {
                repo.createWaiter(
                    Waiter(
                        name = name,
                        phone = phone?.takeIf { it.isNotBlank() },
                        email = email?.takeIf { it.isNotBlank() },
                        color = color,
                    )
                )
            } else {
                repo.updateWaiter(
                    id = existing.id,
                    name = name,
                    phone = phone?.takeIf { it.isNotBlank() },
                    email = email?.takeIf { it.isNotBlank() },
                    color = color,
                )
            }
        }
    }

    /** Baja (is_active = false) or reactivation; reservations keep their waiter. */
    fun setActive(waiter: Waiter, active: Boolean) =
        write(if (active) "${waiter.name} reactivado" else "${waiter.name} dado de baja") {
            repo.setActive(waiter.id, active)
        }

    /** Permanent delete, offered only for inactive waiters. */
    fun deletePermanently(waiter: Waiter) {
        if (waiter.is_active) return
        write("${waiter.name} eliminado") { repo.deletePermanently(waiter.id) }
    }

    /** Runs a write, keeps the form open with the error on failure and reloads on success. */
    private fun write(success: String, block: suspend () -> Unit) {
        if (!canManage || isSaving.value) return
        viewModelScope.launch {
            isSaving.value = true
            errorMessage.value = null
            try {
                block()
            } catch (e: CancellationException) {
                isSaving.value = false
                throw e
            } catch (e: Exception) {
                errorMessage.value = waiterErrorMessage(e)
                isSaving.value = false
                return@launch
            }
            showForm.value = false
            editingWaiter.value = null
            infoMessage.value = success
            try {
                waiters.value = repo.getAllWaiters()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                infoMessage.value = "$success. No se pudo actualizar la lista; vuelve a abrir Equipo."
            } finally {
                isSaving.value = false
            }
        }
    }
}
