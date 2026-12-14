package dev.delivrous.engine.verify

import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.core.model.Pin
import dev.delivrous.core.model.Sha256
import dev.delivrous.core.model.Signer
import java.io.File

/**
 * The user's explicit choice to install an older version. Made only by a
 * deliberate action in the UI, for one package and one version.
 */
class DowngradeConsent private constructor(val packageName: String, val versionCode: Long) {
    companion object {
        fun explicit(packageName: String, versionCode: Long) = DowngradeConsent(packageName, versionCode)
    }
}

/** One file to write into the install session, with the digest it must still have. */
class VerifiedFile internal constructor(val file: File, val sha256: Sha256, val splitName: String?)

/**
 * A package that passed both checks: its download matched the published
 * SHA-256, and every APK in it is signed by the pinned key. Only [Verifier]
 * makes one, and the installer accepts nothing else.
 */
class VerifiedPackage internal constructor(
    val packageName: String,
    val versionCode: Long,
    /** Base first, then splits. */
    val files: List<VerifiedFile>,
    val signers: List<Signer>,
    val downloadSha256: Sha256,
    /** Set when the APK proves a key rotation from the pinned key: the pin to store after install. */
    val rotatedPin: Pin?,
)

/** Why a package was refused. Each one stops the install; none can be overridden. */
sealed interface Refusal {
    /** The selection holds APKs from another download. */
    data object NotFromThisDownload : Refusal

    data object NoBase : Refusal

    /** The APK is a different app from the one being updated. */
    data class WrongPackage(val expected: String, val actual: String) : Refusal

    /** Splits disagree on package or version. */
    data object MixedSplits : Refusal

    /** The release is signed by a key other than the pinned one. */
    data class SignerMismatch(val pinned: Set<CertDigest>, val found: List<Signer>) : Refusal

    /** One split is signed by a different key from the base. */
    data class SplitSignerMismatch(val split: String, val found: List<Signer>) : Refusal

    /** An older version, without an explicit choice to go back. */
    data class Downgrade(val installedVersionCode: Long, val candidateVersionCode: Long) : Refusal
}

sealed interface Verdict {
    data class Verified(val pkg: VerifiedPackage) : Verdict

    data class Refused(val reason: Refusal) : Verdict
}

/**
 * The signer and downgrade checks. The SHA-256 check already happened: an
 * [InspectedApk] can only come from a [DigestMatch].
 */
object Verifier {
    /**
     * @param download the checked download the APKs came from.
     * @param apks the base and the splits picked for this phone.
     * @param pin the key pinned for this app; for a first install, the signer the user saw and accepted.
     * @param installed the copy on the phone, if any.
     */
    fun verify(
        download: DigestMatch,
        apks: List<InspectedApk>,
        pin: Pin,
        installed: InstalledPackage?,
        downgrade: DowngradeConsent? = null,
    ): Verdict {
        if (apks.isEmpty() || apks.any { it.origin !== download }) return refuse(Refusal.NotFromThisDownload)
        val base = apks.filter { it.info.splitName == null }.singleOrNull() ?: return refuse(Refusal.NoBase)
        val pkg = base.info.packageName
        if (pkg != pin.packageName) return refuse(Refusal.WrongPackage(pin.packageName, pkg))
        if (installed != null && installed.packageName != pkg) return refuse(Refusal.WrongPackage(installed.packageName, pkg))
        if (apks.any { it.info.packageName != pkg || it.info.versionCode != base.info.versionCode }) return refuse(Refusal.MixedSplits)

        val baseSigners = base.signers.map { it.digest }.toSet()
        var rotatedPin: Pin? = null
        if (baseSigners != pin.signers) {
            // A key rotation is accepted only with proof signed by the pinned key, as Android requires.
            val proven = base.lineage.isNotEmpty() && pin.signers.all { it in base.lineage } && baseSigners.size == 1
            if (!proven) return refuse(Refusal.SignerMismatch(pin.signers, base.signers))
            rotatedPin = pin.copy(signers = baseSigners, commonName = base.signers.first().commonName)
        }
        if (installed != null && installed.signers.isNotEmpty() && installed.signers != baseSigners) {
            val proven = base.lineage.isNotEmpty() && installed.signers.all { it in base.lineage }
            if (!proven) return refuse(Refusal.SignerMismatch(installed.signers, base.signers))
        }
        for (split in apks) {
            if (split === base) continue
            if (split.signers.map { it.digest }.toSet() != baseSigners) {
                return refuse(Refusal.SplitSignerMismatch(split.info.splitName ?: split.file.name, split.signers))
            }
        }
        if (installed != null && base.info.versionCode < installed.versionCode) {
            val ok = downgrade != null && downgrade.packageName == pkg && downgrade.versionCode == base.info.versionCode
            if (!ok) return refuse(Refusal.Downgrade(installed.versionCode, base.info.versionCode))
        }
        val ordered = listOf(base) + apks.filter { it !== base }
        return Verdict.Verified(
            VerifiedPackage(
                packageName = pkg,
                versionCode = base.info.versionCode,
                files = ordered.map { VerifiedFile(it.file, it.sha256, it.info.splitName) },
                signers = base.signers,
                downloadSha256 = download.sha256,
                rotatedPin = rotatedPin,
            ),
        )
    }

    private fun refuse(reason: Refusal) = Verdict.Refused(reason)
}
