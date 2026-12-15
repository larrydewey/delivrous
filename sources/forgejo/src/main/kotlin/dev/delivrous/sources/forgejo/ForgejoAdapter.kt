package dev.delivrous.sources.forgejo

import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.Release
import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.AppSummary
import dev.delivrous.sources.api.Checksums
import dev.delivrous.sources.api.LatestCheck
import dev.delivrous.sources.api.Origins
import dev.delivrous.sources.api.SourceAdapter
import dev.delivrous.sources.api.SourceException
import dev.delivrous.sources.api.SourceHttp
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response

@Serializable
internal data class VersionDto(val version: String = "")

@Serializable
internal data class RepoDto(
    val name: String,
    @SerialName("full_name") val fullName: String = "",
    val description: String? = null,
    val private: Boolean = false,
)

@Serializable
internal data class ReleaseDto(
    @SerialName("tag_name") val tag: String,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val assets: List<AssetDto> = emptyList(),
)

@Serializable
internal data class AssetDto(
    val name: String,
    val size: Long? = null,
    @SerialName("browser_download_url") val url: String,
)

/** What a Forgejo or Gitea server says about itself, read before it is added. */
data class ForgejoServer(val origin: String, val version: String)

/**
 * Forgejo and Gitea servers, Codeberg among them, read anonymously through
 * `/api/v1/`. Their API publishes no digest, so a release's files get one
 * only from a checksum file in the same release; without it, nothing from
 * that release is installed.
 */
class ForgejoAdapter(client: OkHttpClient) : SourceAdapter {
    private val http = SourceHttp(client)
    override val kind = SourceKind.FORGEJO

    /** Reads `GET /api/v1/version`. Throws [SourceException.BadResponse] when the address is not Forgejo or Gitea. */
    suspend fun probe(origin: String): ForgejoServer {
        val base = base(origin)
        val v = http.get(base.newBuilder().addPathSegments("api/v1/version").build()) { r ->
            if (r.code == 200) SourceHttp.decode(r, VersionDto.serializer()) else throw SourceException.BadResponse("not a Forgejo server (HTTP ${r.code})")
        }
        if (v.version.isBlank()) throw SourceException.BadResponse("not a Forgejo server")
        return ForgejoServer(Origins.parse(base.toString())!!, v.version)
    }

    /** Recognises `https://server/{owner}/{repo}` and deeper pages, on a server the user added. */
    override fun recognise(url: String, sources: List<Source>): AppRef? {
        val source = sources.firstOrNull { it.kind == SourceKind.FORGEJO && Origins.sameOrigin(url, it.baseUrl) } ?: return null
        val s = url.trim().toHttpUrlOrNull()?.pathSegments?.filter { it.isNotEmpty() } ?: return null
        if (s.size < 2 || s[0].lowercase() in RESERVED) return null
        val repo = s[1].removeSuffix(".git")
        if (!NAME.matches(s[0]) || !NAME.matches(repo)) return null
        return AppRef(source, "${s[0]}/$repo")
    }

    override fun releasePage(ref: AppRef, tag: String): String = base(ref.source.baseUrl).newBuilder()
        .addPathSegments(ref.path).addPathSegment("releases").addPathSegment("tag").addPathSegment(tag).build().toString()

    override suspend fun summary(ref: AppRef): AppSummary {
        val repo = http.get(repoUrl(ref)) { r -> ok(r, RepoDto.serializer()) }
        return AppSummary(ref = ref, name = repo.name, description = repo.description.orEmpty(), isPrivate = repo.private)
    }

    override suspend fun releases(ref: AppRef, includeBeta: Boolean): List<Release> =
        http.get(listUrl(ref, 30)) { r -> ok(r, ListSerializer(ReleaseDto.serializer())) }
            .filter { !it.draft && (includeBeta || !it.prerelease) }
            .map { it.toRelease(ref) }
            .sortedByDescending { it.publishedAtEpochMs }

    override suspend fun latest(ref: AppRef, includeBeta: Boolean, etag: String?): LatestCheck {
        val found = if (includeBeta) {
            http.get(listUrl(ref, 10), etag) { r ->
                if (r.code == 304) return@get LatestCheck.NotModified
                val newest = ok(r, ListSerializer(ReleaseDto.serializer())).filter { !it.draft }
                    .maxByOrNull { SourceHttp.epochMs(it.publishedAt ?: it.createdAt) } ?: return@get LatestCheck.NoRelease
                LatestCheck.Found(newest.toRelease(ref), r.header("ETag"))
            }
        } else {
            val url = repoUrl(ref).newBuilder().addPathSegment("releases").addPathSegment("latest").build()
            http.get(url, etag) { r ->
                when (r.code) {
                    304 -> LatestCheck.NotModified
                    404 -> null
                    else -> LatestCheck.Found(ok(r, ReleaseDto.serializer()).toRelease(ref), r.header("ETag"))
                }
            } ?: run {
                // No stable release, or no such repository: the list tells them apart.
                releases(ref, includeBeta = true)
                LatestCheck.NoRelease
            }
        }
        return if (found is LatestCheck.Found) found.copy(release = complete(ref, found.release)) else found
    }

    override suspend fun complete(ref: AppRef, release: Release): Release = Checksums.fill(release) { http.text(it.url) }

    private fun ReleaseDto.toRelease(ref: AppRef) = Release(
        tag = tag,
        versionName = tag.removePrefix("v").removePrefix("V"),
        publishedAtEpochMs = SourceHttp.epochMs(publishedAt ?: createdAt),
        isBeta = prerelease,
        notes = body.orEmpty(),
        // Files linked from elsewhere ("external" attachments) are left out: requests stay on this server.
        assets = assets.filter { Origins.sameOrigin(it.url, ref.source.baseUrl) }
            .map { Asset(name = it.name, url = it.url, sizeBytes = it.size) },
    )

    private fun base(origin: String): HttpUrl =
        Origins.parse(origin)?.toHttpUrlOrNull() ?: throw SourceException.BadResponse("not an https address")

    private fun repoUrl(ref: AppRef): HttpUrl {
        val (owner, repo) = ref.path.split('/', limit = 2).takeIf { it.size == 2 } ?: throw SourceException.NotFound()
        return base(ref.source.baseUrl).newBuilder().addPathSegment("api").addPathSegment("v1")
            .addPathSegment("repos").addPathSegment(owner).addPathSegment(repo).build()
    }

    private fun listUrl(ref: AppRef, limit: Int) =
        repoUrl(ref).newBuilder().addPathSegment("releases").addQueryParameter("limit", limit.toString()).build()

    private fun <T> ok(r: Response, strategy: DeserializationStrategy<T>): T = when (r.code) {
        200 -> SourceHttp.decode(r, strategy)
        404 -> throw SourceException.NotFound()
        // Anonymous reads only: a private repository looks missing.
        401, 403 -> throw SourceException.NotFound()
        else -> throw SourceException.BadResponse("HTTP ${r.code}")
    }

    companion object {
        private val NAME = Regex("^[A-Za-z0-9_.-]{1,100}$")

        /** First path parts of Forgejo pages that are not repositories. */
        private val RESERVED = setOf(
            "-", "admin", "api", "assets", "attachments", "avatars", "explore", "issues", "login",
            "milestones", "notifications", "org", "pulls", "repo", "user",
        )
    }
}
