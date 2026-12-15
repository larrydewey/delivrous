package dev.delivrous.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.delivrous.app.data.Adoption
import dev.delivrous.app.data.Alerts
import dev.delivrous.app.data.AppTakeoverPorts
import dev.delivrous.app.data.Backup
import dev.delivrous.app.data.ObtainiumApp
import dev.delivrous.app.data.SelfUpdate
import dev.delivrous.app.data.Takeover
import dev.delivrous.core.data.db.AppEntity
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import dev.delivrous.app.data.Adapters
import dev.delivrous.app.data.Delivery
import dev.delivrous.app.data.HostAllowlist
import dev.delivrous.app.data.RoomLibraryRepository
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.data.deviceProfile
import dev.delivrous.app.data.toModel
import dev.delivrous.app.ui.library.LibraryRepository
import dev.delivrous.auth.TokenInterceptor
import dev.delivrous.auth.TokenVault
import dev.delivrous.core.data.SettingsRepository
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.core.model.SourceKind
import dev.delivrous.engine.install.InstalledApps
import dev.delivrous.engine.install.Installer
import dev.delivrous.engine.work.CheckScheduler
import dev.delivrous.engine.work.CheckSummary
import dev.delivrous.engine.work.Downloader
import dev.delivrous.engine.work.HostGuard
import dev.delivrous.engine.work.InstallPipeline
import dev.delivrous.engine.work.UpdateChecker
import dev.delivrous.engine.work.UpdateCheckerProvider
import dev.delivrous.sources.api.SourceRegistry
import dev.delivrous.sources.fdroid.FdroidAdapter
import dev.delivrous.sources.forgejo.ForgejoAdapter
import dev.delivrous.sources.github.GitHubAdapter
import dev.delivrous.sources.gitlab.GitLabAdapter
import dev.delivrous.sources.gneist.GneistAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** The app's object graph, wired by hand: no dependency injection framework. */
class DelivrousApp : Application(), UpdateCheckerProvider {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val database by lazy { DelivrousDatabase.open(this) }
    val settings by lazy { SettingsRepository(this) }
    val installer by lazy { Installer(this) }
    val installedApps by lazy { InstalledApps(this) }
    val vault by lazy { TokenVault.create(this, scope) }
    val hosts by lazy { HostAllowlist(hostsOf = { s -> registry.forKind(s.kind)?.hosts(s).orEmpty() }, scopeOf = { s -> registry.forKind(s.kind)?.tokenScope(s) }) }

    /**
     * Every request passes the host guard (only sources the user added, each
     * redirect hop too), then gets a source's token if it is for that
     * source's own API. Nothing is logged.
     */
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .addNetworkInterceptor(HostGuard(hosts::current))
            .addNetworkInterceptor(TokenInterceptor(hosts::tokenScopes, vault::tokenFor))
            .build()
    }

    val adapters by lazy {
        Adapters(
            gneist = GneistAdapter(http, vault),
            github = GitHubAdapter(http, vault),
            forgejo = ForgejoAdapter(http),
            gitlab = GitLabAdapter(http, vault),
            fdroid = FdroidAdapter(http, File(noBackupFilesDir, "fdroid")),
        )
    }
    val gneist get() = adapters.gneist
    val registry by lazy { with(adapters) { SourceRegistry(listOf(gneist, github, forgejo, gitlab, fdroid)) } }
    val sources by lazy { SourcesRepository(database.sources(), database.apps(), adapters, vault, hosts) }

    /** Activities started now: Android's install prompts can be shown only while one is. */
    @Volatile private var started = 0

    val delivery by lazy {
        val pipeline = InstallPipeline(Downloader(http), installer, File(noBackupFilesDir, "downloads")) { deviceProfile(this) }
        Delivery(database, registry, pipeline, installedApps, scope, { deviceProfile(this) }, foreground = { started > 0 }, selfPackage = packageName)
    }

    val backup by lazy { Backup(database, settings, installedApps::get, onSourcesChanged = { hosts.setSources(database.sources().all().map { it.toModel() }) }) }
    val takeover by lazy { Takeover(AppTakeoverPorts(database, sources, delivery, installedApps)) }
    val adoption by lazy { Adoption({ database.sources().all().map { it.toModel() } }, adapters, delivery) }
    val selfUpdate by lazy { SelfUpdate(database, adapters, sources, delivery, installedApps, packageName) }
    private val alerts by lazy { Alerts(this) }

    /** Apps from an `obtainium://app` link, waiting for the Migrate screen. */
    @Volatile var pendingImport: List<ObtainiumApp>? = null

    /** The installed Obtainium, if any, for its uninstall screen once everything moved over. */
    fun obtainiumPackage(): String? = Takeover.OBTAINIUM.firstOrNull { installedApps.get(it) != null }

    /** Reads a file the user picked (an export or a backup), at most 8 MiB. */
    suspend fun readText(uri: android.net.Uri): String? = withContext(Dispatchers.IO) {
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (out.size() <= MAX_FILE_BYTES) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                if (out.size() > MAX_FILE_BYTES) null else out.toString(Charsets.UTF_8.name())
            }
        } catch (_: java.io.IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** Writes the backup to the file the user created. */
    suspend fun writeText(uri: android.net.Uri, text: String): Boolean = withContext(Dispatchers.IO) {
        try {
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
        } catch (_: java.io.IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** Asks each app's source for its newest release now, without installing anything. */
    suspend fun checkNow(apps: List<AppEntity>? = null): CheckSummary {
        hosts.setSources(database.sources().all().map { it.toModel() })
        delivery.refreshInstalled()
        return UpdateChecker(database.apps(), database.sources(), registry).checkAll(apps ?: database.apps().all())
    }

    val library: LibraryRepository by lazy { RoomLibraryRepository(database, delivery, scope, ::sourceLabel) }

    fun sourceLabel(source: SourceEntity?): String = when (source?.kind) {
        SourceKind.GNEIST -> getString(R.string.source_label_gneist)
        null -> ""
        else -> source.name
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started++
            }

            override fun onActivityStopped(activity: Activity) {
                started--
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

            override fun onActivityResumed(activity: Activity) = Unit

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        scope.launch {
            database.sources().observeAll().collect { list -> hosts.setSources(list.map { it.toModel() }) }
        }
        scope.launch {
            settings.settings.map { it.checkIntervalHours to it.unmeteredOnly }.distinctUntilChanged().collect { (hours, unmetered) ->
                CheckScheduler.schedule(this@DelivrousApp, hours, unmetered)
            }
        }
    }

    /**
     * The background check: find new releases, install the ones that may
     * update unattended (Delivrous is their installer, so Android asks
     * nothing), then post one grouped notification.
     */
    override suspend fun runUpdateCheck(): CheckSummary {
        // The worker can start before the source list has loaded: checkNow loads it first.
        val summary = checkNow()
        val prefs = settings.settings.first()
        val ready = database.apps().all().filter(UpdateChecker::hasUpdate)
        val unattended = if (prefs.autoUpdate) ready.filter { it.autoUpdate && !it.trackOnly && delivery.installsUpdates(it.packageName) } else emptyList()
        for (app in unattended) delivery.enqueue(app.packageName)
        if (unattended.isNotEmpty()) withTimeoutOrNull(BACKGROUND_INSTALL_LIMIT_MS) { delivery.idle() }
        val after = database.apps().all().associateBy { it.packageName }
        val updated = unattended.filter { a -> after[a.packageName]?.let { !UpdateChecker.hasUpdate(it) } == true }
        val waiting = ready.filter { a -> a !in updated && after[a.packageName]?.let(UpdateChecker::hasUpdate) == true }
        alerts.post(
            updated = updated.filter { it.alerts }.map { it.name },
            ready = waiting.filter { it.alerts && it.packageName !in delivery.queue.value.needsYou.map { n -> n.packageName } }.map { it.name },
            needsYou = delivery.queue.value.needsYou.map { it.app },
        )
        return summary
    }

    private companion object {
        /** WorkManager stops a worker after 10 minutes: leave room to post the notification. */
        const val BACKGROUND_INSTALL_LIMIT_MS = 8 * 60_000L
        const val MAX_FILE_BYTES = 8 * 1024 * 1024
    }
}
