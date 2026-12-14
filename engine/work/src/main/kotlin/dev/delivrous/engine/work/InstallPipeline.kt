package dev.delivrous.engine.work

import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.DeviceProfile
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.core.model.Pin
import dev.delivrous.core.model.Sha256
import dev.delivrous.core.model.Signer
import dev.delivrous.engine.install.InstallEvent
import dev.delivrous.engine.install.Installer
import dev.delivrous.engine.select.PackageFormat
import dev.delivrous.engine.select.SplitChoice
import dev.delivrous.engine.select.SplitSelector
import dev.delivrous.engine.verify.ApkInspector
import dev.delivrous.engine.verify.ArchiveError
import dev.delivrous.engine.verify.ArchiveOpen
import dev.delivrous.engine.verify.DigestCheck
import dev.delivrous.engine.verify.Digests
import dev.delivrous.engine.verify.DowngradeConsent
import dev.delivrous.engine.verify.InspectedApk
import dev.delivrous.engine.verify.Inspection
import dev.delivrous.engine.verify.PackageArchive
import dev.delivrous.engine.verify.Refusal
import dev.delivrous.engine.verify.Verdict
import dev.delivrous.engine.verify.VerifiedPackage
import dev.delivrous.engine.verify.Verifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File

/** Why an install stopped before Android saw it. Each one is final for this attempt. */
sealed interface Stop {
    /** The source publishes no SHA-256 for the file: no digest, no install. */
    data object NoDigest : Stop

    data class Download(val result: DownloadResult) : Stop

    /** The file is not the one the release published. */
    data class DigestMismatch(val expected: Sha256, val actual: Sha256) : Stop

    data class Archive(val error: ArchiveError) : Stop

    data class Unreadable(val fileName: String) : Stop

    data class BadSignature(val fileName: String) : Stop

    data class Splits(val reason: SplitChoice.Reason) : Stop

    /**
     * The source stated who signs this build (a signed F-Droid index does) and
     * the APK is signed by someone else: not the file the source vouched for.
     */
    data class NotStatedSigner(val stated: CertDigest, val found: List<CertDigest>) : Stop

    data class Refused(val refusal: Refusal) : Stop
}

/**
 * A download that passed the SHA-256 check and whose APKs were read: what
 * the add screen shows before the user installs, and what [InstallPipeline.install] takes.
 */
class PreparedPackage internal constructor(
    val packageName: String,
    val versionCode: Long,
    val minSdk: Int,
    val signers: List<Signer>,
    val downloadSha256: Sha256,
    val sizeBytes: Long,
    internal val apks: List<InspectedApk>,
    internal val download: dev.delivrous.engine.verify.DigestMatch,
)

sealed interface Prepare {
    data class Ready(val pkg: PreparedPackage) : Prepare

    data class Stopped(val stop: Stop) : Prepare
}

/** One step of an install, for the progress shown on cards and in the queue. */
sealed interface InstallStep {
    data object CheckingSigner : InstallStep

    data class Writing(val done: Long, val total: Long) : InstallStep

    data class Android(val event: InstallEvent) : InstallStep

    data class Stopped(val stop: Stop) : InstallStep

    /** Both checks passed: [verified] carries a rotated pin to store, if the key was rotated. */
    data class Verified(val verified: VerifiedPackage) : InstallStep
}

/**
 * Download, SHA-256 check, archive and APK reading, split choice, signer
 * check, install. It takes an [Asset] and a [Pin] and never knows which
 * source they came from.
 */
class InstallPipeline(
    private val downloader: Downloader,
    private val installer: Installer,
    private val workRoot: File,
    private val device: () -> DeviceProfile,
) {
    /** Downloads [asset] and checks its SHA-256, then reads the APKs inside. */
    suspend fun prepare(asset: Asset, onProgress: (done: Long, total: Long?) -> Unit = { _, _ -> }): Prepare {
        val expected = asset.sha256 ?: return Prepare.Stopped(Stop.NoDigest)
        val format = PackageFormat.of(asset.name) ?: return Prepare.Stopped(Stop.Archive(ArchiveError.NoApks))
        val dir = File(workRoot, expected.hex).apply { mkdirs() }
        val target = File(dir, "download")
        val result = downloader.download(asset.url, target, asset.sizeBytes, onProgress = onProgress)
        if (result !is DownloadResult.Done) return Prepare.Stopped(Stop.Download(result))
        return withContext(Dispatchers.IO) {
            val match = when (val check = Digests.check(result.file, expected)) {
                is DigestCheck.Mismatch -> {
                    result.file.delete()
                    return@withContext Prepare.Stopped(Stop.DigestMismatch(check.expected, check.actual))
                }
                is DigestCheck.Match -> check.proof
            }
            val opened = when (val o = PackageArchive.open(match, isArchive = format != PackageFormat.APK, workDir = File(dir, "apks"))) {
                is ArchiveOpen.Failed -> return@withContext Prepare.Stopped(Stop.Archive(o.error))
                is ArchiveOpen.Ok -> o.apks
            }
            val apks = when (val i = ApkInspector.inspect(opened)) {
                is Inspection.Unreadable -> return@withContext Prepare.Stopped(Stop.Unreadable(i.fileName))
                is Inspection.BadSignature -> return@withContext Prepare.Stopped(Stop.BadSignature(i.fileName))
                is Inspection.Ok -> i.apks
            }
            val picked = when (val s = SplitSelector.select(apks.map { it.info }, device())) {
                is SplitChoice.Incompatible -> return@withContext Prepare.Stopped(Stop.Splits(s.reason))
                is SplitChoice.Picked -> s.all.map { info -> apks.first { it.info === info } }
            }
            val base = picked.first()
            val stated = asset.hints.signer
            if (stated != null && base.signers.none { it.digest == stated }) {
                return@withContext Prepare.Stopped(Stop.NotStatedSigner(stated, base.signers.map { it.digest }))
            }
            Prepare.Ready(
                PreparedPackage(
                    packageName = base.info.packageName,
                    versionCode = base.info.versionCode,
                    minSdk = base.info.minSdk,
                    signers = base.signers,
                    downloadSha256 = match.sha256,
                    sizeBytes = result.file.length(),
                    apks = picked,
                    download = match,
                ),
            )
        }
    }

    /**
     * Checks every APK's signer against [pin] and refuses a downgrade without
     * [downgrade], then installs. Nothing reaches Android unless both checks pass.
     */
    fun install(pkg: PreparedPackage, pin: Pin, installed: InstalledPackage?, downgrade: DowngradeConsent? = null): Flow<InstallStep> = flow {
        emit(InstallStep.CheckingSigner)
        when (val v = Verifier.verify(pkg.download, pkg.apks, pin, installed, downgrade)) {
            is Verdict.Refused -> emit(InstallStep.Stopped(Stop.Refused(v.reason)))
            is Verdict.Verified -> {
                emit(InstallStep.Verified(v.pkg))
                installer.install(v.pkg).collect { e ->
                    if (e is InstallEvent.Writing) emit(InstallStep.Writing(e.bytesDone, e.bytesTotal)) else emit(InstallStep.Android(e))
                }
            }
        }
    }

    /** Deletes a finished download and its extracted APKs. */
    fun discard(pkg: PreparedPackage) {
        pkg.download.file.parentFile?.deleteRecursively()
    }
}
