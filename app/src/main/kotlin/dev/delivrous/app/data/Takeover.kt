package dev.delivrous.app.data

import dev.delivrous.core.model.AppRules
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.Origins
import dev.delivrous.sources.api.SourceAdapter
import dev.delivrous.sources.api.SourceException
import java.io.IOException

/** Where one app stands while Delivrous takes it over from Obtainium or adopts it. */
sealed interface MoveState {
    data object Checking : MoveState

    /** Followed, signer matches; Android still lists another installer, so updates need one hand-over. */
    data object Ready : MoveState

    data object HandingOver : MoveState

    /** Delivrous updates this. */
    data object HandedOver : MoveState

    /** The source's release is signed by another key than the copy on the phone: held back, nothing changed. */
    data class DifferentSigner(val found: List<CertDigest>) : MoveState

    /** No source Delivrous supports, or one the user has to add first. */
    data class NeedsSource(val reason: ObtainiumMapping.Reason) : MoveState

    /** In the export but not on this phone: add it from its link like any app. */
    data class NotInstalled(val link: String?) : MoveState

    data class Failed(val problem: Problem) : MoveState
}

/** What taking over an app needs from the rest of Delivrous, so it can be tested without Android. */
interface TakeoverPorts {
    /** Origins of the sources the user has. */
    suspend fun addedOrigins(): Set<String>

    /** Adds the source an app needs, with a well-known repository's key. False if it couldn't be added. */
    suspend fun ensure(need: SourceNeed): Boolean

    suspend fun resolve(link: String): Pair<SourceAdapter, AppRef>?

    fun installed(packageName: String): InstalledPackage?

    suspend fun isFollowed(packageName: String): Boolean

    suspend fun check(adapter: SourceAdapter, ref: AppRef, installed: InstalledPackage, filter: BuildFilter?, beta: Boolean): SignerCheck

    suspend fun adopt(ref: AppRef, name: String, installed: InstalledPackage, check: SignerCheck.Same, rules: AppRules)

    /** Whether Delivrous is the app's installer of record already. */
    fun installsUpdates(packageName: String): Boolean
}

/**
 * Moving over from Obtainium (spec flow 7): map each app, add the sources
 * they need, check each app's signer against the copy on the phone, and
 * follow the ones that match. Nothing is installed here; the hand-over runs
 * one app at a time from the Migrate screen.
 */
class Takeover(private val ports: TakeoverPorts) {
    suspend fun plan(apps: List<ObtainiumApp>): List<ObtainiumMapping> {
        val origins = ports.addedOrigins()
        return apps.distinctBy { it.packageName }.map { ObtainiumImport.map(it, origins) }
    }

    /** The sources the mapped apps need that the user doesn't have yet, to name them before importing. */
    suspend fun missingSources(plan: List<ObtainiumMapping>): List<SourceNeed> {
        val origins = ports.addedOrigins()
        return plan.filterIsInstance<ObtainiumMapping.Mapped>().map { it.need }.distinct().filter { need ->
            when (need) {
                SourceNeed.GitHub -> SourcesRepository.GITHUB !in origins
                is SourceNeed.Forgejo -> need.origin !in origins
                is SourceNeed.GitLab -> need.origin !in origins
                is SourceNeed.Fdroid -> Origins.of(need.address) !in origins
            }
        }
    }

    /** Checks and follows one app. */
    suspend fun take(mapping: ObtainiumMapping): MoveState {
        val app = mapping.app
        val installed = ports.installed(app.packageName)
        if (mapping is ObtainiumMapping.NeedsSource) {
            return if (installed == null) MoveState.NotInstalled(null) else MoveState.NeedsSource(mapping.reason)
        }
        mapping as ObtainiumMapping.Mapped
        if (installed == null) return MoveState.NotInstalled(mapping.link)
        if (ports.isFollowed(app.packageName)) return if (ports.installsUpdates(app.packageName)) MoveState.HandedOver else MoveState.Ready
        if (!ports.ensure(mapping.need)) return MoveState.Failed(Problem.OFFLINE)
        val (adapter, ref) = ports.resolve(mapping.link) ?: return MoveState.NeedsSource(ObtainiumMapping.Reason.ADD_SOURCE_FIRST)
        return when (val c = ports.check(adapter, ref, installed, mapping.buildFilter, mapping.rules.betaBuilds)) {
            is SignerCheck.Different -> MoveState.DifferentSigner(c.found)
            is SignerCheck.Failed -> MoveState.Failed(c.problem)
            is SignerCheck.Same -> {
                ports.adopt(ref, app.name, installed, c, mapping.rules)
                if (ports.installsUpdates(app.packageName)) MoveState.HandedOver else MoveState.Ready
            }
        }
    }

    companion object {
        /** Obtainium's packages: its installs are what the hand-over moves across. */
        val OBTAINIUM = setOf("dev.imranr.obtainium", "dev.imranr.obtainium.fdroid")
    }
}

/** An app on the phone that Delivrous didn't install, and what was found for it. */
data class Candidate(
    val packageName: String,
    val label: String,
    val installed: InstalledPackage,
    val match: CandidateMatch,
)

sealed interface CandidateMatch {
    /** A source has it, signed like the copy on the phone: pre-ticked. */
    data class Matched(val ref: AppRef, val sourceName: String, val check: SignerCheck.Same) : CandidateMatch

    /** A source has it, but signed by another key. */
    data class OtherSigner(val sourceName: String, val found: List<CertDigest>) : CandidateMatch

    data object NoSource : CandidateMatch
}

/**
 * Adopting apps already on the phone (spec flow 2): each one is looked up in
 * the F-Droid-style repositories and Gneist forges the user added, by
 * package name, and the match is kept only if its signer agrees.
 */
class Adoption(
    private val sources: suspend () -> List<dev.delivrous.core.model.Source>,
    private val adapters: Adapters,
    private val delivery: Delivery,
) {
    suspend fun find(installed: List<Pair<InstalledPackage, String>>, onEach: (Candidate) -> Unit) {
        val all = sources()
        val repos = all.filter { it.kind == SourceKind.FDROID }
        val forges = all.filter { it.kind == SourceKind.GNEIST }
        // One listing per forge; repo names are matched to app labels and package names.
        val forgeApps = forges.associateWith { f -> quiet { adapters.gneist.browse(f) }.orEmpty() }
        for ((pkg, label) in installed) {
            var other: CandidateMatch.OtherSigner? = null
            var matched: CandidateMatch.Matched? = null
            val refs = buildList {
                for (repo in repos) {
                    val ref = AppRef(repo, pkg.packageName)
                    if (quiet { adapters.fdroid.summary(ref) } != null) add(Triple(adapters.fdroid as SourceAdapter, ref, repo.name))
                }
                for ((forge, list) in forgeApps) {
                    val hit = list.firstOrNull { it.packageName == pkg.packageName } ?: list.firstOrNull { sameName(it.name, label, pkg.packageName) }
                    if (hit != null) add(Triple(adapters.gneist as SourceAdapter, hit.ref, forge.name))
                }
            }
            for ((adapter, ref, name) in refs) {
                when (val c = delivery.checkSigner(adapter, ref, pkg, null, beta = false)) {
                    is SignerCheck.Same -> {
                        matched = CandidateMatch.Matched(ref, name, c)
                        break
                    }
                    is SignerCheck.Different -> other = CandidateMatch.OtherSigner(name, c.found)
                    is SignerCheck.Failed -> Unit
                }
            }
            onEach(Candidate(pkg.packageName, label, pkg, matched ?: other ?: CandidateMatch.NoSource))
        }
    }

    private fun sameName(repo: String, label: String, packageName: String): Boolean {
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val r = norm(repo)
        return r.isNotEmpty() && (r == norm(label) || r == norm(packageName.substringAfterLast('.')))
    }

    private suspend fun <T> quiet(block: suspend () -> T): T? = try {
        block()
    } catch (_: SourceException) {
        null
    } catch (_: IOException) {
        null
    }
}
