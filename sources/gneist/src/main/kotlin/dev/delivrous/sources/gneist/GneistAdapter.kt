package dev.delivrous.sources.gneist

import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.Release
import dev.delivrous.core.model.Sha256
import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.AppSummary
import dev.delivrous.sources.api.LatestCheck
import dev.delivrous.sources.api.Origins
import dev.delivrous.sources.api.SourceAdapter
import dev.delivrous.sources.api.SourceException
import dev.delivrous.sources.api.TokenCheck
import dev.delivrous.sources.api.TokenPresence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** What a forge says about itself, read before it is added. */
data class GneistForge(
    val origin: String,
    val siteName: String,
    val version: String,
    /** Whether the forge has the anonymous releases API. Without it, Delivrous shows "This forge needs a newer Gneist". */
    val publicReleases: Boolean,
    /** Whether the forge can issue read-only release tokens. */
    val releasesRead: Boolean,
)

/**
 * Gneist forges. Public repositories are read anonymously through
 * `/api/v1/public/…`; with a read-only token stored for the forge, through the
 * token routes, which also list private repositories.
 *
 * The adapter never adds the token: the app's HTTP client does that for
 * `/api/v1/` requests to the token's own forge. [tokens] only tells it which
 * routes to use. The one exception is [checkToken], which sends a token the
 * user has just scanned, before it is stored.
 */
class GneistAdapter(
    private val client: OkHttpClient,
    private val tokens: TokenPresence = TokenPresence.NONE,
) : SourceAdapter {
    override val kind = SourceKind.GNEIST

    /** Reads `GET /api/v1/info`. Throws [SourceException.BadResponse] when the address is not a Gneist forge. */
    suspend fun probe(origin: String): GneistForge {
        val base = baseUrl(origin)
        val info = get(base.newBuilder().addPathSegments("api/v1/info").build(), authenticated = false) { r ->
            when (r.code) {
                200 -> decode(r, InfoDto.serializer())
                else -> throw SourceException.BadResponse("not a Gneist forge (HTTP ${r.code})")
            }
        }
        if (info.version.isBlank()) throw SourceException.BadResponse("not a Gneist forge")
        return GneistForge(
            origin = Origins.parse(base.toString())!!,
            siteName = info.siteName.ifBlank { base.host },
            version = info.version,
            publicReleases = CAP_PUBLIC in info.capabilities,
            releasesRead = CAP_TOKEN in info.capabilities,
        )
    }

    /** Checks a scanned token with one `GET /api/v1/repos`, before Delivrous stores it. */
    suspend fun checkToken(origin: String, token: String): TokenCheck {
        val url = baseUrl(origin).newBuilder().addPathSegments("api/v1/repos").build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").header("Accept", JSON).build()
        return withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { r ->
                when (r.code) {
                    200 -> TokenCheck.OK
                    401, 403 -> TokenCheck.REFUSED
                    429 -> throw SourceException.RateLimited(r.header("Retry-After")?.toLongOrNull())
                    else -> throw SourceException.BadResponse("HTTP ${r.code}")
                }
            }
        }
    }

    /** Recognises `https://forge/r/{repo}` and deeper pages of the repository, on a forge the user added. */
    override fun recognise(url: String, sources: List<Source>): AppRef? {
        val source = sources.firstOrNull { it.kind == SourceKind.GNEIST && Origins.sameOrigin(url, it.baseUrl) } ?: return null
        val segments = url.trim().toHttpUrlOrNull()?.pathSegments ?: return null
        if (segments.size < 2 || segments[0] != "r" || segments[1].isBlank()) return null
        return AppRef(source, segments[1])
    }

    override fun releasePage(ref: AppRef, tag: String): String = baseUrl(ref.source.baseUrl).newBuilder()
        .addPathSegment("r").addPathSegment(ref.path).addPathSegment("releases").addPathSegment(tag).build().toString()

    override suspend fun summary(ref: AppRef): AppSummary {
        if (tokens.hasToken(ref.source)) {
            val detail = get(api(ref.source, "repos", ref.path), authenticated = true) { r -> decodeOrThrow(r, RepoDetailDto.serializer(), true) }
            return detail.repo.toSummary(ref.source)
        }
        return browse(ref.source).firstOrNull { it.ref.path == ref.path } ?: throw SourceException.NotFound()
    }

    override suspend fun browse(source: Source): List<AppSummary> {
        val private = tokens.hasToken(source)
        val url = if (private) api(source, "repos") else api(source, "public", "repos")
        return get(url, authenticated = private) { r -> decodeOrThrow(r, ListSerializer(RepoDto.serializer()), private) }
            .map { it.toSummary(source) }
    }

    override suspend fun releases(ref: AppRef, includeBeta: Boolean): List<Release> {
        val private = tokens.hasToken(ref.source)
        val list = get(releasesUrl(ref, private), authenticated = private) { r ->
            decodeOrThrow(r, ListSerializer(ReleaseDto.serializer()), private)
        }
        return list.map { it.toRelease(ref, private) }.filter { includeBeta || !it.isBeta }.sortedByDescending { it.publishedAtEpochMs }
    }

    override suspend fun latest(ref: AppRef, includeBeta: Boolean, etag: String?): LatestCheck {
        val private = tokens.hasToken(ref.source)
        if (includeBeta) {
            // The newest release of any kind: the list is newest first and carries its own ETag.
            return get(releasesUrl(ref, private), authenticated = private, etag = etag) { r ->
                if (r.code == 304) return@get LatestCheck.NotModified
                val list = decodeOrThrow(r, ListSerializer(ReleaseDto.serializer()), private)
                val newest = list.maxByOrNull { it.created } ?: return@get LatestCheck.NoRelease
                LatestCheck.Found(newest.toRelease(ref, private), r.header("ETag"))
            }
        }
        val url = releasesUrl(ref, private).newBuilder().addPathSegment("latest").build()
        val found = get(url, authenticated = private, etag = etag) { r ->
            when (r.code) {
                304 -> LatestCheck.NotModified
                404 -> null
                else -> LatestCheck.Found(decodeOrThrow(r, ReleaseDto.serializer(), private).toRelease(ref, private), r.header("ETag"))
            }
        }
        if (found != null) return found
        // 404 means either no stable release yet or no such repository: the list tells them apart.
        val all = releases(ref, includeBeta = true)
        return if (all.none { !it.isBeta }) LatestCheck.NoRelease else throw SourceException.BadResponse("latest release missing")
    }

    /** The token routes: a scanned read-only token goes to this forge's `/api/v1/` and nowhere else. */
    override fun tokenScope(source: Source): String? = Origins.parse(source.baseUrl)?.let { "$it/api/v1/" }

    private fun releasesUrl(ref: AppRef, private: Boolean): HttpUrl =
        if (private) api(ref.source, "repos", ref.path, "releases") else api(ref.source, "public", "repos", ref.path, "releases")

    private fun RepoDto.toSummary(source: Source) = AppSummary(
        ref = AppRef(source, name),
        name = name,
        description = description,
        isPrivate = visibility != "public",
    )

    private fun ReleaseDto.toRelease(ref: AppRef, private: Boolean) = Release(
        tag = tag,
        versionName = tag.removePrefix("v").removePrefix("V"),
        publishedAtEpochMs = created * 1000,
        isBeta = prerelease,
        notes = notes,
        assets = files.map { f ->
            Asset(
                name = f.name,
                // Use the forge's own link when it is on the same forge; otherwise build it.
                url = f.url?.takeIf { Origins.sameOrigin(it, ref.source.baseUrl) } ?: fileUrl(ref, tag, f.name, private).toString(),
                sizeBytes = f.size,
                sha256 = f.digest?.let(Sha256::parse),
            )
        },
    )

    /** Public files come from the forge's web route; private ones through the token route. */
    private fun fileUrl(ref: AppRef, tag: String, name: String, private: Boolean): HttpUrl =
        if (private) {
            api(ref.source, "repos", ref.path, "releases", tag, "files", name)
        } else {
            baseUrl(ref.source.baseUrl).newBuilder()
                .addPathSegment("r").addPathSegment(ref.path).addPathSegment("releases").addPathSegment(tag)
                .addPathSegment("files").addPathSegment(name).build()
        }

    private fun api(source: Source, vararg segments: String): HttpUrl {
        val b = baseUrl(source.baseUrl).newBuilder().addPathSegment("api").addPathSegment("v1")
        // addPathSegment percent-encodes each part, so a name can never add a path level.
        segments.forEach { b.addPathSegment(it) }
        return b.build()
    }

    private fun baseUrl(origin: String): HttpUrl {
        val o = Origins.parse(origin) ?: throw SourceException.BadResponse("not an https address")
        return o.toHttpUrlOrNull() ?: throw SourceException.BadResponse("not an https address")
    }

    private suspend fun <T> get(url: HttpUrl, authenticated: Boolean, etag: String? = null, read: (Response) -> T): T {
        val b = Request.Builder().url(url).header("Accept", JSON)
        if (etag != null) b.header("If-None-Match", etag)
        return withContext(Dispatchers.IO) {
            client.newCall(b.build()).execute().use { r ->
                when (r.code) {
                    429 -> throw SourceException.RateLimited(r.header("Retry-After")?.toLongOrNull())
                    401, 403 -> throw if (authenticated) SourceException.Unauthorized() else SourceException.Unsupported(CAP_PUBLIC)
                    else -> read(r)
                }
            }
        }
    }

    private fun <T> decodeOrThrow(r: Response, strategy: DeserializationStrategy<T>, private: Boolean): T = when (r.code) {
        200 -> decode(r, strategy)
        404 -> throw SourceException.NotFound()
        else -> throw SourceException.BadResponse("HTTP ${r.code}${if (private) "" else " (public)"}")
    }

    private fun <T> decode(r: Response, strategy: DeserializationStrategy<T>): T = try {
        GneistJson.decodeFromString(strategy, r.body.string())
    } catch (_: SerializationException) {
        throw SourceException.BadResponse("unreadable JSON")
    } catch (_: IllegalArgumentException) {
        throw SourceException.BadResponse("unreadable JSON")
    }

    companion object {
        const val CAP_PUBLIC = "public_releases"
        const val CAP_TOKEN = "releases_read"
        private const val JSON = "application/json"
    }
}
