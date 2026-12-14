package dev.delivrous.sources.gitlab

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
import dev.delivrous.sources.api.TokenCheck
import dev.delivrous.sources.api.TokenPresence
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response

@Serializable
internal data class ProjectDto(
    val name: String,
    @SerialName("path_with_namespace") val path: String = "",
    val description: String? = null,
    val visibility: String = "public",
)

@Serializable
internal data class ReleaseDto(
    @SerialName("tag_name") val tag: String,
    val description: String? = null,
    @SerialName("released_at") val releasedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("upcoming_release") val upcoming: Boolean = false,
    val assets: AssetsDto = AssetsDto(),
)

@Serializable
internal data class AssetsDto(val links: List<LinkDto> = emptyList())

@Serializable
internal data class LinkDto(
    val name: String,
    val url: String,
    @SerialName("direct_asset_url") val directUrl: String? = null,
)

/**
 * GitLab releases, on gitlab.com or a self-hosted server, read through
 * `/api/v4/`. A token the user pasted opens private projects and is sent only
 * to that server's API ([tokenScope]).
 *
 * GitLab has no beta flag, so a release is a beta build when its tag says so
 * (`-beta`, `-rc` and the like). Its release links carry no digest: files get
 * one only from a checksum file linked from the same release. Links to other
 * hosts are left out, since requests go only to sources the user added.
 */
class GitLabAdapter(
    client: OkHttpClient,
    private val tokens: TokenPresence = TokenPresence.NONE,
) : SourceAdapter {
    private val http = SourceHttp(client)
    override val kind = SourceKind.GITLAB

    /** Checks that [origin] answers GitLab's project API. Throws [SourceException.BadResponse] when it does not. */
    suspend fun probe(origin: String): String {
        val base = base(origin)
        val url = base.newBuilder().addPathSegments("api/v4/projects").addQueryParameter("per_page", "1")
            .addQueryParameter("simple", "true").build()
        http.get(url) { r ->
            if (r.code != 200 || SourceHttp.decode(r, JsonElement.serializer()) !is JsonArray) {
                throw SourceException.BadResponse("not a GitLab server (HTTP ${r.code})")
            }
        }
        return Origins.parse(base.toString())!!
    }

    /** Checks a pasted token with one `GET /api/v4/user`, before Delivrous stores it. */
    suspend fun checkToken(origin: String, token: String): TokenCheck {
        val url = base(origin).newBuilder().addPathSegments("api/v4/user").build()
        return http.get(url, headers = mapOf("Authorization" to "Bearer $token")) { r ->
            when (r.code) {
                200 -> TokenCheck.OK
                401, 403 -> TokenCheck.REFUSED
                else -> throw SourceException.BadResponse("HTTP ${r.code}")
            }
        }
    }

    /** Recognises `https://server/{group}/{project}` (groups may nest) and deeper pages, on a server the user added. */
    override fun recognise(url: String, sources: List<Source>): AppRef? {
        val source = sources.firstOrNull { it.kind == SourceKind.GITLAB && Origins.sameOrigin(url, it.baseUrl) } ?: return null
        val all = url.trim().toHttpUrlOrNull()?.pathSegments?.filter { it.isNotEmpty() } ?: return null
        val s = all.takeWhile { it != "-" }.toMutableList()
        if (s.isNotEmpty()) s[s.lastIndex] = s.last().removeSuffix(".git")
        if (s.size < 2 || s[0].lowercase() in RESERVED || s.any { !NAME.matches(it) }) return null
        return AppRef(source, s.joinToString("/"))
    }

    override fun releasePage(ref: AppRef, tag: String): String = base(ref.source.baseUrl).newBuilder()
        .addPathSegments(ref.path).addPathSegment("-").addPathSegment("releases").addPathSegment(tag).build().toString()

    override suspend fun summary(ref: AppRef): AppSummary {
        val auth = tokens.hasToken(ref.source)
        val p = http.get(projectUrl(ref)) { r -> ok(r, ProjectDto.serializer(), auth) }
        return AppSummary(ref = ref, name = p.name, description = p.description.orEmpty(), isPrivate = p.visibility != "public")
    }

    override suspend fun releases(ref: AppRef, includeBeta: Boolean): List<Release> {
        val auth = tokens.hasToken(ref.source)
        return http.get(listUrl(ref, 30)) { r -> ok(r, ListSerializer(ReleaseDto.serializer()), auth) }
            .filter { !it.upcoming }
            .map { it.toRelease(ref) }
            .filter { includeBeta || !it.isBeta }
            .sortedByDescending { it.publishedAtEpochMs }
    }

    override suspend fun latest(ref: AppRef, includeBeta: Boolean, etag: String?): LatestCheck {
        val auth = tokens.hasToken(ref.source)
        val found = http.get(listUrl(ref, 20), etag) { r ->
            if (r.code == 304) return@get LatestCheck.NotModified
            val newest = ok(r, ListSerializer(ReleaseDto.serializer()), auth)
                .filter { !it.upcoming }
                .map { it.toRelease(ref) }
                .filter { includeBeta || !it.isBeta }
                .maxByOrNull { it.publishedAtEpochMs } ?: return@get LatestCheck.NoRelease
            LatestCheck.Found(newest, r.header("ETag"))
        }
        return if (found is LatestCheck.Found) found.copy(release = complete(ref, found.release)) else found
    }

    override suspend fun complete(ref: AppRef, release: Release): Release = Checksums.fill(release) { http.text(it.url) }

    override fun tokenScope(source: Source): String? = Origins.parse(source.baseUrl)?.let { "$it/api/v4/" }

    private fun ReleaseDto.toRelease(ref: AppRef) = Release(
        tag = tag,
        versionName = tag.removePrefix("v").removePrefix("V"),
        publishedAtEpochMs = SourceHttp.epochMs(releasedAt ?: createdAt),
        isBeta = SourceHttp.tagLooksBeta(tag),
        notes = description.orEmpty(),
        assets = assets.links.mapNotNull { l ->
            // The permanent link redirects to [LinkDto.url]: both must stay on this server.
            if (!Origins.sameOrigin(l.url, ref.source.baseUrl)) return@mapNotNull null
            val url = l.directUrl?.takeIf { Origins.sameOrigin(it, ref.source.baseUrl) } ?: l.url
            Asset(name = l.name, url = url)
        },
    )

    private fun base(origin: String): HttpUrl =
        Origins.parse(origin)?.toHttpUrlOrNull() ?: throw SourceException.BadResponse("not an https address")

    /** The project's API address: its whole path is one segment, with `/` encoded as `%2F`. */
    private fun projectUrl(ref: AppRef): HttpUrl = base(ref.source.baseUrl).newBuilder()
        .addPathSegment("api").addPathSegment("v4").addPathSegment("projects").addPathSegment(ref.path).build()

    private fun listUrl(ref: AppRef, perPage: Int) =
        projectUrl(ref).newBuilder().addPathSegment("releases").addQueryParameter("per_page", perPage.toString()).build()

    private fun <T> ok(r: Response, strategy: DeserializationStrategy<T>, authenticated: Boolean): T = when (r.code) {
        200 -> SourceHttp.decode(r, strategy)
        404 -> throw SourceException.NotFound()
        401 -> throw if (authenticated) SourceException.Unauthorized() else SourceException.NotFound()
        403 -> throw SourceException.NotFound()
        else -> throw SourceException.BadResponse("HTTP ${r.code}")
    }

    companion object {
        private val NAME = Regex("^[A-Za-z0-9_.-]{1,255}$")

        /** First path parts of GitLab pages that are not projects. */
        private val RESERVED = setOf(
            "-", "admin", "api", "dashboard", "explore", "groups", "help", "projects", "search", "snippets", "users",
        )
    }
}
