package com.mesamanager.native_app.ui.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mesamanager.native_app.data.SupabaseClient
import com.mesamanager.native_app.ui.agenda.AgendaScreen
import com.mesamanager.native_app.ui.auth.LoginScreen
import com.mesamanager.native_app.ui.equipo.EquipoScreen
import com.mesamanager.native_app.ui.hablar.HablarScreen
import com.mesamanager.native_app.ui.service.ServiceScreen
import com.mesamanager.native_app.ui.settings.SettingsScreen
import com.mesamanager.native_app.ui.settings.SettingsSection
import com.mesamanager.native_app.ui.settings.SettingsTabScreen
import com.mesamanager.native_app.ui.theme.Green800
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus

sealed class Screen(val route: String, val label: String, val icon: ImageVector) {
    object Login : Screen("login", "Login", Icons.Default.Lock)
    object Service : Screen("service", "Servicio", Icons.Default.TableRestaurant)
    object Agenda : Screen("agenda", "Agenda", Icons.Default.CalendarMonth)
    object Reservas : Screen("reservas", "Reservas", Icons.AutoMirrored.Filled.EventNote)
    object Plano : Screen("plano", "Plano", Icons.Default.GridView)
    object Equipo : Screen("equipo", "Equipo", Icons.Default.Group)
    object Ajustes : Screen("ajustes?section={section}", "Ajustes", Icons.Default.Settings) {
        fun withSection(section: SettingsSection) = "ajustes?section=${section.key}"
        const val TAB = "ajustes"
    }

    /** Voice assistant (AND-006): no longer a tab, opened from the global mic FAB. */
    object Hablar : Screen("hablar", "Asistente", Icons.Default.Mic)
}

/** Bottom bar / rail tabs, in the founder's order. Hablar is reached through [AssistantFab]. */
private val mainNavItems = listOf(Screen.Service, Screen.Agenda, Screen.Reservas, Screen.Plano, Screen.Equipo, Screen.Ajustes)

private fun Screen.tabRoute() = if (this == Screen.Ajustes) Screen.Ajustes.TAB else route

private fun NavDestination?.isOn(screen: Screen) = this?.hierarchy?.any { it.route == screen.route } == true

private fun NavHostController.openTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
fun AppNavigation() {
    val sessionStatus by SupabaseClient.client.auth.sessionStatus.collectAsState()
    val authenticated = sessionStatus as? SessionStatus.Authenticated
    if (authenticated == null && sessionStatus !is SessionStatus.Initializing) {
        // A real sign-out drops the authenticated back stack.
        SessionNavigation(isLoggedIn = false)
        return
    }

    // Supabase also emits Initializing on process stop. Keep the saved navigation
    // stack while auth reloads, without composing protected screens or voice work.
    val stacks = rememberSaveableStateHolder()
    val userId = authenticated?.session?.user?.id ?: return
    stacks.SaveableStateProvider(userId) {
        SessionNavigation(isLoggedIn = true)
    }
}

@Composable
private fun SessionNavigation(isLoggedIn: Boolean) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val showNav = isLoggedIn
    // The FAB opens the assistant from every screen except login and the assistant itself.
    val showAssistantFab = showNav && currentDestination != null && !currentDestination.isOn(Screen.Hablar)

    // Tablet detection: width >= 600dp shows NavigationRail
    val isTablet = LocalConfiguration.current.screenWidthDp >= 600
    val openAssistant = { navController.navigate(Screen.Hablar.route) { launchSingleTop = true } }

    if (isTablet && showNav) {
        Row(modifier = Modifier.fillMaxSize()) {
            NavigationRail(
                containerColor = Green800,
                contentColor = Color.White,
            ) {
                Spacer(Modifier.height(8.dp))
                mainNavItems.forEach { screen ->
                    NavigationRailItem(
                        icon = { Icon(screen.icon, contentDescription = screen.label) },
                        label = { Text(screen.label, fontSize = 10.sp) },
                        selected = currentDestination.isOn(screen),
                        onClick = { navController.openTab(screen.tabRoute()) },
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
            Box(Modifier.weight(1f).fillMaxHeight()) {
                AppNavHost(navController, isLoggedIn, Modifier.fillMaxSize())
                if (showAssistantFab) AssistantFab(openAssistant, Modifier.align(Alignment.BottomStart))
            }
        }
    } else {
        Scaffold(
            bottomBar = {
                if (showNav) {
                    val compactLabels = LocalConfiguration.current.screenWidthDp < 360
                    NavigationBar {
                        mainNavItems.forEach { screen ->
                            NavigationBarItem(
                                icon = { Icon(screen.icon, contentDescription = screen.label) },
                                label = {
                                    // Use the full tab width, including Material's label padding.
                                    Text(
                                        screen.label,
                                        modifier = Modifier.wrapContentWidth(unbounded = true),
                                        fontSize = if (compactLabels) 10.sp else 11.sp,
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.sp,
                                        maxLines = 1,
                                    )
                                },
                                selected = currentDestination.isOn(screen),
                                onClick = { navController.openTab(screen.tabRoute()) },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                AppNavHost(navController, isLoggedIn, Modifier.fillMaxSize())
                if (showAssistantFab) AssistantFab(openAssistant, Modifier.align(Alignment.BottomStart))
            }
        }
    }
}

/**
 * Global voice-assistant button (AND-006). Bottom-start so it never covers the
 * screens' own bottom-end FABs (Nueva reserva, Añadir camarero…).
 */
@Composable
private fun AssistantFab(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FloatingActionButton(
        onClick = onClick,
        containerColor = Green800,
        contentColor = Color.White,
        modifier = modifier
            .padding(16.dp)
            .sizeIn(minWidth = 56.dp, minHeight = 56.dp),
    ) {
        Icon(Icons.Default.Mic, contentDescription = "Abrir asistente de voz")
    }
}

@Composable
private fun AppNavHost(navController: NavHostController, isLoggedIn: Boolean, modifier: Modifier) {
    NavHost(
        navController = navController,
        startDestination = if (isLoggedIn) Screen.Service.route else Screen.Login.route,
        modifier = modifier,
    ) {
        composable(Screen.Login.route) {
            // The authenticated session owns the transition to the main graph.
            LoginScreen(onLoginSuccess = {})
        }
        composable(Screen.Service.route) {
            ServiceScreen(
                // Inverse link of Agenda's "Ver plano": adopt the plan's date and filters.
                onNavigateToAgenda = { navController.openTab(Screen.Agenda.route) },
            )
        }
        composable(Screen.Agenda.route) {
            AgendaScreen(
                // "Ver plano" passes the date and the salón/turno filters through
                // Handoff; openTab keeps both screens' state (issue #27, P1).
                onNavigateToService = { navController.openTab(Screen.Service.route) },
            )
        }
        composable(Screen.Reservas.route) { SettingsTabScreen(SettingsSection.RESERVAS) }
        composable(Screen.Plano.route) { SettingsTabScreen(SettingsSection.PLANO) }
        composable(Screen.Equipo.route) { EquipoScreen() }
        composable(
            Screen.Ajustes.route,
            arguments = listOf(navArgument("section") { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { entry ->
            SettingsScreen(
                initialSection = entry.arguments?.getString("section"),
                onOpenEquipo = { navController.openTab(Screen.Equipo.route) },
            )
        }
        composable(Screen.Hablar.route) {
            HablarScreen(
                onOpenSettings = { navController.navigate(Screen.Ajustes.withSection(SettingsSection.ASISTENTE)) },
                onBack = { navController.popBackStack() },
            )
        }
    }
}
