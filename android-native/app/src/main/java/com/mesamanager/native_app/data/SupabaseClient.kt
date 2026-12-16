package com.mesamanager.native_app.data

import com.mesamanager.native_app.BuildConfig
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.logging.LogLevel
import io.github.jan.supabase.realtime.Realtime

object SupabaseClient {
    lateinit var client: io.github.jan.supabase.SupabaseClient
        private set

    fun init() {
        client = createSupabaseClient(
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseKey = BuildConfig.SUPABASE_ANON_KEY
        ) {
            // supabase-kt logs failed requests including their headers (Authorization: Bearer,
            // apikey). Keep its internal logger silent; the app logs redacted errors via SafeErrors.
            defaultLogLevel = LogLevel.NONE
            install(Auth)
            install(Postgrest)
            install(Realtime)
        }
    }
}
