package dev.delivrous.app.data

import android.content.Intent
import dev.delivrous.app.ui.library.Step
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.data.db.AssetEntity
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.data.db.PinEntity
import dev.delivrous.core.data.db.ReleaseEntity
import dev.delivrous.core.model.AppRules
import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.DeviceProfile
import dev.delivrous.core.model.InstalledPackage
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
import dev.delivrous.engine.verify.DowngradeConsent
import dev.delivrous.engine.verify.Refusal
import dev.delivrous.engine.verify.VerifiedPackage
import dev.delivrous.engine.work.DownloadResult
import dev.delivrous.engine.work.InstallPipeline
import dev.delivrous.engine.work.InstallStep
import dev.delivrous.engine.work.Prepare
import dev.delivrous.engine.work.PreparedPackage
import dev.delivrous.engine.work.Stop
import dev.delivrous.engine.work.UpdateChecker
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.AppSummary
import dev.delivrous.sources.api.LatestCheck
import dev.delivrous.sources.api.SourceAdapter
import dev.delivrous.sources.api.SourceException
import dev.delivrous.sources.api.SourceRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    /** Android refused to put an older version over a newer one. */
    ANDROID_DOWNGRADE,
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

    /** Android is waiting for the user's OK, which was left for later (a background update). */
    data object WaitingForYou : Outcome
}

/** An app in the updates queue that needs the user. */
sealed interface Attention {
    val packageName: String
    val app: String
    val version: String?

    /** Android wants the user's OK once, usually because another store installed the app. */
    data class Confirm(override val packageName: String, override val app: String, override val version: String?, val intent: Intent) : Attention

    data class Stopped(override val packageName: String, override val app: String, override val version: String?, val problem: Problem) : Attention

    data class SignerChanged(override val packageName: String, override val app: String, override val version: String?, val notice: Notice.SignerChanged) : Attention
}

/** One app waiting in the updates queue. */
data class Waiting(val packageName: String, val app: String, val version: String?)

/** What the updates queue shows. */
data class QueueState(
    val needsYou: List<Attention> = emptyList(),
    val running: Waiting? = null,
    val waiting: List<Waiting> = emptyList(),
    val paused: Boolean = false,
)

/** Whether a release found on a source carries the installed copy's signer, for adopting and moving over. */
sealed interface SignerCheck {
    data class Same(val release: Release, val asset: Asset, val buildKey: String?, val signers: List<Signer>) : SignerCheck

    data class Different(val found: List<CertDigest>) : SignerCheck

    data class Failed(val problem: Problem) : SignerCheck
}

/**
 * Ties sources, the install pipeline and the database together: adding an
 * app from a link, the updates queue, holding, skipping and going back, and
 * adopting apps already on the phone. The pipeline itself never learns where
 * an APK came from.
 */
class Delivery(
    private val db: DelivrousDatabase,
    private val registry: SourceRegistry,
    private val pipeline: InstallPipeline,
    private val installedApps: InstalledApps,
    private val scope: CoroutineScope,
    private val device: () -> DeviceProfile,
    private val now: () -> Long = System::currentTimeMillis,
    /** Whether an activity is showing, so Android's prompts can be started now rather than left for later. */
    private val foreground: () -> Boolean = { true },
    /** Delivrous's own package, to tell whether it is an app's installer of record. */
    private val selfPackage: String = "",
) {
    private val running = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val progress: StateFlow<Map<String, Progress>> = running

    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 16)
    val notices: SharedFlow<Notice> = _notices

    private val _queue = MutableStateFlow(QueueState())
    val queue: StateFlow<QueueState> = _queue

    /** Shows a notice again, for example the signer stop from the updates queue. */
    fun show(n: Notice) {
        _notices.tryEmit(n)
    }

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
    suspend fun prepare(asset: Asset, onProgress: (Float) -> Unit): Prepare =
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
        rules: AppRules? = null,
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
        val outcome = runInstall(prepared, pin, installed, null, background = false, onProgress)
        if (outcome is Outcome.Installed) {
            record(ref, summary.name, release, buildKey, prepared.downloadSha256.hex, pin, outcome.verified, newPin = existingPin == null, rules)
        }
        pipeline.discard(prepared)
        return outcome
    }

    fun discard(prepared: PreparedPackage) = pipeline.discard(prepared)

    // ---- The updates queue ---------------------------------------------------------------

    private val queueLock = Mutex()
    private var worker: Job? = null

    /** Puts an app at the end of the queue, unless it is already in it. */
    fun update(packageName: String) {
        scope.launch { enqueue(packageName) }
    }

    /** As [update], returning once the app is in the queue. */
    suspend fun enqueue(packageName: String) {
        val app = db.apps().get(packageName) ?: return
        queueLock.withLock {
            val q = _queue.value
            if (q.running?.packageName == packageName || q.waiting.any { it.packageName == packageName }) return@withLock
            _queue.value = q.copy(
                waiting = q.waiting + Waiting(packageName, app.name, app.latestVersionName),
                needsYou = q.needsYou.filterNot { it.packageName == packageName },
            )
        }
        kick()
    }

    /** Takes an app out of the queue before it starts. */
    fun removeFromQueue(packageName: String) = _queue.update { q -> q.copy(waiting = q.waiting.filterNot { it.packageName == packageName }) }

    /** Moves a waiting app one place up (-1) or down (+1). */
    fun move(packageName: String, by: Int) = _queue.update { q ->
        val list = q.waiting.toMutableList()
        val from = list.indexOfFirst { it.packageName == packageName }
        if (from < 0) return@update q
        val item = list.removeAt(from)
        list.add((from + by).coerceIn(0, list.size), item)
        q.copy(waiting = list)
    }

    /** Pauses the queue after the app now installing; resuming picks up where it left off. */
    fun setPaused(paused: Boolean) {
        _queue.update { it.copy(paused = paused) }
        if (!paused) scope.launch { kick() }
    }

    /** Clears an entry of "Needs you", for example after the user reviewed it. */
    fun dismiss(packageName: String) = _queue.update { q -> q.copy(needsYou = q.needsYou.filterNot { it.packageName == packageName }) }

    /** Waits until the queue has nothing waiting or running, as the background check does before it ends. */
    suspend fun idle() {
        _queue.takeWhile { it.running != null || (it.waiting.isNotEmpty() && !it.paused) }.collect {}
    }

    private suspend fun kick() = queueLock.withLock {
        if (worker?.isActive == true) return@withLock
        worker = scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            val next = queueLock.withLock {
                val q = _queue.value
                val head = q.waiting.firstOrNull()
                if (q.paused || head == null) {
                    _queue.value = q.copy(running = null)
                    null
                } else {
                    _queue.value = q.copy(running = head, waiting = q.waiting.drop(1))
                    head
                }
            } ?: return
            set(next.packageName, Progress(0f, Step.DOWNLOADING))
            try {
                runUpdate(next.packageName)
            } finally {
                running.update { it - next.packageName }
                _queue.update { it.copy(running = null) }
            }
        }
    }

    private fun attention(a: Attention) = _queue.update { q -> q.copy(needsYou = q.needsYou.filterNot { it.packageName == a.packageName } + a) }

    private suspend fun runUpdate(packageName: String) {
        val app = db.apps().get(packageName) ?: return
        val outcome = installRelease(app, background = !foreground()) { adapter, ref ->
            when (val r = adapter.latest(ref, app.betaBuilds, etag = null)) {
                is LatestCheck.Found -> r.release
                else -> null
            }
        }
        report(app, outcome)
    }

    private fun report(app: AppEntity, outcome: Attempt) {
        when (outcome) {
            is Attempt.Done -> when (val o = outcome.outcome) {
                is Outcome.Installed -> _notices.tryEmit(Notice.Installed(app.name, outcome.release.versionName))
                is Outcome.Stopped -> stopped(app, outcome.release.versionName, o.problem)
                is Outcome.SignerChanged -> {
                    val n = Notice.SignerChanged(
                        app = app.name,
                        packageName = app.packageName,
                        installedVersion = installedApps.get(app.packageName)?.versionName ?: app.installedVersionName,
                        version = outcome.release.versionName,
                        pinned = o.pinned.map { Signer(it, null) },
                        found = o.found,
                        releasePage = outcome.releasePage,
                    )
                    attention(Attention.SignerChanged(app.packageName, app.name, outcome.release.versionName, n))
                    _notices.tryEmit(n)
                }
                Outcome.WaitingForYou -> Unit
            }
            is Attempt.Failed -> stopped(app, null, outcome.problem)
        }
    }

    private fun stopped(app: AppEntity, version: String?, problem: Problem) {
        attention(Attention.Stopped(app.packageName, app.name, version, problem))
        _notices.tryEmit(Notice.Stopped(app.name, problem))
    }

    // ---- Hold, skip, go back -------------------------------------------------------------

    /** Holds an app at its installed version, or lets it update again. */
    suspend fun hold(packageName: String, held: Boolean) {
        val app = db.apps().get(packageName) ?: return
        db.apps().upsert(app.copy(heldAtVersion = if (held) app.installedVersionName ?: "" else null))
    }

    /** Skips one release: the next one counts as an update again. */
    suspend fun skip(packageName: String, version: String?) {
        val app = db.apps().get(packageName) ?: return
        db.apps().upsert(app.copy(skippedVersion = version))
    }

    /** Saves an app's rules from its page. */
    suspend fun setRules(packageName: String, change: (AppEntity) -> AppEntity) {
        val app = db.apps().get(packageName) ?: return
        db.apps().upsert(change(app))
    }

    /** Stops following an app. Nothing is uninstalled. */
    suspend fun unfollow(packageName: String) = db.apps().delete(packageName)

    /** Every release of a followed app, newest first, for its page's version list. */
    suspend fun releases(packageName: String): List<Release>? {
        val app = db.apps().get(packageName) ?: return null
        val (adapter, ref) = target(app) ?: return null
        return guarded({ null }) { adapter.releases(ref, includeBeta = app.betaBuilds) }
    }

    /**
     * Installs release [tag] of a followed app: a reinstall of the same
     * version, or an older one when the user chose it with [olderChosen].
     * Both checks still apply; Android may still refuse to go back.
     */
    suspend fun installVersion(packageName: String, tag: String, olderChosen: Boolean, onProgress: (Progress) -> Unit = {}): Attempt {
        val app = db.apps().get(packageName) ?: return Attempt.Failed(Problem.NOT_FOUND)
        return installRelease(app, background = false, olderChosen = olderChosen, onProgress = onProgress) { adapter, ref ->
            adapter.releases(ref, includeBeta = true).firstOrNull { it.tag == tag }?.let { adapter.complete(ref, it) }
        }.also {
            if (it is Attempt.Done && it.outcome is Outcome.SignerChanged) report(app, it)
            // Going back holds the app there, or the next check would update it straight away.
            if (olderChosen && it is Attempt.Done && it.outcome is Outcome.Installed) hold(packageName, true)
        }
    }

    /**
     * Hands an app's updates over to Delivrous: reinstalls the version on the
     * phone (same file, same signer, data kept), or the newest one when the
     * source no longer offers it. Android asks the user once; afterwards
     * Delivrous is the app's installer and updates need no taps.
     */
    suspend fun handOver(packageName: String, onProgress: (Progress) -> Unit = {}): Attempt {
        val app = db.apps().get(packageName) ?: return Attempt.Failed(Problem.NOT_FOUND)
        val installed = installedApps.get(packageName)
        return installRelease(app, background = false, onProgress = onProgress) { adapter, ref ->
            sameOrNewest(adapter, ref, installed, app.betaBuilds)
        }
    }

    /** Whether Delivrous is already the installer of record of [packageName]. */
    fun installsUpdates(packageName: String): Boolean = installedApps.get(packageName)?.installerPackage == selfPackage

    /** Brings the installed versions in the database in line with the phone, after updates from elsewhere or an uninstall. */
    suspend fun refreshInstalled() {
        for (app in db.apps().all()) {
            val p = installedApps.get(app.packageName)
            if (p?.versionName != app.installedVersionName || p?.versionCode != app.installedVersionCode) {
                db.apps().upsert(app.copy(installedVersionName = p?.versionName, installedVersionCode = p?.versionCode))
            }
        }
    }

    // ---- Adopting apps already on the phone ----------------------------------------------

    /**
     * Checks whether [ref]'s release for the version on the phone (or its
     * newest) is signed like the installed copy. A signed F-Droid index states
     * the signer; elsewhere the build is downloaded and checked, then deleted.
     */
    suspend fun checkSigner(adapter: SourceAdapter, ref: AppRef, installed: InstalledPackage, filter: BuildFilter?, beta: Boolean): SignerCheck =
        guarded({ SignerCheck.Failed(it) }) {
            val release = sameOrNewest(adapter, ref, installed, beta) ?: return@guarded SignerCheck.Failed(Problem.NO_RELEASE)
            val (asset, key) = when (val c = choose(release, filter, null, null)) {
                is Chosen.Asset -> c.asset to c.key
                is Chosen.Problem -> return@guarded SignerCheck.Failed(c.problem)
            }
            asset.hints.signer?.let { stated ->
                return@guarded if (stated in installed.signers) {
                    SignerCheck.Same(release, asset, key, listOf(Signer(stated)))
                } else {
                    SignerCheck.Different(listOf(stated))
                }
            }
            when (val p = pipeline.prepare(asset)) {
                is Prepare.Stopped -> SignerCheck.Failed(problemOf(p.stop))
                is Prepare.Ready -> try {
                    val found = p.pkg.signers.map { it.digest }
                    when {
                        p.pkg.packageName != installed.packageName -> SignerCheck.Failed(Problem.WRONG_PACKAGE)
                        found.toSet() == installed.signers -> SignerCheck.Same(release, asset, key, p.pkg.signers)
                        else -> SignerCheck.Different(found)
                    }
                } finally {
                    pipeline.discard(p.pkg)
                }
            }
        }

    /**
     * Follows an app already on the phone without reinstalling it. Its pin is
     * the installed copy's signer, which [checkSigner] showed the source shares.
     */
    suspend fun adopt(ref: AppRef, name: String, installed: InstalledPackage, check: SignerCheck.Same, rules: AppRules) {
        val pkg = installed.packageName
        if (db.apps().get(pkg) != null) return
        db.apps().upsert(
            AppEntity(
                packageName = pkg,
                sourceId = ref.source.id,
                refPath = ref.path,
                name = name,
                installedVersionName = installed.versionName,
                installedVersionCode = installed.versionCode,
                latestTag = check.release.tag,
                latestVersionName = check.release.versionName,
                lastCheckedAt = now(),
                buildChoice = check.buildKey,
                betaBuilds = rules.betaBuilds,
                autoUpdate = rules.autoUpdate,
                alerts = rules.alerts,
                trackOnly = rules.trackOnly,
                skippedVersion = rules.skippedVersion,
                addedAt = now(),
            ),
        )
        val cn = check.signers.firstOrNull { it.digest in installed.signers }?.commonName
        db.pins().replace(pkg, installed.signers.map { PinEntity(pkg, it.hex, cn, now()) })
    }

    // ---- Shared --------------------------------------------------------------------------

    /** How an attempt to install a followed app's release ended. */
    sealed interface Attempt {
        data class Done(val release: Release, val outcome: Outcome, val releasePage: String?) : Attempt

        data class Failed(val problem: Problem) : Attempt
    }

    private suspend fun target(app: AppEntity): Pair<SourceAdapter, AppRef>? {
        val source = db.sources().get(app.sourceId) ?: return null
        val adapter = registry.forKind(source.kind) ?: return null
        return adapter to AppRef(source.toModel(), app.refPath)
    }

    private suspend fun sameOrNewest(adapter: SourceAdapter, ref: AppRef, installed: InstalledPackage?, beta: Boolean): Release? {
        val v = installed?.versionName?.let(UpdateChecker::normalise)
        if (v != null) {
            adapter.releases(ref, includeBeta = true).firstOrNull { UpdateChecker.normalise(it.versionName) == v || UpdateChecker.normalise(it.tag) == v }
                ?.let { return adapter.complete(ref, it) }
        }
        return (adapter.latest(ref, beta, etag = null) as? LatestCheck.Found)?.release
    }

    private sealed interface Chosen {
        data class Asset(val asset: dev.delivrous.core.model.Asset, val key: String?) : Chosen

        data class Problem(val problem: dev.delivrous.app.data.Problem) : Chosen
    }

    /** Picks the build; when two fit and nothing is saved, Obtainium's filter (if any) decides. */
    private fun choose(release: Release, filter: BuildFilter?, saved: String?, signers: Set<CertDigest>?): Chosen =
        when (val c = AssetSelector.select(release.assets, device(), saved, signers)) {
            is AssetChoice.Picked -> Chosen.Asset(c.asset, c.buildKey)
            is AssetChoice.NeedsChoice -> {
                val fits = filter?.let { f -> c.options.filter { f.accepts(it.asset.name) } }.orEmpty()
                val pick = fits.singleOrNull() ?: fits.firstOrNull { it.key == c.recommended }
                if (pick != null) Chosen.Asset(pick.asset, pick.key) else Chosen.Problem(Problem.NEEDS_CHOICE)
            }
            is AssetChoice.None -> Chosen.Problem(problemOf(c.reason))
        }

    private suspend fun installRelease(
        app: AppEntity,
        background: Boolean,
        olderChosen: Boolean = false,
        onProgress: (Progress) -> Unit = {},
        pick: suspend (SourceAdapter, AppRef) -> Release?,
    ): Attempt {
        // Whoever started it, the card's progress ends with the attempt.
        try {
            return attemptRelease(app, background, olderChosen, onProgress, pick)
        } finally {
            running.update { it - app.packageName }
        }
    }

    private suspend fun attemptRelease(
        app: AppEntity,
        background: Boolean,
        olderChosen: Boolean,
        onProgress: (Progress) -> Unit,
        pick: suspend (SourceAdapter, AppRef) -> Release?,
    ): Attempt {
        val packageName = app.packageName
        val (adapter, ref) = target(app) ?: return Attempt.Failed(Problem.NOT_FOUND)
        fun progress(p: Progress) {
            set(packageName, p)
            onProgress(p)
        }
        val release = guarded({ return Attempt.Failed(it) }) { pick(adapter, ref) } ?: return Attempt.Failed(Problem.NO_RELEASE)
        val page = adapter.releasePage(ref, release.tag)
        val installed = installedApps.get(packageName)
        val asset = when (val c = choose(release, null, app.buildChoice, installed?.signers)) {
            is Chosen.Asset -> c.asset
            is Chosen.Problem -> return Attempt.Failed(c.problem)
        }
        val pin = pinFor(packageName) ?: return Attempt.Failed(Problem.NO_PIN)
        val prepared = when (val p = pipeline.prepare(asset) { done, total ->
            val f = if (total != null && total > 0) done.toFloat() / total else 0f
            progress(if (f >= 1f) Progress(0.65f, Step.CHECKING_SHA256) else Progress(0.6f * f, Step.DOWNLOADING))
        }) {
            is Prepare.Stopped -> return Attempt.Done(release, Outcome.Stopped(problemOf(p.stop)), page)
            is Prepare.Ready -> p.pkg
        }
        try {
            val consent = if (olderChosen) DowngradeConsent.explicit(packageName, prepared.versionCode) else null
            val outcome = runInstall(prepared, pin, installed, consent, background, ::progress).let {
                // Android's "conflict" on an older version means it refuses to go back.
                if (olderChosen && it is Outcome.Stopped && it.problem == Problem.ANDROID_CONFLICT) Outcome.Stopped(Problem.ANDROID_DOWNGRADE) else it
            }
            when (outcome) {
                is Outcome.Installed -> record(ref, app.name, release, app.buildChoice, prepared.downloadSha256.hex, pin, outcome.verified, newPin = false, null)
                Outcome.WaitingForYou -> attention(
                    Attention.Confirm(packageName, app.name, release.versionName, pendingConfirm ?: Intent()),
                )
                else -> Unit
            }
            return Attempt.Done(release, outcome, page)
        } finally {
            pipeline.discard(prepared)
        }
    }

    /** The prompt of the last install left waiting for the user. */
    private var pendingConfirm: Intent? = null

    private suspend fun runInstall(
        prepared: PreparedPackage,
        pin: Pin,
        installed: InstalledPackage?,
        downgrade: DowngradeConsent?,
        background: Boolean,
        onProgress: (Progress) -> Unit,
    ): Outcome {
        var verified: VerifiedPackage? = null
        var outcome: Outcome = Outcome.Stopped(Problem.ANDROID_FAILED)
        val flow = pipeline.install(prepared, pin, installed, downgrade)
        // In the background Android's prompt can't be shown: leave it in "Needs you" and stop waiting.
        flow.takeWhile { step ->
            !(background && step is InstallStep.Android && step.event is InstallEvent.NeedsConfirmation).also { waits ->
                if (waits) {
                    pendingConfirm = ((step as InstallStep.Android).event as InstallEvent.NeedsConfirmation).confirm
                    outcome = Outcome.WaitingForYou
                }
            }
        }.collect { step ->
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
                                FailureKind.DOWNGRADE -> Problem.ANDROID_DOWNGRADE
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
        downloadSha256: String,
        pin: Pin,
        verified: VerifiedPackage,
        newPin: Boolean,
        rules: AppRules?,
    ) {
        val pkg = verified.packageName
        val existing = db.apps().get(pkg)
        val base = existing ?: AppEntity(packageName = pkg, sourceId = ref.source.id, refPath = ref.path, name = name, addedAt = now()).let { a ->
            if (rules == null) a else a.copy(betaBuilds = rules.betaBuilds, autoUpdate = rules.autoUpdate, alerts = rules.alerts, trackOnly = rules.trackOnly)
        }
        // Going back keeps the newest release known, so the app page still offers it.
        val wentBack = existing?.installedVersionCode?.let { verified.versionCode < it } == true && existing.latestTag != null
        val app = base.copy(
            sourceId = ref.source.id,
            refPath = ref.path,
            installedVersionName = release.versionName,
            installedVersionCode = verified.versionCode,
            latestTag = if (wentBack) existing.latestTag else release.tag,
            latestVersionName = if (wentBack) existing.latestVersionName else release.versionName,
            lastCheckedAt = now(),
            lastVerifiedSha256 = downloadSha256,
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

    /** After the user chose to uninstall an app, forget it and its pin, so adding it again pins the new key. */
    suspend fun forgetIfUninstalled(packageName: String): Boolean {
        if (installedApps.get(packageName) != null) return false
        db.apps().delete(packageName)
        dismiss(packageName)
        return true
    }

    private fun set(packageName: String, p: Progress) = running.update { it + (packageName to p) }

    /** Runs a source call, turning its failures into a [Problem]. */
    private suspend inline fun <T> guarded(onProblem: (Problem) -> T, block: () -> T): T = try {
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
