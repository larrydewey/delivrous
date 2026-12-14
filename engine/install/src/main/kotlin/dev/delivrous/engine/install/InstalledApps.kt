package dev.delivrous.engine.install

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import java.security.MessageDigest

/** Reads what Android knows about installed apps: version, signer and installer of record. */
class InstalledApps(private val context: Context) {
    fun get(packageName: String): InstalledPackage? {
        val pm = context.packageManager
        val info = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val signing = info.signingInfo
        val certs = when {
            signing == null -> emptyArray()
            signing.hasMultipleSigners() -> signing.apkContentsSigners
            // With a rotated key, the newest certificate is the one Android compares.
            else -> signing.signingCertificateHistory.takeLast(1).toTypedArray()
        }
        val sha = MessageDigest.getInstance("SHA-256")
        val installer = try {
            pm.getInstallSourceInfo(packageName).installingPackageName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        return InstalledPackage(
            packageName = packageName,
            versionName = info.versionName.orEmpty(),
            versionCode = info.longVersionCode,
            signers = certs.map { CertDigest.of(sha.digest(it.toByteArray())) }.toSet(),
            installerPackage = installer,
        )
    }
}
