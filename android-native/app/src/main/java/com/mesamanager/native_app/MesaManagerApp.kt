package com.mesamanager.native_app

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.mesamanager.native_app.ai.ModelProvisioner
import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.ui.navigation.AppNavigation
import com.mesamanager.native_app.ui.theme.MesaManagerTheme

class MesaManagerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SupabaseClient.init()
        com.mesamanager.native_app.data.repository.ReservationRepository.init(this)
        // AND-006: locate / install the on-device assistant model in the background.
        ModelProvisioner.start(this)
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MesaManagerTheme {
                AppNavigation()
            }
        }
    }
}
