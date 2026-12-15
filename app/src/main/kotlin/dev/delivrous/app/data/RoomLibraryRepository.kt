package dev.delivrous.app.data

import dev.delivrous.app.ui.library.AppStatus
import dev.delivrous.app.ui.library.LibraryApp
import dev.delivrous.app.ui.library.LibraryRepository
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.engine.work.UpdateChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The library from the database, with live progress from [Delivery]. */
class RoomLibraryRepository(
    db: DelivrousDatabase,
    private val delivery: Delivery,
    scope: CoroutineScope,
    /** Plain wording for a source, for example "your Gneist forge". */
    private val sourceLabel: (SourceEntity?) -> String,
) : LibraryRepository {
    private val rows = db.apps().observeAll()

    override val apps: StateFlow<List<LibraryApp>> = combine(rows, db.sources().observeAll(), delivery.progress) { list, sources, running ->
        val byId = sources.associateBy { it.id }
        list.map { it.toLibraryApp(sourceLabel(byId[it.sourceId]), running[it.packageName]) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val lastCheckedAtMs: StateFlow<Long?> = rows.map { list -> list.mapNotNull { it.lastCheckedAt }.maxOrNull() }
        .stateIn(scope, SharingStarted.Eagerly, null)

    override fun update(packageName: String) = delivery.update(packageName)

    override fun updateAll() {
        apps.value.filter { it.status == AppStatus.UpdateReady }.forEach { delivery.update(it.packageName) }
    }

    private fun AppEntity.toLibraryApp(label: String, progress: Progress?): LibraryApp {
        val status = when {
            progress != null -> AppStatus.Updating(progress.fraction, progress.step)
            installedVersionName == null -> AppStatus.NotInstalled
            UpdateChecker.hasUpdate(this) -> AppStatus.UpdateReady
            else -> AppStatus.UpToDate
        }
        return LibraryApp(
            packageName = packageName,
            name = name,
            sourceLabel = label,
            installedVersion = installedVersionName.orEmpty(),
            latestVersion = latestVersionName ?: installedVersionName.orEmpty(),
            status = status,
        )
    }
}
