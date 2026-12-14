package dev.delivrous.app

import android.app.Application
import dev.delivrous.app.ui.library.FakeLibraryRepository
import dev.delivrous.app.ui.library.LibraryRepository
import dev.delivrous.core.data.SettingsRepository
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.engine.install.Installer
import dev.delivrous.engine.work.CheckScheduler
import dev.delivrous.engine.work.CheckSummary
import dev.delivrous.engine.work.HostGuard
import dev.delivrous.engine.work.UpdateChecker
import dev.delivrous.engine.work.UpdateCheckerProvider
import dev.delivrous.sources.api.SourceRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.net.URI
import java.util.concurrent.TimeUnit

/** The app's object graph, wired by hand: no dependency injection framework. */
class DelivrousApp : Application(), UpdateCheckerProvider {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val database by lazy { DelivrousDatabase.open(this) }
    val settings by lazy { SettingsRepository(this) }
    val installer by lazy { Installer(this) }

    /** Phase 1 has no adapters yet; each phase adds its sources here. */
    val registry = SourceRegistry(emptyList())

    @Volatile private var allowedHosts: Set<String> = emptySet()

    /** Every request goes through the host guard: only sources the user added. */
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .addNetworkInterceptor(HostGuard { allowedHosts })
            .build()
    }

    /** Phase 1 shows the mockup's library; phase 2 swaps in the database. */
    val library: LibraryRepository by lazy { FakeLibraryRepository(scope) }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            database.sources().observeAll().collect { list ->
                allowedHosts = list.mapNotNull { runCatching { URI(it.baseUrl).host?.lowercase() }.getOrNull() }.toSet()
            }
        }
        scope.launch {
            settings.settings.map { it.checkIntervalHours to it.unmeteredOnly }.distinctUntilChanged().collect { (hours, unmetered) ->
                CheckScheduler.schedule(this@DelivrousApp, hours, unmetered)
            }
        }
    }

    override suspend fun runUpdateCheck(): CheckSummary {
        val checker = UpdateChecker(database.apps(), database.sources(), registry)
        return checker.checkAll(database.apps().observeAll().first())
    }
}
