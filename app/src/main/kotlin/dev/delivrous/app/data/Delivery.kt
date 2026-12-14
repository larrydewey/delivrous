package dev.delivrous.app.data

import android.content.Intent
import dev.delivrous.app.ui.library.Step
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.data.db.AssetEntity
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.data.db.PinEntity
import dev.delivrous.core.data.db.ReleaseEntity
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.DeviceProfile
import dev.delivrous.core.model.Pin
import dev.delivrous.core.model.Release
import dev.delivrous.core.model.Signer
import dev.delivrous.engine.install.FailureKind
import dev.delivrous.engine.install.InstallEvent
import dev.delivrous.engine.install.InstallResult
import dev.delivrous.engine.install.InstalledApps
import dev.delivrous.engine.select.AssetChoice
import dev.delivrous.engine.select.AssetSelector
import dev.delivrous.engine.select.NoMatch
import dev.delivrous.engine.select.SplitChoice
import dev.delivrous.engine.verify.Refusal
import dev.delivrous.engine.verify.VerifiedPackage
import dev.delivrous.engine.work.DownloadResult
import dev.delivrous.engine.work.InstallPipeline
import dev.delivrous.engine.work.InstallStep
import dev.delivrous.engine.work.Prepare
import dev.delivrous.engine.work.PreparedPackage
import dev.delivrous.engine.work.Stop
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.AppSummary
import dev.delivrous.sources.api.LatestCheck
import dev.delivrous.sources.api.SourceAdapter
import dev.delivrous.sources.api.SourceException
import dev.delivrous.sources.api.SourceRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/** Why something didn't install, grouped by the plain message the user sees. */
enum class Problem {
    NO_DIGEST,
    NOT_STATED_SIGNER,
    INDEX_UNTRUSTED,
    DIGEST_MISMATCH,
    DOWNLOAD_FAILED,
    TOO_LARGE,
    NOT_AN_APP,
    BAD_SIGNATURE,
    NO_BUILD_FOR_CPU,
    NEEDS_NEWER_ANDROID,
    WRONG_PACKAGE,
    SPLIT_SIGNER,
    DOWNGRADE,
    NEEDS_CHOICE,
    NO_RELEASE,
    NOT_FOUND,
    NEEDS_NEWER_GNEIST,
    TOKEN_REFUSED,
    RATE_LIMITED,
    OFFLINE,
    SOURCE_ERROR,
    NO_PIN,
    TAMPERED,
    ANDROID_CANCELLED,
    ANDROID_BLOCKED,
    ANDROID_CONFLICT,
    ANDROID_STORAGE,
    ANDROID_FAILED,
}

/** Progress of one app's install, for its card. */
data class Progress(val fraction: Float, val step: Step)

/** Something the user should see, wherever they are in the app. */
sealed interface Notice {
    /** Android needs the user's OK: start [intent] from an activity. */
    data class Confirm(val intent: Intent) : Notice

    data object NeedsInstallPermission : Notice

    data class Installed(val app: String, val version: String) : Notice

    data class Stopped(val app: String, val problem: Problem) : Notice

    /** The release is signed by a key other than the pinned one: the signer stop screen. */
    data class SignerChanged(
        val app: String,
        val packageName: String,
        val installedVersion: String?,
        val version: String,
        val pinned: List<Signer>,
        val found: List<Signer>,
        /** The release on the source's website, to check it in a browser. */
        val releasePage: String?,
    ) : Notice
}

/** How one install ended. */
sealed interface Outcome {
    data class Installed(val verified: VerifiedPackage) : Outcome

    data class Stopped(val problem: Problem) : Outcome

    data class SignerChanged(val pinned: Set<CertDigest>, val found: List<Signer>) : Outcome
}

/**
 * Ties sources, the install pipeline and the database together: adding an
 * app from a link, and updating the apps Delivrous follows. The pipeline
 * itself never learns where an APK came from.
 */
class Delivery(
    private val db: DelivrousDatabase,
    private val registry: SourceRegistry,
    private val pipeline: InstallPipeline,
    private val installedApps: InstalledApps,
    private val scope: CoroutineScope,
    private val device: () -> DeviceProfile,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val running = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val progress: StateFlow<Map<String, Progress>> = running

    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 16)
    val notices: SharedFlow<Notice> = _notices

    // ---- Adding an app -------------------------------------------------------------------

    sealed interface Resolve {
        data class Found(val adapter: SourceAdapter, val ref: AppRef) : Resolve

        /** A link Delivrous can't follow: not on a source the user added. */
        data object NotRecognised : Resolve
    }

    suspend fun resolve(link: String): Resolve {
        val sources = db.sources().all().map { it.toModel() }
        val (adapter, ref) = registry.recognise(link, sources) ?: return Resolve.NotRecognised
        return Resolve.Found(adapter, ref)
    }

    sealed interface Lookup {
        data class Found(val summary: AppSummary, val release: Release, val choice: AssetChoice) : Lookup

        data class Failed(val problem: Problem) : Lookup
    }

    /** Reads the app's name and newest release and picks the build for this phone. */
    suspend fun lookup(adapter: SourceAdapter, ref: AppRef): Lookup = guarded({ Lookup.Failed(it) }) {
        val summary = adapter.summary(ref)
        when (val latest = adapter.latest(ref, includeBeta = false, etag = null)) {
            is LatestCheck.Found -> Lookup.Found(summary, latest.release, AssetSelector.select(latest.release.assets, device()))
            else -> Lookup.Failed(Problem.NO_RELEASE)
        }
    }

    /** Downloads the build and checks its SHA-256, so the add screen can show who signed it. */
    suspend fun prepare(asset: dev.delivrous.core.model.Asset, onProgress: (Float) -> Unit): Prepare =
        pipeline.prepare(asset) { done, total -> if (total != null && total > 0) onProgress(done.toFloat() / total) }

    /** The pin already held for [packageName], if Delivrous follows it. */
    suspend fun pinFor(packageName: String): Pin? {
        val rows = db.pins().forApp(packageName)
        if (rows.isEmpty()) return null
        return Pin(packageName, rows.map { CertDigest.parse(it.certSha256)!! }.toSet(), rows.minOf { it.pinnedAt }, rows.first().commonName)
    }

    /**
     * Installs a prepared package the user chose to add. On a first install
     * the pin is the signer the add screen showed; an app Delivrous already
     * follows keeps its pin.
     */
    suspend fun installNew(
        ref: AppRef,
        summary: AppSummary,
        release: Release,
        buildKey: String?,
        prepared: PreparedPackage,
        onProgress: (Progress) -> Unit,
    ): Outcome {
        val existingPin = pinFor(prepared.packageName)
        val pin = existingPin ?: Pin(
            prepared.packageName,
            prepared.signers.map { it.digest }.toSet(),
            now(),
            prepared.signers.firstOrNull()?.commonName,
        )
        val installed = installedApps.get(prepared.packageName)
        val outcome = runInstall(prepared, pin, installed, onProgress)
        if (outcome is Outcome.Installed) {
            record(ref, summary.name, release, buildKey, prepared, pin, outcome.verified, newPin = existingPin == null)
        }
        pipeline.discard(prepared)
        return outcome
    }

    fun discard(prepared: PreparedPackage) = pipeline.discard(prepared)

    // ---- Updating ------------------------------------------------------------------------

    fun update(packageName: String) {
        if (packageName in running.value) return
        set(packageName, Progress(0f, Step.DOWNLOADING))
        scope.launch {
            try {
                runUpdate(packageName)
            } finally {
                running.update { it - packageName }
            }
        }
    }

    private suspend fun runUpdate(packageName: String) {
        val app = db.apps().get(packageName) ?: return
        val source = db.sources().get(app.sourceId) ?: return
        val adapter = registry.forKind(source.kind) ?: return
        val ref = AppRef(source.toModel(), app.refPath)
        fun stop(p: Problem) = _notices.tryEmit(Notice.Stopped(app.name, p))

        val release = guarded({ stop(it); null }) {
            when (val r = adapter.latest(ref, app.betaBuilds, etag = null)) {
                is LatestCheck.Found -> r.release
                else -> {
                    stop(Problem.NO_RELEASE)
                    null
                }
            }
        } ?: return
        val installed = installedApps.get(packageName)
        val asset = when (val c = AssetSelector.select(release.assets, device(), app.buildChoice, installed?.signers)) {
            is AssetChoice.Picked -> c.asset
            is AssetChoice.NeedsChoice -> return run { stop(Problem.NEEDS_CHOICE) }
            is AssetChoice.None -> return run { stop(problemOf(c.reason)) }
        }
        val prepared = when (val p = pipeline.prepare(asset) { done, total ->
            val f = if (total != null && total > 0) done.toFloat() / total else 0f
            set(packageName, if (f >= 1f) Progress(0.65f, Step.CHECKING_SHA256) else Progress(0.6f * f, Step.DOWNLOADING))
        }) {
            is Prepare.Stopped -> return run { stop(problemOf(p.stop)) }
            is Prepare.Ready -> p.pkg
        }
        try {
            val pin = pinFor(packageName) ?: return run { stop(Problem.NO_PIN) }
            when (val outcome = runInstall(prepared, pin, installed) { set(packageName, it) }) {
                is Outcome.Installed -> {
                    record(ref, app.name, release, app.buildChoice, prepared, pin, outcome.verified, newPin = false)
                    _notices.tryEmit(Notice.Installed(app.name, release.versionName))
                }
                is Outcome.Stopped -> stop(outcome.problem)
                is Outcome.SignerChanged -> _notices.tryEmit(
                    Notice.SignerChanged(
                        app = app.name,
                        packageName = packageName,
                        installedVersion = installed?.versionName ?: app.installedVersionName,
                        version = release.versionName,
                        pinned = pin.signers.map { Signer(it, pin.commonName) },
                        found = outcome.found,
                        releasePage = adapter.releasePage(ref, release.tag),
                    ),
                )
            }
        } finally {
            pipeline.discard(prepared)
        }
    }

    /** Skips one release: the next one counts as an update again. */
    suspend fun skip(packageName: String, version: String) {
        val app = db.apps().get(packageName) ?: return
        db.apps().upsert(app.copy(skippedVersion = version))
    }

    /** After the user chose to uninstall an app, forget it and its pin, so adding it again pins the new key. */
    suspend fun forgetIfUninstalled(packageName: String): Boolean {
        if (installedApps.get(packageName) != null) return false
        db.apps().delete(packageName)
        return true
    }

    // ---- Shared --------------------------------------------------------------------------

    private suspend fun runInstall(
        prepared: PreparedPackage,
        pin: Pin,
        installed: dev.delivrous.core.model.InstalledPackage?,
        onProgress: (Progress) -> Unit,
    ): Outcome {
        var verified: VerifiedPackage? = null
        var outcome: Outcome = Outcome.Stopped(Problem.ANDROID_FAILED)
        pipeline.install(prepared, pin, installed).collect { step ->
            when (step) {
                InstallStep.CheckingSigner -> onProgress(Progress(0.75f, Step.CHECKING_SIGNER))
                is InstallStep.Verified -> verified = step.verified
                is InstallStep.Writing -> onProgress(Progress(0.8f + 0.15f * step.done / step.total.coerceAtLeast(1), Step.INSTALLING))
                is InstallStep.Stopped -> outcome = when (val s = step.stop) {
                    is Stop.Refused -> when (val r = s.refusal) {
                        is Refusal.SignerMismatch -> Outcome.SignerChanged(r.pinned, r.found)
                        else -> Outcome.Stopped(problemOf(s))
                    }
                    else -> Outcome.Stopped(problemOf(s))
                }
                is InstallStep.Android -> when (val e = step.event) {
                    is InstallEvent.NeedsConfirmation -> _notices.tryEmit(Notice.Confirm(e.confirm))
                    is InstallEvent.Writing -> Unit
                    is InstallEvent.Finished -> outcome = when (val r = e.result) {
                        InstallResult.Installed -> Outcome.Installed(verified!!)
                        InstallResult.NeedsInstallPermission -> {
                            _notices.tryEmit(Notice.NeedsInstallPermission)
                            Outcome.Stopped(Problem.ANDROID_BLOCKED)
                        }
                        is InstallResult.Tampered -> Outcome.Stopped(Problem.TAMPERED)
                        is InstallResult.Failed -> Outcome.Stopped(
                            when (r.kind) {
                                FailureKind.CANCELLED -> Problem.ANDROID_CANCELLED
                                FailureKind.BLOCKED -> Problem.ANDROID_BLOCKED
                                FailureKind.CONFLICT -> Problem.ANDROID_CONFLICT
                                FailureKind.INCOMPATIBLE -> Problem.NO_BUILD_FOR_CPU
                                FailureKind.INVALID -> Problem.NOT_AN_APP
                                FailureKind.STORAGE -> Problem.ANDROID_STORAGE
                                FailureKind.OTHER -> Problem.ANDROID_FAILED
                            },
                        )
                    }
                }
            }
        }
        return outcome
    }

    private suspend fun record(
        ref: AppRef,
        name: String,
        release: Release,
        buildKey: String?,
        prepared: PreparedPackage,
        pin: Pin,
        verified: VerifiedPackage,
        newPin: Boolean,
    ) {
        val pkg = verified.packageName
        val existing = db.apps().get(pkg)
        val app = (existing ?: AppEntity(packageName = pkg, sourceId = ref.source.id, refPath = ref.path, name = name, addedAt = now())).copy(
            sourceId = ref.source.id,
            refPath = ref.path,
            installedVersionName = release.versionName,
            installedVersionCode = verified.versionCode,
            latestTag = release.tag,
            latestVersionName = release.versionName,
            lastCheckedAt = now(),
            lastVerifiedSha256 = prepared.downloadSha256.hex,
            lastVerifiedVersion = release.versionName,
            buildChoice = buildKey ?: existing?.buildChoice,
        )
        db.apps().upsert(app)
        val keep = verified.rotatedPin ?: pin
        if (newPin || verified.rotatedPin != null) {
            db.pins().replace(pkg, keep.signers.map { PinEntity(pkg, it.hex, keep.commonName, now()) })
        }
        db.releases().replace(
            ReleaseEntity(pkg, release.tag, release.versionName, release.publishedAtEpochMs, release.isBeta, release.notes),
            release.assets.map { AssetEntity(pkg, release.tag, it.name, it.url, it.sizeBytes, it.sha256?.hex) },
        )
    }

    private fun set(packageName: String, p: Progress) = running.update { it + (packageName to p) }

    /** Runs a source call, turning its failures into a [Problem]. */
    private suspend fun <T> guarded(onProblem: (Problem) -> T, block: suspend () -> T): T = try {
        block()
    } catch (_: SourceException.NotFound) {
        onProblem(Problem.NOT_FOUND)
    } catch (_: SourceException.Unauthorized) {
        onProblem(Problem.TOKEN_REFUSED)
    } catch (_: SourceException.RateLimited) {
        onProblem(Problem.RATE_LIMITED)
    } catch (_: SourceException.Unsupported) {
        onProblem(Problem.NEEDS_NEWER_GNEIST)
    } catch (_: SourceException.Untrusted) {
        onProblem(Problem.INDEX_UNTRUSTED)
    } catch (_: SourceException) {
        onProblem(Problem.SOURCE_ERROR)
    } catch (_: IOException) {
        onProblem(Problem.OFFLINE)
    }

    companion object {
        fun problemOf(stop: Stop): Problem = when (stop) {
            Stop.NoDigest -> Problem.NO_DIGEST
            is Stop.DigestMismatch -> Problem.DIGEST_MISMATCH
            is Stop.Download -> if (stop.result == DownloadResult.TooLarge) Problem.TOO_LARGE else Problem.DOWNLOAD_FAILED
            is Stop.Archive, is Stop.Unreadable -> Problem.NOT_AN_APP
            is Stop.BadSignature -> Problem.BAD_SIGNATURE
            is Stop.NotStatedSigner -> Problem.NOT_STATED_SIGNER
            is Stop.Splits -> when (stop.reason) {
                is SplitChoice.Reason.NoBuildForCpu -> Problem.NO_BUILD_FOR_CPU
                is SplitChoice.Reason.NeedsNewerAndroid -> Problem.NEEDS_NEWER_ANDROID
                SplitChoice.Reason.MixedPackages, SplitChoice.Reason.NoSingleBase -> Problem.NOT_AN_APP
            }
            is Stop.Refused -> when (stop.refusal) {
                is Refusal.WrongPackage -> Problem.WRONG_PACKAGE
                is Refusal.SplitSignerMismatch -> Problem.SPLIT_SIGNER
                is Refusal.Downgrade -> Problem.DOWNGRADE
                is Refusal.SignerMismatch -> Problem.ANDROID_CONFLICT
                Refusal.MixedSplits, Refusal.NoBase, Refusal.NotFromThisDownload -> Problem.NOT_AN_APP
            }
        }

        fun problemOf(reason: NoMatch): Problem = when (reason) {
            NoMatch.NoInstallableFile -> Problem.NOT_AN_APP
            is NoMatch.NoBuildForCpu -> Problem.NO_BUILD_FOR_CPU
            is NoMatch.NeedsNewerAndroid -> Problem.NEEDS_NEWER_ANDROID
            NoMatch.SignerDiffers -> Problem.ANDROID_CONFLICT
        }
    }
}
