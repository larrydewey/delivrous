package dev.delivrous.app.data

import dev.delivrous.auth.GrantLink
import dev.delivrous.auth.StoredToken
import dev.delivrous.auth.TokenVault
import dev.delivrous.core.data.db.AppDao
import dev.delivrous.core.data.db.SourceDao
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.Origins
import dev.delivrous.sources.api.SourceException
import dev.delivrous.sources.api.TokenCheck
import dev.delivrous.sources.fdroid.FdroidAdapter
import dev.delivrous.sources.forgejo.ForgejoAdapter
import dev.delivrous.sources.github.GitHubAdapter
import dev.delivrous.sources.gitlab.GitLabAdapter
import dev.delivrous.sources.gneist.GneistAdapter
import dev.delivrous.sources.gneist.GneistForge
import kotlinx.coroutines.flow.Flow
import java.io.IOException

fun SourceEntity.toModel() = Source(id, kind, baseUrl, name, repoKey?.let(CertDigest::parse))

/** One adapter per source kind, as the Sources screen needs them for adding and checking sources. */
class Adapters(
    val gneist: GneistAdapter,
    val github: GitHubAdapter,
    val forgejo: ForgejoAdapter,
    val gitlab: GitLabAdapter,
    val fdroid: FdroidAdapter,
)

/** Well-known F-Droid-style repositories and the keys that sign their indexes. */
enum class KnownRepo(val address: String, val title: String, val key: CertDigest) {
    FDROID("https://f-droid.org/repo", "F-Droid", CertDigest.parse("43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab")!!),
    IZZY("https://apt.izzysoft.de/fdroid/repo", "IzzyOnDroid", CertDigest.parse("3bf0d6abfeae2f401707b6d966be743bf0eee49c2561b9ba39073711f628937a")!!),
    ;

    companion object {
        fun of(address: String): KnownRepo? = entries.firstOrNull { it.address == address }
    }
}

/**
 * Sources Delivrous can offer to add in one tap when the user pastes a link
 * from them and has not added them yet. Nothing is requested until the user
 * says yes.
 */
enum class KnownSource(val host: String, val title: String, val kind: SourceKind) {
    GITHUB("github.com", "GitHub", SourceKind.GITHUB),
    GITLAB("gitlab.com", "GitLab", SourceKind.GITLAB),
    CODEBERG("codeberg.org", "Codeberg", SourceKind.FORGEJO),
    FDROID("f-droid.org", "F-Droid", SourceKind.FDROID),
    IZZY("apt.izzysoft.de", "IzzyOnDroid", SourceKind.FDROID),
    ;

    companion object {
        fun forLink(link: String): KnownSource? {
            val host = Origins.hostOf(link.trim())?.removePrefix("www.") ?: return null
            return entries.firstOrNull { it.host == host }
        }
    }
}

/** Adding and removing sources, and the tokens that go with them. */
class SourcesRepository(
    private val sources: SourceDao,
    private val apps: AppDao,
    private val adapters: Adapters,
    private val vault: TokenVault,
    private val hosts: HostAllowlist,
    private val now: () -> Long = System::currentTimeMillis,
) {
    val all: Flow<List<SourceEntity>> = sources.observeAll()
    val tokens: Flow<List<StoredToken>> = vault.tokens

    sealed interface AddSource {
        data class Added(val source: SourceEntity) : AddSource

        data class AlreadyAdded(val source: SourceEntity) : AddSource

        data object NotAnAddress : AddSource

        /** The address answers, but not as the kind of source the user picked. */
        data object NotThatKind : AddSource

        /** The Gneist forge is reachable but has no anonymous releases API. */
        data class NeedsNewerGneist(val version: String) : AddSource

        /** The repository signs its index with [found]: the user compares it before it is pinned. */
        data class ConfirmKey(val address: String, val found: CertDigest) : AddSource

        /** The repository's index is signed by [found], not the key the user gave. Nothing is added. */
        data class KeyMismatch(val expected: CertDigest, val found: CertDigest) : AddSource

        data object Offline : AddSource
    }

    /** Checks the forge with `GET /api/v1/info` and saves it. */
    suspend fun addGneist(input: String): AddSource {
        val origin = Origins.parse(input) ?: return AddSource.NotAnAddress
        sources.find(SourceKind.GNEIST, origin)?.let { return AddSource.AlreadyAdded(it) }
        val forge = when (val p = checked { hosts.whileAdding(origin) { adapters.gneist.probe(origin) } }) {
            is Checked.Failed -> return p.result
            is Checked.Ok -> p.value
        }
        if (!forge.publicReleases) return AddSource.NeedsNewerGneist(forge.version)
        return insert(SourceKind.GNEIST, origin, forge.siteName)
    }

    /** Adds GitHub. Nothing is requested until the user follows an app on it. */
    suspend fun addGitHub(): AddSource {
        sources.find(SourceKind.GITHUB, GITHUB)?.let { return AddSource.AlreadyAdded(it) }
        return insert(SourceKind.GITHUB, GITHUB, "GitHub")
    }

    /** Checks a Forgejo or Gitea server (Codeberg, say) with `GET /api/v1/version` and saves it. */
    suspend fun addForgejo(input: String): AddSource {
        val origin = Origins.parse(input) ?: return AddSource.NotAnAddress
        sources.find(SourceKind.FORGEJO, origin)?.let { return AddSource.AlreadyAdded(it) }
        (checked { hosts.whileAdding(origin) { adapters.forgejo.probe(origin) } } as? Checked.Failed)?.let { return it.result }
        return insert(SourceKind.FORGEJO, origin, if (origin == CODEBERG) "Codeberg" else origin.removePrefix("https://"))
    }

    /** Checks a GitLab server with one public API request and saves it. */
    suspend fun addGitLab(input: String): AddSource {
        val origin = Origins.parse(input) ?: return AddSource.NotAnAddress
        sources.find(SourceKind.GITLAB, origin)?.let { return AddSource.AlreadyAdded(it) }
        (checked { hosts.whileAdding(origin) { adapters.gitlab.probe(origin) } } as? Checked.Failed)?.let { return it.result }
        return insert(SourceKind.GITLAB, origin, if (origin == GITLAB) "GitLab" else origin.removePrefix("https://"))
    }

    /**
     * Reads an F-Droid-style repository's signed entry and saves the repository
     * with its signing key pinned. The key is the one in [key], in a
     * `?fingerprint=` of the address, or a well-known repository's; without
     * any, the user is shown the key found and asked to confirm it.
     */
    suspend fun addFdroid(input: String, key: CertDigest? = null): AddSource {
        val address = FdroidAdapter.repoAddress(input) ?: return AddSource.NotAnAddress
        sources.find(SourceKind.FDROID, address)?.let { return AddSource.AlreadyAdded(it) }
        val known = KnownRepo.of(address)
        val expected = key ?: FdroidAdapter.fingerprintIn(input) ?: known?.key
        val probe = when (val p = checked { hosts.whileAdding(address) { adapters.fdroid.probe(address) } }) {
            is Checked.Failed -> return p.result
            is Checked.Ok -> p.value
        }
        if (expected == null) return AddSource.ConfirmKey(address, probe.signer)
        if (probe.signer != expected) return AddSource.KeyMismatch(expected, probe.signer)
        val name = known?.title ?: Origins.hostOf(address).orEmpty()
        return insert(SourceKind.FDROID, address, name, expected)
    }

    /** Adds a well-known source, with its repository key pinned when it is an F-Droid-style one. */
    suspend fun addKnown(known: KnownSource): AddSource = when (known) {
        KnownSource.GITHUB -> addGitHub()
        KnownSource.GITLAB -> addGitLab(GITLAB)
        KnownSource.CODEBERG -> addForgejo(CODEBERG)
        KnownSource.FDROID -> addFdroid(KnownRepo.FDROID.address)
        KnownSource.IZZY -> addFdroid(KnownRepo.IZZY.address)
    }

    /** Whether the well-known source is one of the user's sources already. */
    suspend fun has(known: KnownSource): Boolean = sources.all().any { Origins.hostOf(it.baseUrl) == known.host && it.kind == known.kind }

    private sealed interface Checked<out T> {
        data class Ok<T>(val value: T) : Checked<T>

        data class Failed(val result: AddSource) : Checked<Nothing>
    }

    /** Runs a probe of an address the user typed: no answer is [AddSource.Offline], a wrong one [AddSource.NotThatKind]. */
    private suspend fun <T> checked(probe: suspend () -> T): Checked<T> = try {
        Checked.Ok(probe())
    } catch (_: SourceException) {
        Checked.Failed(AddSource.NotThatKind)
    } catch (_: IOException) {
        Checked.Failed(AddSource.Offline)
    }

    private suspend fun insert(kind: SourceKind, baseUrl: String, name: String, key: CertDigest? = null): AddSource {
        val entity = SourceEntity(kind = kind, baseUrl = baseUrl, name = name, repoKey = key?.hex, addedAt = now())
        val id = sources.insert(entity)
        syncHosts()
        return AddSource.Added(entity.copy(id = id))
    }

    /** Reads the forge's info again, for the status line on the Sources screen. */
    suspend fun probe(source: SourceEntity): GneistForge = adapters.gneist.probe(source.baseUrl)

    sealed interface AddToken {
        data object Stored : AddToken

        /** The source refused the token: expired, ended, or mistyped. */
        data object Refused : AddToken

        /** The code names another forge than the one the user is scanning for. */
        data class WrongForge(val named: String) : AddToken

        data class NeedsNewerGneist(val version: String) : AddToken

        data object NotAForge : AddToken

        /** What was pasted cannot be a token: empty, too long, or with spaces. */
        data object NotAToken : AddToken

        data object Offline : AddToken
    }

    /**
     * Stores a scanned token for [source] after one check with the forge.
     * The grant must name [source]'s own origin: a code from anywhere else
     * could point Delivrous at a fake forge, so it never adds a forge.
     */
    suspend fun addToken(source: SourceEntity, grant: GrantLink): AddToken {
        if (grant.forge != source.baseUrl) return AddToken.WrongForge(grant.forge)
        return try {
            val forge = adapters.gneist.probe(source.baseUrl)
            if (!forge.releasesRead) return AddToken.NeedsNewerGneist(forge.version)
            store(source, grant.token, adapters.gneist.checkToken(source.baseUrl, grant.token))
        } catch (_: SourceException) {
            AddToken.NotAForge
        } catch (_: IOException) {
            AddToken.Offline
        }
    }

    /**
     * Stores a token the user pasted for GitHub or GitLab, after one check
     * with that source. It is kept in the Keystore-encrypted vault and sent
     * only to that source's API.
     */
    suspend fun addPastedToken(source: SourceEntity, pasted: String): AddToken {
        val token = pasted.trim()
        if (!PASTED_TOKEN.matches(token)) return AddToken.NotAToken
        return try {
            val check = when (source.kind) {
                SourceKind.GITHUB -> adapters.github.checkToken(token)
                SourceKind.GITLAB -> adapters.gitlab.checkToken(source.baseUrl, token)
                else -> return AddToken.NotAForge
            }
            store(source, token, check)
        } catch (_: SourceException) {
            AddToken.NotAForge
        } catch (_: IOException) {
            AddToken.Offline
        }
    }

    private suspend fun store(source: SourceEntity, token: String, check: TokenCheck): AddToken = when (check) {
        TokenCheck.REFUSED -> AddToken.Refused
        TokenCheck.OK -> {
            vault.put(source.baseUrl, token)
            AddToken.Stored
        }
    }

    suspend fun removeToken(baseUrl: String) = vault.remove(baseUrl)

    /** Updates the host guard at once, without waiting for the database to report the change. */
    private suspend fun syncHosts() = hosts.setSources(sources.all().map { it.toModel() })

    sealed interface Remove {
        data object Removed : Remove

        /** Apps still come from this source: remove them first. */
        data class InUse(val apps: Int) : Remove
    }

    suspend fun remove(source: SourceEntity): Remove {
        val n = apps.countForSource(source.id)
        if (n > 0) return Remove.InUse(n)
        vault.remove(source.baseUrl)
        if (source.kind == SourceKind.FDROID) adapters.fdroid.forget(source.toModel())
        sources.delete(source)
        syncHosts()
        return Remove.Removed
    }

    companion object {
        const val GITHUB = "https://github.com"
        const val GITLAB = "https://gitlab.com"
        const val CODEBERG = "https://codeberg.org"
        private val PASTED_TOKEN = Regex("^[A-Za-z0-9_.~+/=-]{8,512}$")
    }
}
