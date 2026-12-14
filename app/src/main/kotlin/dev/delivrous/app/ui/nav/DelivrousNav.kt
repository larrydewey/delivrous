package dev.delivrous.app.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.toRoute
import dev.delivrous.app.DelivrousApp
import dev.delivrous.app.ui.NoticeHost
import dev.delivrous.app.ui.add.AddAppScreen
import dev.delivrous.app.ui.add.AddAppViewModel
import dev.delivrous.app.ui.factory
import dev.delivrous.app.ui.scan.ScanScreen
import dev.delivrous.app.ui.scan.ScanViewModel
import dev.delivrous.app.ui.sources.SourcesScreen
import dev.delivrous.app.ui.sources.SourcesViewModel
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.delivrous.app.R
import dev.delivrous.app.ui.icons.LineIcons
import dev.delivrous.app.ui.library.LibraryScreen
import dev.delivrous.app.ui.library.LibraryViewModel
import dev.delivrous.app.ui.placeholder.PlaceholderScreen
import dev.delivrous.app.ui.theme.Tokens
import kotlinx.serialization.Serializable

@Serializable data object AppsRoute

@Serializable data object UpdatesRoute

@Serializable data object SourcesRoute

/** The "You" tab: Settings. The library's gear opens the same screen. */
@Serializable data object YouRoute

/** The token scanner, opened from one forge's card: grants for any other forge are refused. */
@Serializable data class ScanRoute(val forge: String)

/** Add an app from a pasted, shared or browsed link. */
@Serializable data class AddAppRoute(val link: String = "")

private data class Tab(val route: Any, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab(AppsRoute, R.string.tab_apps, LineIcons.Apps),
    Tab(UpdatesRoute, R.string.tab_updates, LineIcons.Updates),
    Tab(SourcesRoute, R.string.tab_sources, LineIcons.Sources),
    Tab(YouRoute, R.string.tab_you, LineIcons.You),
)

@Composable
fun DelivrousNav(app: DelivrousApp, library: LibraryViewModel, sharedLink: String?, onSharedLinkUsed: () -> Unit) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(sharedLink) {
        if (sharedLink != null) {
            nav.navigate(AddAppRoute(sharedLink))
            onSharedLinkUsed()
        }
    }
    val entry by nav.currentBackStackEntryAsState()
    val libraryState by library.state.collectAsStateWithLifecycle()
    val updates = libraryState.ready.size
    fun go(route: Any) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column {
                HorizontalDivider(color = Tokens.colors.bone)
                NavigationBar(containerColor = Tokens.colors.navBar) {
                    for (tab in tabs) {
                        val selected = entry?.destination?.hasRoute(tab.route::class) == true
                        val label = stringResource(tab.label)
                        val badged = tab.route == UpdatesRoute && updates > 0
                        val spoken = if (badged) pluralStringResource(R.plurals.tab_updates_badge, updates, updates) else label
                        NavigationBarItem(
                            selected = selected,
                            onClick = { go(tab.route) },
                            modifier = Modifier.semantics { contentDescription = spoken },
                            icon = {
                                if (badged) {
                                    BadgedBox(badge = {
                                        Badge(containerColor = Tokens.colors.ember, contentColor = Tokens.colors.onEmber) { Text("$updates") }
                                    }) { Icon(tab.icon, contentDescription = null) }
                                } else {
                                    Icon(tab.icon, contentDescription = null)
                                }
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Tokens.colors.ink,
                                selectedTextColor = Tokens.colors.ink,
                                indicatorColor = Tokens.colors.navPill,
                                unselectedIconColor = Tokens.colors.muted,
                                unselectedTextColor = Tokens.colors.muted,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            NavHost(nav, startDestination = AppsRoute) {
                composable<AppsRoute> {
                    LibraryScreen(library, onOpenSettings = { go(YouRoute) }, onAddApp = { nav.navigate(AddAppRoute()) })
                }
                composable<UpdatesRoute> {
                    PlaceholderScreen(stringResource(R.string.tab_updates), stringResource(R.string.placeholder_updates))
                }
                composable<SourcesRoute> {
                    val vm: SourcesViewModel = viewModel(factory = factory { SourcesViewModel(app.sources, app.database.apps(), app.gneist) })
                    SourcesScreen(vm, onScanToken = { nav.navigate(ScanRoute(it)) }, onAddRepo = { nav.navigate(AddAppRoute(it)) })
                }
                composable<ScanRoute> { entry ->
                    val route: ScanRoute = entry.toRoute()
                    val vm: ScanViewModel = viewModel(factory = factory { ScanViewModel(app.sources, app.database.sources(), route.forge) })
                    ScanScreen(vm, onBack = { nav.popBackStack() })
                }
                composable<AddAppRoute> { entry ->
                    val route: AddAppRoute = entry.toRoute()
                    val vm: AddAppViewModel = viewModel(factory = factory { AddAppViewModel(app.delivery, app.sources, route.link.ifBlank { null }) })
                    AddAppScreen(vm, onBack = { nav.popBackStack() }, onDone = { go(AppsRoute) })
                }
                composable<YouRoute> {
                    PlaceholderScreen(stringResource(R.string.settings), stringResource(R.string.placeholder_settings))
                }
            }
        }
    }
    NoticeHost(app.delivery, snackbar)
}
