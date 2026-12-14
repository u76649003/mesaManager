package com.mesamanager.native_app

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.ui.navigation.AppNavigation
import com.mesamanager.native_app.ui.theme.MesaManagerTheme

class MesaManagerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SupabaseClient.init()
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
