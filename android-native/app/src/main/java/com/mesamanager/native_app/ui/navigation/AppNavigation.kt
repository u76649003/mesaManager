package com.mesamanager.native_app.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.TableRestaurant
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.ui.agenda.AgendaScreen
import com.mesamanager.native_app.ui.auth.LoginScreen
import com.mesamanager.native_app.ui.service.ServiceScreen
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus

sealed class Screen(val route: String, val label: String) {
    object Login : Screen("login", "Login")
    object Service : Screen("service", "Servicio")
    object Agenda : Screen("agenda", "Agenda")
    object More : Screen("more", "Más")
}

@Composable
fun AppNavigation() {
    val navController = rememberNavController()
    val sessionStatus by SupabaseClient.client.auth.sessionStatus.collectAsState()
    val isLoggedIn = sessionStatus is SessionStatus.Authenticated

    LaunchedEffect(isLoggedIn) {
        if (!isLoggedIn) {
            navController.navigate(Screen.Login.route) {
                popUpTo(0) { inclusive = true }
            }
        }
    }

    val bottomNavItems = listOf(
        Triple(Screen.Service.route, Screen.Service.label, Icons.Default.TableRestaurant),
        Triple(Screen.Agenda.route, Screen.Agenda.label, Icons.Default.CalendarMonth),
        Triple(Screen.More.route, Screen.More.label, Icons.Default.MoreHoriz),
    )

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val showBottomBar = currentDestination?.route != Screen.Login.route

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    bottomNavItems.forEach { (route, label, icon) ->
                        NavigationBarItem(
                            icon = { Icon(icon, contentDescription = label) },
                            label = { Text(label) },
                            selected = currentDestination?.hierarchy?.any { it.route == route } == true,
                            onClick = {
                                navController.navigate(route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = if (isLoggedIn) Screen.Service.route else Screen.Login.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Screen.Login.route) {
                LoginScreen(
                    onLoginSuccess = {
                        navController.navigate(Screen.Service.route) {
                            popUpTo(Screen.Login.route) { inclusive = true }
                        }
                    },
                )
            }
            composable(Screen.Service.route) {
                ServiceScreen()
            }
            composable(Screen.Agenda.route) {
                AgendaScreen(
                    onNavigateToService = {
                        navController.navigate(Screen.Service.route) {
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(Screen.More.route) {
                MoreScreen()
            }
        }
    }
}

@Composable
fun MoreScreen() {
    Surface {
        Text(
            text = "Más opciones",
            modifier = Modifier.padding(16.dp),
        )
    }
}
