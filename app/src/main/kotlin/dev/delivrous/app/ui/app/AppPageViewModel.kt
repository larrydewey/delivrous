package dev.delivrous.app.ui.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.delivrous.app.data.Delivery
import dev.delivrous.app.data.Outcome
import dev.delivrous.app.data.Problem
import dev.delivrous.app.data.Progress
import dev.delivrous.core.data.SettingsRepository
import dev.delivrous.core.data.Tip
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.data.db.PinEntity
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.core.model.Release
import dev.delivrous.engine.work.UpdateChecker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The version list: loading, the source's releases, or why it couldn't be read. */
sealed interface Versions {
    data object Loading : Versions

    data class Loaded(val releases: List<Release>) : Versions

    data object Failed : Versions
}

/** The result of an install started from the app page, for its snackbar. */
sealed interface PageResult {
    data class Installed(val version: String) : PageResult

    data class Stopped(val problem: Problem) : PageResult
}

data class AppPageState(
    val app: AppEntity? = null,
    val source: SourceEntity? = null,
    val pins: List<PinEntity> = emptyList(),
    val versions: Versions = Versions.Loading,
    val progress: Progress? = null,
    val checking: Boolean = false,
    val showTrustTip: Boolean = false,
    /** An older release the user picked: asked once more before going back. */
    val confirmOlder: Release? = null,
    val result: PageResult? = null,
) {
    val hasUpdate: Boolean get() = app?.let(UpdateChecker::hasUpdate) == true
    val installed: Boolean get() = app?.installedVersionName != null
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppPageViewModel(
    private val packageName: String,
    private val db: DelivrousDatabase,
    private val delivery: Delivery,
    private val settings: SettingsRepository,
    /** Asks the app's source for its newest release now. */
    private val checkOne: suspend (AppEntity) -> Unit,
) : ViewModel() {
    private val local = MutableStateFlow(AppPageState())

    private val app = db.apps().observe(packageName)
    private val source = app.map { it?.sourceId }.flatMapLatest { id -> if (id == null) flowOf(null) else db.sources().observe(id) }

    val state: StateFlow<AppPageState> = combine(local, app, source, delivery.progress, settings.settings) { l, a, s, running, prefs ->
        l.copy(
            app = a,
            source = s,
            progress = running[packageName],
            showTrustTip = a?.lastVerifiedSha256 != null && Tip.TRUST_PANEL !in prefs.dismissedTips,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppPageState())

    init {
        viewModelScope.launch { local.update { it.copy(pins = db.pins().forApp(packageName)) } }
        loadVersions()
    }

    private fun loadVersions() = viewModelScope.launch {
        local.update { it.copy(versions = Versions.Loading) }
        val list = delivery.releases(packageName)
        local.update { it.copy(versions = if (list == null) Versions.Failed else Versions.Loaded(list)) }
    }

    fun checkNow() {
        val a = state.value.app ?: return
        if (state.value.hasUpdate || !state.value.installed) {
            delivery.update(packageName)
            return
        }
        viewModelScope.launch {
            local.update { it.copy(checking = true) }
            try {
                checkOne(a)
            } finally {
                local.update { it.copy(checking = false) }
            }
            loadVersions()
        }
    }

    fun setHeld(held: Boolean) = viewModelScope.launch { delivery.hold(packageName, held) }

    fun skipLatest() = viewModelScope.launch { delivery.skip(packageName, state.value.app?.latestVersionName) }

    fun unskip() = viewModelScope.launch { delivery.skip(packageName, null) }

    fun setBeta(on: Boolean) = viewModelScope.launch {
        delivery.setRules(packageName) { it.copy(betaBuilds = on) }
        loadVersions()
    }

    fun setAutoUpdate(on: Boolean) = viewModelScope.launch { delivery.setRules(packageName) { it.copy(autoUpdate = on) } }

    fun setAlerts(on: Boolean) = viewModelScope.launch { delivery.setRules(packageName) { it.copy(alerts = on) } }

    fun setTrackOnly(on: Boolean) = viewModelScope.launch { delivery.setRules(packageName) { it.copy(trackOnly = on) } }

    fun unfollow(then: () -> Unit) = viewModelScope.launch {
        delivery.unfollow(packageName)
        then()
    }

    fun dismissTrustTip() = viewModelScope.launch { settings.dismissTip(Tip.TRUST_PANEL) }

    /** Reinstalls [release]: at once for the same or a newer version, after one more question for an older one. */
    fun reinstall(release: Release, older: Boolean) {
        if (older && state.value.confirmOlder == null) {
            local.update { it.copy(confirmOlder = release) }
            return
        }
        local.update { it.copy(confirmOlder = null) }
        viewModelScope.launch {
            val r = when (val attempt = delivery.installVersion(packageName, release.tag, olderChosen = older)) {
                is Delivery.Attempt.Failed -> PageResult.Stopped(attempt.problem)
                is Delivery.Attempt.Done -> when (val o = attempt.outcome) {
                    is Outcome.Installed -> PageResult.Installed(attempt.release.versionName)
                    is Outcome.Stopped -> PageResult.Stopped(o.problem)
                    // The signer stop screen explains this one.
                    is Outcome.SignerChanged, Outcome.WaitingForYou -> null
                }
            }
            local.update { it.copy(result = r, pins = db.pins().forApp(packageName)) }
        }
    }

    fun cancelOlder() = local.update { it.copy(confirmOlder = null) }

    fun resultShown() = local.update { it.copy(result = null) }
}
