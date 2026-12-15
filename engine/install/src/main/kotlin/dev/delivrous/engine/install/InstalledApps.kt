package dev.delivrous.engine.install

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import java.security.MessageDigest

/** Reads what Android knows about installed apps: version, signer and installer of record. */
class InstalledApps(private val context: Context) {
    /**
     * Apps the user installed, with their labels: no system apps, and not
     * Delivrous itself. Needs the app to see all packages.
     */
    fun userApps(): List<Pair<InstalledPackage, String>> {
        val pm = context.packageManager
        val all = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
        }
        return all.asSequence()
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != context.packageName }
            .mapNotNull { info -> get(info.packageName)?.let { it to pm.getApplicationLabel(info).toString() } }
            .sortedBy { it.second.lowercase() }
            .toList()
    }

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
