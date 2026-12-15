package dev.delivrous.engine.work

import dev.delivrous.core.data.db.AppDao
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.data.db.SourceDao
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.Source
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.LatestCheck
import dev.delivrous.sources.api.SourceException
import dev.delivrous.sources.api.SourceRegistry
import java.io.IOException

/** What one background check found. */
data class CheckSummary(val checked: Int, val updatesFound: Int, val failed: Int)

/**
 * Asks each followed app's source for its newest release and records it.
 * Held apps are skipped; a skipped version does not count as an update.
 */
class UpdateChecker(
    private val apps: AppDao,
    private val sources: SourceDao,
    private val registry: SourceRegistry,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun checkAll(followed: List<AppEntity>): CheckSummary {
        val bySource = sources.all().associateBy { it.id }
        var checked = 0
        var found = 0
        var failed = 0
        for (app in followed) {
            if (app.heldAtVersion != null) continue
            val src = bySource[app.sourceId] ?: continue
            val adapter = registry.forKind(src.kind) ?: continue
            checked++
            try {
                when (val r = adapter.latest(AppRef(src.toModel(), app.refPath), app.betaBuilds, app.latestEtag)) {
                    LatestCheck.NotModified -> apps.upsert(app.copy(lastCheckedAt = now()))
                    LatestCheck.NoRelease -> apps.upsert(app.copy(lastCheckedAt = now()))
                    is LatestCheck.Found -> {
                        val updated = app.copy(
                            latestTag = r.release.tag,
                            latestVersionName = r.release.versionName,
                            latestEtag = r.etag,
                            lastCheckedAt = now(),
                        )
                        apps.upsert(updated)
                        if (hasUpdate(updated)) found++
                    }
                }
            } catch (_: SourceException) {
                failed++
            } catch (_: IOException) {
                failed++
            }
        }
        return CheckSummary(checked, found, failed)
    }

    companion object {
        /** A newer release than the installed one, not skipped and not held. */
        fun hasUpdate(app: AppEntity): Boolean {
            val latest = app.latestVersionName ?: return false
            val installed = app.installedVersionName ?: return false
            if (app.heldAtVersion != null || latest == app.skippedVersion) return false
            return normalise(latest) != normalise(installed)
        }

        /** A version as written in a tag or a manifest, without a leading "v". */
        fun normalise(v: String) = v.trim().removePrefix("v").removePrefix("V")
    }
}

internal fun SourceEntity.toModel() = Source(id, kind, baseUrl, name, repoKey?.let(CertDigest::parse))
