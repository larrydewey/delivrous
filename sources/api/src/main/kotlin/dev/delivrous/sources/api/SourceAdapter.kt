package dev.delivrous.sources.api

import dev.delivrous.core.model.Release
import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind

/**
 * Where one app lives within a source: a repository path on a forge, or a
 * package name in an F-Droid-style repository.
 */
data class AppRef(val source: Source, val path: String)

/** What a source says about an app before anything is downloaded. */
data class AppSummary(
    val ref: AppRef,
    val name: String,
    val description: String = "",
    val iconUrl: String? = null,
    /** Known for F-Droid-style repositories; forges learn it from the APK. */
    val packageName: String? = null,
    val isPrivate: Boolean = false,
)

/** The result of a cheap "anything new?" check. */
sealed interface LatestCheck {
    /** The source answered 304: nothing changed since [etag]. */
    data object NotModified : LatestCheck

    data class Found(val release: Release, val etag: String?) : LatestCheck

    /** The app has no release that fits the rules (for example only beta builds). */
    data object NoRelease : LatestCheck
}

/** Errors every adapter reports the same way, so the UI can explain them. */
sealed class SourceException(message: String) : Exception(message) {
    /** Missing, or private without a token. */
    class NotFound : SourceException("not found")

    /** The token was refused or has expired. */
    class Unauthorized : SourceException("unauthorized")

    class RateLimited(val retryAfterSeconds: Long?) : SourceException("rate limited")

    /** The forge is too old for the API Delivrous needs, for example a Gneist without the public releases API. */
    class Unsupported(val detail: String) : SourceException("unsupported: $detail")

    /**
     * A signed index failed its check: not signed by the key pinned when the
     * repository was added, older than one already seen, or not matching the
     * digest its signed entry names. Nothing from it is used.
     */
    class Untrusted(val detail: String) : SourceException("untrusted index: $detail")

    /** The source answered with something Delivrous could not read. */
    class BadResponse(val detail: String) : SourceException("bad response: $detail")
}

/**
 * One kind of source. Adapters only describe releases: they never download,
 * verify or install. The install engine does that and never knows where an
 * APK came from.
 */
interface SourceAdapter {
    val kind: SourceKind

    /** Whether [url] points at an app this adapter understands, without any network request. */
    fun recognise(url: String, sources: List<Source>): AppRef?

    /** Reads the app's name, description and icon. */
    suspend fun summary(ref: AppRef): AppSummary

    /** All releases, newest first. */
    suspend fun releases(ref: AppRef, includeBeta: Boolean): List<Release>

    /** The newest release, sending [etag] so an unchanged answer costs a 304. */
    suspend fun latest(ref: AppRef, includeBeta: Boolean, etag: String?): LatestCheck

    /** The release's page on the source's website, for the user to look at in a browser. */
    fun releasePage(ref: AppRef, tag: String): String? = null

    /** The apps a source offers, for browsing a forge or repository the user added. */
    suspend fun browse(source: Source): List<AppSummary> = throw SourceException.Unsupported("browsing")

    /**
     * Fills in what a release list leaves out, such as SHA-256 digests from a
     * checksum file published with the release. [latest] returns releases
     * already completed; call this before installing one taken from [releases].
     */
    suspend fun complete(ref: AppRef, release: Release): Release = release

    /**
     * The hosts requests for [source] may reach, redirects included: the
     * source's own host, plus for example the download hosts a forge sends
     * release files from. The host guard allows these and nothing else.
     */
    fun hosts(source: Source): Set<String> = setOfNotNull(Origins.hostOf(source.baseUrl))

    /**
     * The URL prefix of [source]'s API, where a token the user stored for the
     * source is sent; null when the source takes no token. The token is never
     * sent anywhere else, redirects included.
     */
    fun tokenScope(source: Source): String? = null
}

/**
 * Whether the user stored a token for a source. Adapters use it to pick a
 * source's private routes; they never see the token itself, which the HTTP
 * client adds to requests for that source only.
 */
fun interface TokenPresence {
    suspend fun hasToken(source: Source): Boolean

    companion object {
        val NONE = TokenPresence { false }
    }
}

/** The outcome of checking a token the user scanned or pasted, before it is stored. */
enum class TokenCheck { OK, REFUSED }

/** Finds the adapter for a source kind or a pasted link. */
class SourceRegistry(private val adapters: List<SourceAdapter>) {
    fun forKind(kind: SourceKind): SourceAdapter? = adapters.firstOrNull { it.kind == kind }

    fun recognise(url: String, sources: List<Source>): Pair<SourceAdapter, AppRef>? =
        adapters.firstNotNullOfOrNull { a -> a.recognise(url, sources)?.let { a to it } }
}
