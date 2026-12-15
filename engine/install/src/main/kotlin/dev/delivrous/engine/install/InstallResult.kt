package dev.delivrous.engine.install

import android.content.Intent

/** What happened to one install, in terms the UI can explain. */
sealed interface InstallResult {
    data object Installed : InstallResult

    /** A file changed after it was checked; nothing was installed. */
    data class Tampered(val fileName: String) : InstallResult

    /** "Install unknown apps" is off for Delivrous. */
    data object NeedsInstallPermission : InstallResult

    data class Failed(val kind: FailureKind, val message: String?) : InstallResult
}

/** Android's failure codes, grouped by what the user can do about them. */
enum class FailureKind {
    /** The user said no in Android's prompt. */
    CANCELLED,

    /** Blocked by policy or another app that owns the updates. */
    BLOCKED,

    /** Conflicts with the installed copy: a different signer, or a downgrade Android refuses. */
    CONFLICT,

    /** Android refuses to replace a newer copy with an older one. */
    DOWNGRADE,

    /** Not made for this phone. */
    INCOMPATIBLE,

    /** Broken or unsigned package. */
    INVALID,

    /** Not enough space. */
    STORAGE,

    OTHER,
}

/** Progress of one install, for the queue. */
sealed interface InstallEvent {
    data class Writing(val bytesDone: Long, val bytesTotal: Long) : InstallEvent

    /** Android needs the user's OK: start [confirm] from an activity. */
    data class NeedsConfirmation(val confirm: Intent) : InstallEvent

    data class Finished(val result: InstallResult) : InstallEvent
}
