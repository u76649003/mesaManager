package com.mesamanager.native_app.ui.equipo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Waiter
import com.mesamanager.native_app.data.repository.WaiterRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class EquipoViewModel : ViewModel() {
    private val repo = WaiterRepository()

    /** Every waiter, active or not; the screen applies [filter] (issue #27, P3). */
    val waiters = MutableStateFlow<List<Waiter>>(emptyList())
    val filter = MutableStateFlow(WaiterFilter.ACTIVE)
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)
    val showForm = MutableStateFlow(false)
    val editingWaiter = MutableStateFlow<Waiter?>(null)

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            try {
                waiters.value = repo.getAllWaiters()
            } catch (e: Exception) {
                errorMessage.value = "No se pudo completar la operación. Vuelve a intentarlo."
            } finally {
                isLoading.value = false
            }
        }
    }

    fun selectFilter(value: WaiterFilter) {
        filter.value = value
    }

    fun showCreate() {
        errorMessage.value = null
        editingWaiter.value = null
        showForm.value = true
    }

    fun showEdit(waiter: Waiter) {
        errorMessage.value = null
        editingWaiter.value = waiter
        showForm.value = true
    }

    fun dismissForm() {
        showForm.value = false
        editingWaiter.value = null
    }

    fun save(name: String, phone: String?, email: String?, color: String) {
        viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            try {
                val existing = editingWaiter.value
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
                dismissForm()
                load()
            } catch (e: Exception) {
                errorMessage.value = "No se pudo completar la operación. Vuelve a intentarlo."
                isLoading.value = false
            }
        }
    }

    fun delete(id: String) = setActive(id, false)

    fun reactivate(id: String) = setActive(id, true)

    private fun setActive(id: String, active: Boolean) {
        viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            try {
                repo.setActive(id, active)
                dismissForm()
                load()
            } catch (e: Exception) {
                errorMessage.value = "No se pudo completar la operación. Vuelve a intentarlo."
                isLoading.value = false
            }
        }
    }
}
