package dev.delivrous.engine.install

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.ConcurrentHashMap

/** Receives PackageInstaller's status broadcasts and hands them to the waiting install. */
class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val event = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let { InstallEvent.NeedsConfirmation(it) }
                    ?: InstallEvent.Finished(InstallResult.Failed(FailureKind.OTHER, null))
            PackageInstaller.STATUS_SUCCESS -> InstallEvent.Finished(InstallResult.Installed)
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                InstallEvent.Finished(InstallResult.Failed(kindOf(status, message), message))
            }
        }
        channels[sessionId]?.trySend(event)
    }

    companion object {
        internal val channels = ConcurrentHashMap<Int, Channel<InstallEvent>>()

        internal fun kindOf(status: Int, message: String? = null): FailureKind = when {
            // Android reports a refused downgrade as "invalid"; only its message tells them apart.
            message?.contains("INSTALL_FAILED_VERSION_DOWNGRADE") == true -> FailureKind.DOWNGRADE
            else -> kindOf(status)
        }

        internal fun kindOf(status: Int): FailureKind = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> FailureKind.CANCELLED
            PackageInstaller.STATUS_FAILURE_BLOCKED -> FailureKind.BLOCKED
            PackageInstaller.STATUS_FAILURE_CONFLICT -> FailureKind.CONFLICT
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> FailureKind.INCOMPATIBLE
            PackageInstaller.STATUS_FAILURE_INVALID -> FailureKind.INVALID
            PackageInstaller.STATUS_FAILURE_STORAGE -> FailureKind.STORAGE
            else -> FailureKind.OTHER
        }
    }
}
