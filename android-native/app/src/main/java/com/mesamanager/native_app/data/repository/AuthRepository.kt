package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email

class AuthRepository {
    private val auth = SupabaseClient.client.auth

    suspend fun signIn(email: String, password: String) =
        auth.signInWith(Email) {
            this.email = email
            this.password = password
        }

    suspend fun signOut() = auth.signOut()

    fun currentUser() = auth.currentUserOrNull()

    fun sessionFlow() = auth.sessionStatus
}
