package dev.delivrous.app

import android.app.Application
import dev.delivrous.app.data.Delivery
import dev.delivrous.app.data.HostAllowlist
import dev.delivrous.app.data.RoomLibraryRepository
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.data.deviceProfile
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
    val hosts = HostAllowlist()

    /**
     * Every request passes the host guard (only sources the user added, each
     * redirect hop too), then gets a forge's read-only token if it is for
     * that forge's API. Nothing is logged.
     */
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .addNetworkInterceptor(HostGuard(hosts::current))
            .addNetworkInterceptor(TokenInterceptor(vault::tokenFor))
            .build()
    }

    val gneist by lazy { GneistAdapter(http, vault) }
    val registry by lazy { SourceRegistry(listOf(gneist)) }
    val sources by lazy { SourcesRepository(database.sources(), database.apps(), gneist, vault, hosts) }

    val delivery by lazy {
        val pipeline = InstallPipeline(Downloader(http), installer, File(noBackupFilesDir, "downloads")) { deviceProfile(this) }
        Delivery(database, registry, pipeline, installedApps, scope, { deviceProfile(this) })
    }

    val library: LibraryRepository by lazy { RoomLibraryRepository(database, delivery, scope, ::sourceLabel) }

    fun sourceLabel(source: SourceEntity?): String = when (source?.kind) {
        SourceKind.GNEIST -> getString(R.string.source_label_gneist)
        null -> ""
        else -> source.name
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            database.sources().observeAll().collect { list -> hosts.setSources(list.map { it.baseUrl }) }
        }
        scope.launch {
            settings.settings.map { it.checkIntervalHours to it.unmeteredOnly }.distinctUntilChanged().collect { (hours, unmetered) ->
                CheckScheduler.schedule(this@DelivrousApp, hours, unmetered)
            }
        }
    }

    override suspend fun runUpdateCheck(): CheckSummary {
        // The worker can start before the source list has loaded: load it first.
        hosts.setSources(database.sources().all().map { it.baseUrl })
        val checker = UpdateChecker(database.apps(), database.sources(), registry)
        return checker.checkAll(database.apps().observeAll().first())
    }
}
