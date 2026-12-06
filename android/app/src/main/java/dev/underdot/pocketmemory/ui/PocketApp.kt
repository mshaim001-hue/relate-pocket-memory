package dev.underdot.pocketmemory.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalContext

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("graph", "Graph", Icons.AutoMirrored.Filled.List),
    Tab("approvals", "Approvals", Icons.Filled.CheckCircle),
    Tab("rules", "Rules", Icons.Filled.Info),
    Tab("settings", "Settings", Icons.Filled.Settings),
)

private val tabRoutes = tabs.map { it.route }.toSet()

@Composable
fun PocketApp(
    model: PocketViewModel = viewModel(),
    openRoute: String? = null,
    onRouteOpened: () -> Unit = {},
) {
    val state by model.state.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val snackbar = remember { SnackbarHostState() }
    val connect = rememberRelayConnect(state, model) {
        nav.navigate("settings") {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(openRoute) {
        val target = openRoute ?: return@LaunchedEffect
        if (target in tabRoutes) {
            nav.navigate(target) {
                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
        onRouteOpened()
    }
    LaunchedEffect(state.message) {
        val text = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(text)
        model.clearMessage()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (route == null || route in tabRoutes) {
                PocketBottomBar(
                    selected = backStack?.destination,
                    pending = state.pendingCount(),
                    onSelect = { dest ->
                        nav.navigate(dest) {
                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            when (route) {
                "graph" -> FloatingActionButton(onClick = {
                    model.beginAdd()
                    nav.navigate("edit") { launchSingleTop = true }
                }) { Icon(Icons.Filled.Add, contentDescription = "Add") }
                "detail" -> FloatingActionButton(onClick = {
                    model.loadSelectedIntoEditor()
                    nav.navigate("edit") { launchSingleTop = true }
                }) { Icon(Icons.Filled.Edit, contentDescription = "Edit") }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = "graph",
            modifier = Modifier.padding(padding),
        ) {
            composable("graph") {
                GraphScreen(
                    state = state,
                    onSearch = model::setSearch,
                    onLabel = model::selectLabel,
                    onOpen = { id ->
                        model.selectNode(id)
                        nav.navigate("detail")
                    },
                    onQuery = { nav.navigate("query") },
                    onConnect = connect,
                )
            }
            composable("detail") {
                DetailScreen(
                    state = state,
                    onBack = { nav.popBackStack() },
                    onOpen = { id -> model.selectNode(id) },
                )
            }
            composable("edit") {
                EditScreen(
                    state = state,
                    onBack = { nav.popBackStack() },
                    onLabel = { model.setEdit(label = it) },
                    onName = { model.setEdit(name = it) },
                    onKey = { model.setEdit(key = it) },
                    onValue = { model.setEdit(value = it) },
                    onSaveNode = model::saveNode,
                    onType = { model.setRel(type = it) },
                    onPick = model::pickEndpoint,
                    onSaveLink = model::saveRelationship,
                )
            }
            composable("query") {
                QueryScreen(
                    state = state,
                    onBack = { nav.popBackStack() },
                    onCypher = model::setCypher,
                    onRun = model::runCypher,
                    onPropose = model::proposeCypher,
                )
            }
            composable("approvals") {
                ApprovalsScreen(
                    state = state,
                    onAllow = model::approve,
                    onAlways = model::allowSimilar,
                    onReject = model::reject,
                    onAuthAllow = model::allowAuth,
                    onAuthReject = model::rejectAuth,
                )
            }
            composable("agents") {
                LaunchedEffect(Unit) { model.loadAgents() }
                AgentsScreen(
                    state = state,
                    onBack = { nav.popBackStack() },
                    onDisconnect = model::disconnectAgent,
                )
            }
            composable("rules") { RulesScreen(state, model::revokeRule) }
            composable("settings") {
                SettingsScreen(
                    state = state,
                    onUrl = model::setRelayUrl,
                    onToken = model::setRelayToken,
                    onConnect = connect,
                    onDisconnect = model::disconnectRelay,
                    onUpload = model::uploadSnapshot,
                    onToggleMcp = model::toggleMcp,
                    onAgents = { nav.navigate("agents") { launchSingleTop = true } },
                )
            }
        }
    }
}

@Composable
internal fun PocketBottomBar(
    selected: androidx.navigation.NavDestination?,
    pending: Int,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationBar(modifier = modifier) {
        tabs.forEach { tab ->
            val isSelected = selected?.hierarchy?.any { it.route == tab.route } == true
            NavigationBarItem(
                selected = isSelected,
                onClick = { onSelect(tab.route) },
                alwaysShowLabel = tabs.size <= 4,
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                icon = {
                    val description = if (tab.route == "approvals" && pending > 0) {
                        "Approvals, $pending pending"
                    } else {
                        tab.label
                    }
                    if (tab.route == "approvals" && pending > 0) {
                        BadgedBox(badge = {
                            Badge { OneLine(if (pending > 9) "9+" else pending.toString()) }
                        }) {
                            Icon(tab.icon, contentDescription = description)
                        }
                    } else {
                        Icon(tab.icon, contentDescription = description)
                    }
                },
                label = { OneLine(tab.label) },
            )
        }
    }
}

@Composable
private fun rememberRelayConnect(
    state: PocketUiState,
    model: PocketViewModel,
    onNeedToken: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        model.connectRelay()
    }
    return {
        if (state.relayToken.isBlank()) {
            onNeedToken()
        } else if (
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            model.connectRelay()
        }
    }
}
