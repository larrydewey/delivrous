package dev.delivrous.sources.github

import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.Release
import dev.delivrous.core.model.Sha256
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
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * GitHub releases, read through `api.github.com`. Anonymous reads are enough
 * for public repositories; a token the user pasted lifts the hourly limit and
 * opens private ones. As with every adapter, the app's HTTP client adds the
 * token, and only for [tokenScope]; [tokens] only says whether one exists.
 *
 * Digests come from the API's `digest` field, which GitHub fills for files
 * uploaded since mid-2025, or else from a checksum file in the release.
 */
class GitHubAdapter(
    client: OkHttpClient,
    private val tokens: TokenPresence = TokenPresence.NONE,
    private val now: () -> Long = System::currentTimeMillis,
) : SourceAdapter {
    private val http = SourceHttp(client)
    override val kind = SourceKind.GITHUB

    /** Checks a pasted token with one `GET /user`, before Delivrous stores it. */
    suspend fun checkToken(token: String): TokenCheck =
        http.get(API.newBuilder().addPathSegment("user").build(), headers = mapOf("Authorization" to "Bearer $token")) { r ->
            when (r.code) {
                200 -> TokenCheck.OK
                401 -> TokenCheck.REFUSED
                else -> throw failure(r, authenticated = true)
            }
        }

    /** Recognises `https://github.com/{owner}/{repo}` and deeper pages, when GitHub is one of the user's sources. */
    override fun recognise(url: String, sources: List<Source>): AppRef? {
        val source = sources.firstOrNull { it.kind == SourceKind.GITHUB } ?: return null
        val parsed = url.trim().toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        if (parsed.host != "github.com" && parsed.host != "www.github.com") return null
        val s = parsed.pathSegments.filter { it.isNotEmpty() }
        if (s.size < 2 || s[0].lowercase() in RESERVED) return null
        val owner = s[0]
        val repo = s[1].removeSuffix(".git")
        if (!NAME.matches(owner) || !NAME.matches(repo)) return null
        return AppRef(source, "$owner/$repo")
    }

    override fun releasePage(ref: AppRef, tag: String): String = WEB.newBuilder()
        .addPathSegments(ref.path).addPathSegment("releases").addPathSegment("tag").addPathSegment(tag).build().toString()

    override suspend fun summary(ref: AppRef): AppSummary {
        val auth = tokens.hasToken(ref.source)
        val repo = http.get(repoUrl(ref)) { r -> ok(r, RepoDto.serializer(), auth) }
        return AppSummary(ref = ref, name = repo.name, description = repo.description.orEmpty(), isPrivate = repo.private)
    }

    override suspend fun releases(ref: AppRef, includeBeta: Boolean): List<Release> {
        val auth = tokens.hasToken(ref.source)
        val list = http.get(listUrl(ref, 30)) { r -> ok(r, ListSerializer(ReleaseDto.serializer()), auth) }
        return list.filter { !it.draft && (includeBeta || !it.prerelease) }.map { it.toRelease(auth) }
            .sortedByDescending { it.publishedAtEpochMs }
    }

    override suspend fun latest(ref: AppRef, includeBeta: Boolean, etag: String?): LatestCheck {
        val auth = tokens.hasToken(ref.source)
        if (includeBeta) {
            val found = http.get(listUrl(ref, 10), etag) { r ->
                if (r.code == 304) return@get LatestCheck.NotModified
                val newest = ok(r, ListSerializer(ReleaseDto.serializer()), auth).filter { !it.draft }
                    .maxByOrNull { SourceHttp.epochMs(it.publishedAt ?: it.createdAt) } ?: return@get LatestCheck.NoRelease
                LatestCheck.Found(newest.toRelease(auth), r.header("ETag"))
            }
            return found.completed(ref)
        }
        val url = repoUrl(ref).newBuilder().addPathSegment("releases").addPathSegment("latest").build()
        val found = http.get(url, etag) { r ->
            when (r.code) {
                304 -> LatestCheck.NotModified
                // No stable release, or no such repository: the list tells them apart.
                404 -> null
                else -> LatestCheck.Found(ok(r, ReleaseDto.serializer(), auth).toRelease(auth), r.header("ETag"))
            }
        } ?: run {
            releases(ref, includeBeta = true)
            LatestCheck.NoRelease
        }
        return found.completed(ref)
    }

    override suspend fun complete(ref: AppRef, release: Release): Release = Checksums.fill(release) { http.text(it.url) }

    override fun hosts(source: Source): Set<String> = HOSTS

    override fun tokenScope(source: Source): String = API.toString()

    private suspend fun LatestCheck.completed(ref: AppRef): LatestCheck =
        if (this is LatestCheck.Found) copy(release = complete(ref, release)) else this

    private fun ReleaseDto.toRelease(auth: Boolean) = Release(
        tag = tag,
        versionName = tag.removePrefix("v").removePrefix("V"),
        publishedAtEpochMs = SourceHttp.epochMs(publishedAt ?: createdAt),
        isBeta = prerelease,
        notes = body.orEmpty(),
        assets = assets.mapNotNull { a ->
            // With a token, private files are only reachable through the API address.
            val url = if (auth) a.url else a.browserUrl
            if (Origins.hostOf(url) !in HOSTS) return@mapNotNull null
            Asset(name = a.name, url = url, sizeBytes = a.size, sha256 = a.digest?.let(Sha256::parse))
        },
    )

    private fun repoUrl(ref: AppRef): HttpUrl {
        val (owner, repo) = ref.path.split('/', limit = 2).takeIf { it.size == 2 } ?: throw SourceException.NotFound()
        return API.newBuilder().addPathSegment("repos").addPathSegment(owner).addPathSegment(repo).build()
    }

    private fun listUrl(ref: AppRef, perPage: Int) =
        repoUrl(ref).newBuilder().addPathSegment("releases").addQueryParameter("per_page", perPage.toString()).build()

    private fun <T> ok(r: Response, strategy: DeserializationStrategy<T>, authenticated: Boolean): T =
        if (r.code == 200) SourceHttp.decode(r, strategy) else throw failure(r, authenticated)

    private fun failure(r: Response, authenticated: Boolean): SourceException = when {
        (r.code == 403 || r.code == 429) && r.header("x-ratelimit-remaining") == "0" -> {
            val reset = r.header("x-ratelimit-reset")?.toLongOrNull()
            SourceException.RateLimited(reset?.let { (it - now() / 1000).coerceAtLeast(0) })
        }
        r.code == 401 -> if (authenticated) SourceException.Unauthorized() else SourceException.BadResponse("HTTP 401")
        r.code == 404 -> SourceException.NotFound()
        else -> SourceException.BadResponse("HTTP ${r.code}")
    }

    companion object {
        private val API = "https://api.github.com/".toHttpUrl()
        private val WEB = "https://github.com/".toHttpUrl()

        /** github.com, its API, and the hosts it sends release files from. */
        val HOSTS = setOf("github.com", "api.github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

        private val NAME = Regex("^[A-Za-z0-9_.-]{1,100}$")

        /** First path parts of github.com pages that are not repositories. */
        private val RESERVED = setOf(
            "about", "apps", "collections", "contact", "customer-stories", "enterprise", "events", "explore",
            "features", "issues", "login", "marketplace", "new", "notifications", "orgs", "organizations",
            "pricing", "pulls", "search", "security", "settings", "site", "sponsors", "topics", "trending", "users",
        )
    }
}
