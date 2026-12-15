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
import androidx.compose.runtime.rememberCoroutineScope
import dev.delivrous.app.ui.app.AppPageScreen
import dev.delivrous.app.ui.app.AppPageViewModel
import dev.delivrous.app.ui.onboarding.MigrateScreen
import dev.delivrous.app.ui.onboarding.MigrateViewModel
import dev.delivrous.app.ui.onboarding.TutorialScreen
import dev.delivrous.app.ui.onboarding.WelcomeScreen
import dev.delivrous.app.ui.onboarding.WelcomeViewModel
import dev.delivrous.app.ui.settings.SettingsScreen
import dev.delivrous.app.ui.settings.SettingsViewModel
import dev.delivrous.app.ui.updates.UpdatesScreen
import dev.delivrous.app.ui.updates.UpdatesViewModel
import dev.delivrous.app.data.Takeover
import dev.delivrous.core.data.Settings
import dev.delivrous.core.data.Tip
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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

/** One app's page: trust panel, versions, hold. */
@Serializable data class AppRoute(val packageName: String)

/** The first-run tutorial (spec flow 8). */
@Serializable data object TutorialRoute

/** Welcome: adopt apps already on the phone (spec flow 2). */
@Serializable data object WelcomeRoute

/** Move over from Obtainium (spec flow 7); [fromLink] takes the apps of an obtainium:// link. */
@Serializable data class MigrateRoute(val fromLink: Boolean = false)

/** Where an intent asks the app to go. */
sealed interface Opening {
    data class Link(val link: String) : Opening

    /** An obtainium://app link: its apps wait in [DelivrousApp.pendingImport]. */
    data object Import : Opening

    data object Updates : Opening
}

private data class Tab(val route: Any, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab(AppsRoute, R.string.tab_apps, LineIcons.Apps),
    Tab(UpdatesRoute, R.string.tab_updates, LineIcons.Updates),
    Tab(SourcesRoute, R.string.tab_sources, LineIcons.Sources),
    Tab(YouRoute, R.string.tab_you, LineIcons.You),
)

@Composable
fun DelivrousNav(app: DelivrousApp, library: LibraryViewModel, settings: Settings, opening: Opening?, onOpened: () -> Unit) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Decided once: the tutorial starts the app only on a first run (or after "Show tutorial again").
    val start: Any = remember { if (settings.tutorialDone) AppsRoute else TutorialRoute }
    fun go(route: Any) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    /** Leaves the first-run screens for the library, with nothing to go back to. */
    fun home() = nav.navigate(AppsRoute) {
        popUpTo(0) { inclusive = true }
        launchSingleTop = true
    }
    LaunchedEffect(opening) {
        when (opening) {
            is Opening.Link -> nav.navigate(AddAppRoute(opening.link))
            Opening.Import -> nav.navigate(MigrateRoute(fromLink = true))
            Opening.Updates -> go(UpdatesRoute)
            null -> return@LaunchedEffect
        }
        onOpened()
    }
    val entry by nav.currentBackStackEntryAsState()
    val libraryState by library.state.collectAsStateWithLifecycle()
    val updates = libraryState.ready.size
    val onboarding = entry?.destination?.let { it.hasRoute(TutorialRoute::class) || it.hasRoute(WelcomeRoute::class) } == true
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!onboarding) {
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
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            NavHost(nav, startDestination = start) {
                composable<AppsRoute> {
                    LibraryScreen(
                        library,
                        onOpenSettings = { go(YouRoute) },
                        onAddApp = { nav.navigate(AddAppRoute()) },
                        onOpenApp = { nav.navigate(AppRoute(it)) },
                        showAddTip = Tip.LIBRARY_ADD !in settings.dismissedTips,
                        onDismissAddTip = { scope.launch { app.settings.dismissTip(Tip.LIBRARY_ADD) } },
                    )
                }
                composable<UpdatesRoute> {
                    val vm: UpdatesViewModel = viewModel(factory = factory { UpdatesViewModel(app.delivery) { app.checkNow() } })
                    UpdatesScreen(vm)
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
                    AddAppScreen(vm, onBack = { if (!nav.popBackStack()) home() }, onDone = { home() })
                }
                composable<AppRoute> { entry ->
                    val route: AppRoute = entry.toRoute()
                    val vm: AppPageViewModel = viewModel(factory = factory {
                        AppPageViewModel(route.packageName, app.database, app.delivery, app.settings) { a -> app.checkNow(listOf(a)) }
                    })
                    val source by vm.state.collectAsStateWithLifecycle()
                    AppPageScreen(vm, sourceLabel = app.sourceLabel(source.source), onBack = { nav.popBackStack() })
                }
                composable<YouRoute> {
                    val vm: SettingsViewModel = viewModel(factory = factory { SettingsViewModel(app.settings, app.backup, app::readText, app::writeText) })
                    SettingsScreen(
                        vm,
                        onSources = { go(SourcesRoute) },
                        onObtainium = { nav.navigate(MigrateRoute()) },
                        onAdopt = { nav.navigate(WelcomeRoute) },
                        onTutorial = { nav.navigate(TutorialRoute) },
                    )
                }
                composable<TutorialRoute> {
                    fun finish(then: () -> Unit) = scope.launch {
                        app.settings.setTutorialDone(true)
                        then()
                    }
                    TutorialScreen(
                        followSelf = { app.selfUpdate.follow() },
                        onPasteLink = {
                            finish {
                                home()
                                nav.navigate(AddAppRoute())
                            }
                        },
                        onFinish = {
                            finish {
                                nav.navigate(WelcomeRoute) { popUpTo(0) { inclusive = true } }
                            }
                        },
                    )
                }
                composable<WelcomeRoute> {
                    val vm: WelcomeViewModel = viewModel(factory = factory {
                        WelcomeViewModel(app.adoption, app.delivery, app.sources, app.database.apps(), app.installedApps::userApps) { app.settings.settings.first().betaByDefault }
                    })
                    WelcomeScreen(
                        vm,
                        onObtainium = { nav.navigate(MigrateRoute()) },
                        onAddSource = { home(); go(SourcesRoute) },
                        onDone = { if (!nav.popBackStack(AppsRoute, inclusive = false)) home() },
                    )
                }
                composable<MigrateRoute> { entry ->
                    val route: MigrateRoute = entry.toRoute()
                    val vm: MigrateViewModel = viewModel(factory = factory {
                        val initial = if (route.fromLink) app.pendingImport.also { app.pendingImport = null } else null
                        MigrateViewModel(app.takeover, app.delivery, app::readText, {
                            app.installedApps.userApps().filter { it.first.installerPackage in Takeover.OBTAINIUM }
                        }, initial)
                    })
                    MigrateScreen(
                        vm,
                        obtainiumPackage = remember { app.obtainiumPackage() },
                        onBack = { if (!nav.popBackStack()) home() },
                        onFindSource = { go(SourcesRoute) },
                        onAddLink = { nav.navigate(AddAppRoute(it)) },
                    )
                }
            }
        }
    }
    NoticeHost(
        app.delivery,
        snackbar,
        showSignerTip = Tip.SIGNER_STOP !in settings.dismissedTips,
        onSignerTipSeen = { scope.launch { app.settings.dismissTip(Tip.SIGNER_STOP) } },
    )
}
