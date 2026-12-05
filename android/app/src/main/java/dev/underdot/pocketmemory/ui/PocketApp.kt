package dev.underdot.pocketmemory.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

private data class Tab(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private val tabs = listOf(
    Tab("graph", "Graph", Icons.AutoMirrored.Filled.List),
    Tab("search", "Search", Icons.Filled.Search),
    Tab("edit", "Edit", Icons.Filled.Edit),
    Tab("approvals", "Approvals", Icons.Filled.CheckCircle),
    Tab("rules", "Rules", Icons.Filled.Info),
    Tab("settings", "Settings", Icons.Filled.Settings),
)

@Composable
fun PocketApp(model: PocketViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEach { tab ->
                    val selected = current?.hierarchy?.any { it.route == tab.route } == true
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            nav.navigate(tab.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = {
                            val pending = if (tab.route == "approvals") state.pendingCount() else 0
                            Text(if (pending > 0) "${tab.label} ($pending)" else tab.label)
                        },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = "graph",
            modifier = Modifier.padding(padding),
        ) {
            composable("graph") { GraphScreen(state, model) }
            composable("search") { SearchScreen(state, model) }
            composable("edit") { EditScreen(state, model) }
            composable("approvals") { ApprovalsScreen(state, model) }
            composable("rules") { RulesScreen(state, model) }
            composable("settings") { SettingsScreen(state, model) }
        }
    }
}
