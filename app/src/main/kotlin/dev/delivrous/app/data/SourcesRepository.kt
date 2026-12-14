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
import dev.delivrous.sources.gneist.GneistAdapter
import dev.delivrous.sources.gneist.GneistForge
import dev.delivrous.sources.gneist.TokenCheck
import kotlinx.coroutines.flow.Flow
import java.io.IOException

fun SourceEntity.toModel() = Source(id, kind, baseUrl, name, repoKey?.let(CertDigest::parse))

/** Adding and removing sources, and the read-only tokens that go with them. */
class SourcesRepository(
    private val sources: SourceDao,
    private val apps: AppDao,
    private val gneist: GneistAdapter,
    private val vault: TokenVault,
    private val hosts: HostAllowlist,
    private val now: () -> Long = System::currentTimeMillis,
) {
    val all: Flow<List<SourceEntity>> = sources.observeAll()
    val tokens: Flow<List<StoredToken>> = vault.tokens

    sealed interface AddForge {
        data class Added(val source: SourceEntity, val forge: GneistForge) : AddForge

        data class AlreadyAdded(val source: SourceEntity) : AddForge

        data object NotAnAddress : AddForge

        data object NotAForge : AddForge

        /** The forge is reachable but has no anonymous releases API. */
        data class NeedsNewerGneist(val version: String) : AddForge

        data object Offline : AddForge
    }

    /** Checks the forge with `GET /api/v1/info` and saves it. */
    suspend fun addGneist(input: String): AddForge {
        val origin = Origins.parse(input) ?: return AddForge.NotAnAddress
        sources.find(SourceKind.GNEIST, origin)?.let { return AddForge.AlreadyAdded(it) }
        val forge = try {
            hosts.whileAdding(origin) { gneist.probe(origin) }
        } catch (_: SourceException) {
            return AddForge.NotAForge
        } catch (_: IOException) {
            return AddForge.Offline
        }
        if (!forge.publicReleases) return AddForge.NeedsNewerGneist(forge.version)
        val entity = SourceEntity(kind = SourceKind.GNEIST, baseUrl = origin, name = forge.siteName, addedAt = now())
        val id = sources.insert(entity)
        syncHosts()
        return AddForge.Added(entity.copy(id = id), forge)
    }

    /** Reads the forge's info again, for the status line on the Sources screen. */
    suspend fun probe(source: SourceEntity): GneistForge = gneist.probe(source.baseUrl)

    sealed interface AddToken {
        data object Stored : AddToken

        /** The forge refused the token: expired, ended, or mistyped. */
        data object Refused : AddToken

        /** The code names another forge than the one the user is scanning for. */
        data class WrongForge(val named: String) : AddToken

        data class NeedsNewerGneist(val version: String) : AddToken

        data object NotAForge : AddToken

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
            val forge = gneist.probe(source.baseUrl)
            if (!forge.releasesRead) return AddToken.NeedsNewerGneist(forge.version)
            when (gneist.checkToken(source.baseUrl, grant.token)) {
                TokenCheck.REFUSED -> AddToken.Refused
                TokenCheck.OK -> {
                    vault.put(source.baseUrl, grant.token)
                    AddToken.Stored
                }
            }
        } catch (_: SourceException) {
            AddToken.NotAForge
        } catch (_: IOException) {
            AddToken.Offline
        }
    }

    suspend fun removeToken(forge: String) = vault.remove(forge)

    /** Updates the host guard at once, without waiting for the database to report the change. */
    private suspend fun syncHosts() = hosts.setSources(sources.all().map { it.baseUrl })

    sealed interface Remove {
        data object Removed : Remove

        /** Apps still come from this source: remove them first. */
        data class InUse(val apps: Int) : Remove
    }

    suspend fun remove(source: SourceEntity): Remove {
        val n = apps.countForSource(source.id)
        if (n > 0) return Remove.InUse(n)
        vault.remove(source.baseUrl)
        sources.delete(source)
        syncHosts()
        return Remove.Removed
    }
}
