package com.mesamanager.native_app.ui.auth

import com.mesamanager.native_app.util.SafeErrors

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.data.repository.AuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class LoginViewModel : ViewModel() {
    private val repo = AuthRepository()
    val uiState = MutableStateFlow<LoginUiState>(LoginUiState.Idle)

    fun signIn(email: String, password: String) {
        viewModelScope.launch {
            uiState.value = LoginUiState.Loading
            try {
                repo.signIn(email, password)
                uiState.value = LoginUiState.Success
            } catch (e: Exception) {
                uiState.value = LoginUiState.Error(SafeErrors.userMessage(e, "Error al iniciar sesión"))
            }
        }
    }
}

sealed class LoginUiState {
    object Idle : LoginUiState()
    object Loading : LoginUiState()
    object Success : LoginUiState()
    data class Error(val message: String) : LoginUiState()
}
