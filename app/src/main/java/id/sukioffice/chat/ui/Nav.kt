package id.sukioffice.chat.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.MainActivity

sealed class Route(val route: String, val label: String, val icon: ImageVector) {

    object Chat : Route("chat", "Chat", Icons.Default.Email)
    object Agents : Route("agents", "Agen", Icons.Default.Person)
    object Groups : Route("groups", "Grup", Icons.Default.AccountCircle)
    object Exam : Route("exam", "Ujian", Icons.Default.CheckCircle)
    object Benchmark : Route("benchmark", "Ukur", Icons.Default.Build)
    object Feed : Route("feed", "Papan", Icons.Default.List)
    object Settings : Route("settings", "Atur", Icons.Default.Settings)

    companion object {
        val items = listOf(Chat, Agents, Groups, Exam, Benchmark, Feed, Settings)
    }
}

@Composable
fun SukiChatNav(container: AppContainer) {
    // Gerbang akun Owner: sesi lokal bertahan sampai logout di Pengaturan.
    var loggedIn by remember { mutableStateOf(container.ownerStore.isLoggedIn) }
    if (!loggedIn) {
        LoginScreen(container) { loggedIn = true }
        return
    }
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val context = LocalContext.current

    Scaffold(
        bottomBar = {
            // Bottom bar ringkas dan modern: 72dp (bukan 80dp standar) — cukup
            // untuk ikon 20dp + label kecil tanpa terpotong inset sistem bawah.
            // (Luna: 60dp terlalu pendek, konten bisa terdesak inset.)
            NavigationBar(
                modifier = Modifier.height(72.dp),
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp
            ) {
                Route.items.forEach { route ->
                    NavigationBarItem(
                        selected = currentRoute == route.route,
                        onClick = {
                            if (currentRoute != route.route) {
                                navController.navigate(route.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = route.icon,
                                contentDescription = route.label,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        label = {
                            Text(
                                route.label,
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Route.Chat.route,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(Route.Chat.route) { ChatScreen(container) }
            composable(Route.Agents.route) { AgentsScreen(container) }
            composable(Route.Groups.route) { GroupsScreen(container) }
            composable(Route.Exam.route) { ExamScreen(container) }
            composable(Route.Benchmark.route) { BenchmarkScreen(container) }
            composable(Route.Feed.route) { FeedScreen(container) }
            composable(Route.Settings.route) {
                SettingsScreen(
                    container,
                    onRequestOverlayPermission = {
                        (context as? MainActivity)?.openOverlaySettings()
                    },
                    onLogout = { loggedIn = false }
                )
            }
        }
    }
}
