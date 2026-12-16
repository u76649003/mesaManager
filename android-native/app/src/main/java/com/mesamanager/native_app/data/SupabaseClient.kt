package com.mesamanager.native_app.data

import com.mesamanager.native_app.BuildConfig
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.realtime.Realtime

object SupabaseClient {
    lateinit var client: io.github.jan.supabase.SupabaseClient
        private set

    fun init() {
        client = createSupabaseClient(
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseKey = BuildConfig.SUPABASE_ANON_KEY
        ) {
            defaultLogLevel = io.github.jan.supabase.logging.LogLevel.NONE
            install(Auth)
            install(Postgrest)
            install(Realtime)
        }
    }
}
