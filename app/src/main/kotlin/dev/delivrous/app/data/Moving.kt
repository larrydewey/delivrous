package dev.delivrous.app.data

import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.model.AppRules
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.core.model.SourceKind
import dev.delivrous.engine.install.InstalledApps
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.Origins
import dev.delivrous.sources.api.SourceAdapter
import dev.delivrous.sources.api.SourceException
import java.io.IOException

/** [TakeoverPorts] backed by the database, the sources and the install engine. */
class AppTakeoverPorts(
    private val db: DelivrousDatabase,
    private val sources: SourcesRepository,
    private val delivery: Delivery,
    private val installedApps: InstalledApps,
) : TakeoverPorts {
    override suspend fun addedOrigins(): Set<String> = db.sources().all().mapNotNull { Origins.of(it.baseUrl) }.toSet()

    override suspend fun ensure(need: SourceNeed): Boolean {
        val r = when (need) {
            SourceNeed.GitHub -> sources.addGitHub()
            is SourceNeed.Forgejo -> sources.addForgejo(need.origin)
            is SourceNeed.GitLab -> sources.addGitLab(need.origin)
            // Only a well-known repository is added here: its key is built in. Others the user added already.
            is SourceNeed.Fdroid -> if (need.known != null) sources.addFdroid(need.address) else return true
        }
        return r is SourcesRepository.AddSource.Added || r is SourcesRepository.AddSource.AlreadyAdded
    }

    override suspend fun resolve(link: String): Pair<SourceAdapter, AppRef>? =
        (delivery.resolve(link) as? Delivery.Resolve.Found)?.let { it.adapter to it.ref }

    override fun installed(packageName: String): InstalledPackage? = installedApps.get(packageName)

    override suspend fun isFollowed(packageName: String): Boolean = db.apps().get(packageName) != null

    override suspend fun check(adapter: SourceAdapter, ref: AppRef, installed: InstalledPackage, filter: BuildFilter?, beta: Boolean): SignerCheck =
        delivery.checkSigner(adapter, ref, installed, filter, beta)

    override suspend fun adopt(ref: AppRef, name: String, installed: InstalledPackage, check: SignerCheck.Same, rules: AppRules) =
        delivery.adopt(ref, name, installed, check, rules)

    override fun installsUpdates(packageName: String): Boolean = delivery.installsUpdates(packageName)
}

/**
 * Following Delivrous itself, so it updates itself: from a Gneist forge the
 * user added that has a `delivrous` repository, else from GitHub. It is
 * followed only when the copy running now is signed with the release key,
 * and every later update must carry that key too.
 */
class SelfUpdate(
    private val db: DelivrousDatabase,
    private val adapters: Adapters,
    private val sources: SourcesRepository,
    private val delivery: Delivery,
    private val installedApps: InstalledApps,
    private val selfPackage: String,
) {
    sealed interface Result {
        data object Following : Result

        /** A debug or locally signed build: it has no releases to follow. */
        data object NotAReleaseBuild : Result

        data class Failed(val problem: Problem) : Result
    }

    suspend fun follow(): Result {
        if (db.apps().get(selfPackage) != null) return Result.Following
        val me = installedApps.get(selfPackage) ?: return Result.Failed(Problem.NOT_FOUND)
        if (me.signers != setOf(RELEASE_KEY)) return Result.NotAReleaseBuild
        var last: Problem = Problem.NOT_FOUND
        // Every 0.x release of Delivrous is published as a beta build, so following
        // itself includes beta builds; the user can turn that off on its app page.
        suspend fun tryFollow(adapter: SourceAdapter, ref: AppRef): Boolean = when (val c = delivery.checkSigner(adapter, ref, me, null, beta = true)) {
            is SignerCheck.Same -> {
                delivery.adopt(ref, "Delivrous", me, c, AppRules(betaBuilds = true))
                true
            }
            is SignerCheck.Different -> false.also { last = Problem.NOT_STATED_SIGNER }
            is SignerCheck.Failed -> false.also { last = c.problem }
        }
        for (forge in db.sources().all().filter { it.kind == SourceKind.GNEIST }.map { it.toModel() }) {
            val repo = quiet { adapters.gneist.browse(forge) }?.firstOrNull { it.ref.path.equals(REPO, ignoreCase = true) } ?: continue
            if (tryFollow(adapters.gneist, repo.ref)) return Result.Following
        }
        // No forge of the user's has it: GitHub, which is added only now that the user asked.
        sources.addGitHub()
        val github = db.sources().find(SourceKind.GITHUB, SourcesRepository.GITHUB) ?: return Result.Failed(last)
        if (tryFollow(adapters.github, AppRef(github.toModel(), GITHUB_REPO))) return Result.Following
        return Result.Failed(last)
    }

    private suspend fun <T> quiet(block: suspend () -> T): T? = try {
        block()
    } catch (_: SourceException) {
        null
    } catch (_: IOException) {
        null
    }

    companion object {
        /** SHA-256 of Delivrous's release signing certificate. Not the Gneist app's key. */
        val RELEASE_KEY: CertDigest = CertDigest.parse("aff15503f9e579155424f6d348b7c5736c104893986b5ddb994898fedd72bb76")!!
        const val REPO = "delivrous"
        const val GITHUB_REPO = "larrydewey/delivrous"
    }
}
