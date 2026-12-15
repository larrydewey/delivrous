package dev.delivrous.app.ui.library

import kotlinx.coroutines.flow.StateFlow

/** Where an app stands, as the library groups it. */
sealed interface AppStatus {
    data object UpToDate : AppStatus

    data object UpdateReady : AppStatus

    /** Followed (for example restored from a backup) but not on this phone yet. */
    data object NotInstalled : AppStatus

    /** An update in progress: [progress] from 0 to 1 across download, checks and install. */
    data class Updating(val progress: Float, val step: Step) : AppStatus
}

/** The visible steps of an install, matching the updates queue. */
enum class Step { DOWNLOADING, CHECKING_SHA256, CHECKING_SIGNER, INSTALLING }

data class LibraryApp(
    val packageName: String,
    val name: String,
    /** Plain wording such as "your Gneist forge" or "GitHub". */
    val sourceLabel: String,
    val installedVersion: String,
    val latestVersion: String,
    val status: AppStatus,
)

/** What the library screen shows. Phase 1 uses [FakeLibraryRepository]. */
interface LibraryRepository {
    val apps: StateFlow<List<LibraryApp>>

    /** When the last background check finished, or null if never. */
    val lastCheckedAtMs: StateFlow<Long?>

    fun update(packageName: String)

    fun updateAll()
}
