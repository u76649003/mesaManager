package com.mesamanager.native_app.ui.agenda

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.repository.ReservationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

class AgendaViewModel : ViewModel() {
    private val reservationRepo = ReservationRepository()

    val selectedDate = MutableStateFlow(
        Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()
    )
    val reservations = MutableStateFlow<List<Reservation>>(emptyList())
    val isLoading = MutableStateFlow(false)
    val errorMessage = MutableStateFlow<String?>(null)

    init {
        loadReservations()
    }

    fun setDate(date: String) {
        selectedDate.value = date
        loadReservations()
    }

    fun loadReservations() {
        viewModelScope.launch {
            isLoading.value = true
            errorMessage.value = null
            try {
                reservations.value = reservationRepo.getReservationsByDate(selectedDate.value)
            } catch (e: Exception) {
                errorMessage.value = e.message
            } finally {
                isLoading.value = false
            }
        }
    }

    fun refreshAfterCreate() {
        loadReservations()
    }
}
