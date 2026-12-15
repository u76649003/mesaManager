package com.mesamanager.native_app.ui.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.ui.agenda.AgendaScreen
import com.mesamanager.native_app.ui.auth.LoginScreen
import com.mesamanager.native_app.ui.equipo.EquipoScreen
import com.mesamanager.native_app.ui.hablar.HablarScreen
import com.mesamanager.native_app.ui.service.DelayAlertsScreen
import com.mesamanager.native_app.ui.service.ServiceScreen
import com.mesamanager.native_app.ui.settings.ModelSettingsScreen
import com.mesamanager.native_app.ui.theme.Green800
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus

sealed class Screen(val route: String, val label: String, val icon: ImageVector) {
    object Login : Screen("login", "Login", Icons.Default.Lock)
    object Service : Screen("service", "Servicio", Icons.Default.TableRestaurant)
    object Agenda : Screen("agenda", "Agenda", Icons.Default.CalendarMonth)
    object Equipo : Screen("equipo", "Equipo", Icons.Default.Group)
    object Hablar : Screen("hablar", "Hablar", Icons.Default.Mic)
    object ModelSettings : Screen("model_settings", "Config IA", Icons.Default.SmartToy)
    object DelayAlerts : Screen("delay_alerts", "Alertas", Icons.Default.NotificationsActive)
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

    val mainNavItems = listOf(Screen.Service, Screen.Agenda, Screen.Equipo, Screen.Hablar)

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val showNav = currentDestination?.route != Screen.Login.route

    // Tablet detection: width >= 600dp shows NavigationRail
    val configuration = LocalConfiguration.current
    val isTablet = configuration.screenWidthDp >= 600

    if (isTablet && showNav) {
        // Tablet layout: NavigationRail on left + content
        Row(modifier = Modifier.fillMaxSize()) {
            NavigationRail(
                containerColor = Green800,
                contentColor = Color.White,
            ) {
                Spacer(Modifier.height(8.dp))
                mainNavItems.forEach { screen ->
                    val isSelected = currentDestination?.hierarchy?.any { it.route == screen.route } == true
                    NavigationRailItem(
                        icon = { Icon(screen.icon, contentDescription = screen.label) },
                        label = { Text(screen.label, fontSize = 10.sp) },
                        selected = isSelected,
                        onClick = {
                            navController.navigate(screen.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = Green800,
                            selectedTextColor = Color.White,
                            indicatorColor = Color.White,
                            unselectedIconColor = Color.White.copy(alpha = 0.7f),
                            unselectedTextColor = Color.White.copy(alpha = 0.7f),
                        ),
                    )
                }
            }

            NavHost(
                navController = navController,
                startDestination = if (isLoggedIn) Screen.Service.route else Screen.Login.route,
                modifier = Modifier.weight(1f),
            ) {
                composable(Screen.Login.route) {
                    LoginScreen(onLoginSuccess = {
                        navController.navigate(Screen.Service.route) {
                            popUpTo(Screen.Login.route) { inclusive = true }
                        }
                    })
                }
                composable(Screen.Service.route) {
                    ServiceScreen(onNavigateToAlerts = {
                        navController.navigate(Screen.DelayAlerts.route)
                    })
                }
                composable(Screen.Agenda.route) {
                    AgendaScreen(onNavigateToService = {
                        navController.navigate(Screen.Service.route) { launchSingleTop = true }
                    })
                }
                composable(Screen.Equipo.route) { EquipoScreen() }
                composable(Screen.Hablar.route) {
                    HablarScreen(onOpenSettings = {
                        navController.navigate(Screen.ModelSettings.route)
                    })
                }
                composable(Screen.ModelSettings.route) {
                    ModelSettingsScreen(onBack = { navController.popBackStack() })
                }
                composable(Screen.DelayAlerts.route) {
                    DelayAlertsScreen(onBack = { navController.popBackStack() })
                }
            }
        }
    } else {
        // Mobile layout: NavigationBar at bottom
        Scaffold(
            bottomBar = {
                if (showNav) {
                    NavigationBar {
                        mainNavItems.forEach { screen ->
                            NavigationBarItem(
                                icon = { Icon(screen.icon, contentDescription = screen.label) },
                                label = { Text(screen.label) },
                                selected = currentDestination?.hierarchy?.any { it.route == screen.route } == true,
                                onClick = {
                                    navController.navigate(screen.route) {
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
                    LoginScreen(onLoginSuccess = {
                        navController.navigate(Screen.Service.route) {
                            popUpTo(Screen.Login.route) { inclusive = true }
                        }
                    })
                }
                composable(Screen.Service.route) {
                    ServiceScreen(onNavigateToAlerts = {
                        navController.navigate(Screen.DelayAlerts.route)
                    })
                }
                composable(Screen.Agenda.route) {
                    AgendaScreen(onNavigateToService = {
                        navController.navigate(Screen.Service.route) { launchSingleTop = true }
                    })
                }
                composable(Screen.Equipo.route) { EquipoScreen() }
                composable(Screen.Hablar.route) {
                    HablarScreen(onOpenSettings = {
                        navController.navigate(Screen.ModelSettings.route)
                    })
                }
                composable(Screen.ModelSettings.route) {
                    ModelSettingsScreen(onBack = { navController.popBackStack() })
                }
                composable(Screen.DelayAlerts.route) {
                    DelayAlertsScreen(onBack = { navController.popBackStack() })
                }
            }
        }
    }
}


