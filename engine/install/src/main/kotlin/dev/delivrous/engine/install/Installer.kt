package dev.delivrous.engine.install

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import dev.delivrous.engine.verify.VerifiedPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import java.io.OutputStream

/**
 * Hands a [VerifiedPackage] to Android's PackageInstaller in one session,
 * base and splits together, asking for no prompt where Android allows it and
 * for update ownership on Android 14 and later.
 *
 * It accepts only a [VerifiedPackage], so nothing reaches Android without
 * both the SHA-256 and the signer check.
 */
class Installer(private val context: Context) {
    private val packageInstaller: PackageInstaller get() = context.packageManager.packageInstaller

    /** Whether "Install unknown apps" is on for Delivrous. */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun install(pkg: VerifiedPackage): Flow<InstallEvent> = channelFlow {
        if (!canInstall()) {
            send(InstallEvent.Finished(InstallResult.NeedsInstallPermission))
            return@channelFlow
        }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg.packageName)
            setSize(pkg.files.sumOf { it.file.length() })
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setRequestUpdateOwnership(true)
            }
        }
        val sessionId = packageInstaller.createSession(params)
        val status = Channel<InstallEvent>(Channel.UNLIMITED)
        InstallStatusReceiver.channels[sessionId] = status
        try {
            packageInstaller.openSession(sessionId).use { session ->
                val sink = object : SessionSink {
                    override fun openWrite(name: String, sizeBytes: Long): OutputStream = session.openWrite(name, 0, sizeBytes)
                    override fun fsync(stream: OutputStream) = session.fsync(stream)
                }
                try {
                    var last = -1L
                    SessionCopier.copy(pkg, sink) { done, total ->
                        // Report about every percent, not every buffer.
                        if (done - last >= total / 100 || done == total) {
                            last = done
                            trySend(InstallEvent.Writing(done, total))
                        }
                    }
                } catch (e: TamperedFileException) {
                    session.abandon()
                    send(InstallEvent.Finished(InstallResult.Tampered(e.fileName)))
                    return@channelFlow
                }
                session.commit(statusIntent(sessionId).intentSender)
            }
            for (event in status) {
                send(event)
                if (event is InstallEvent.Finished) break
            }
        } finally {
            InstallStatusReceiver.channels.remove(sessionId)
            status.close()
        }
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO)

    private fun statusIntent(sessionId: Int): PendingIntent {
        val intent = Intent(context, InstallStatusReceiver::class.java).setPackage(context.packageName)
        // Mutable: PackageInstaller fills in the status extras.
        return PendingIntent.getBroadcast(
            context,
            sessionId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
    }
}
