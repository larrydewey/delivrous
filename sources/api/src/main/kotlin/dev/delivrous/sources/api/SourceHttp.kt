package dev.delivrous.sources.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** The JSON settings every adapter reads with: unknown fields are skipped. */
val SourceJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * The GET requests adapters make, with the error mapping they share. It never
 * logs: URLs and bodies stay out of logs.
 */
class SourceHttp(private val client: OkHttpClient) {
    /**
     * Sends a GET for [url] with [etag] as `If-None-Match`, and hands any
     * answer other than 429 to [read]. A 429 becomes [SourceException.RateLimited].
     */
    suspend fun <T> get(
        url: HttpUrl,
        etag: String? = null,
        headers: Map<String, String> = emptyMap(),
        read: (Response) -> T,
    ): T {
        val b = Request.Builder().url(url).header("Accept", "application/json")
        headers.forEach { (k, v) -> b.header(k, v) }
        if (etag != null) b.header("If-None-Match", etag)
        return withContext(Dispatchers.IO) {
            client.newCall(b.build()).execute().use { r ->
                if (r.code == 429) throw SourceException.RateLimited(r.header("Retry-After")?.toLongOrNull())
                read(r)
            }
        }
    }

    /**
     * Reads a small text file such as a checksum file, or null when it is
     * missing, unreachable or larger than [maxBytes].
     */
    suspend fun text(url: String, maxBytes: Int = Checksums.MAX_BYTES): String? {
        val parsed = Request.Builder().url(url).header("Accept", "application/octet-stream").build()
        return withContext(Dispatchers.IO) {
            try {
                client.newCall(parsed).execute().use { r -> if (r.code == 200) readCapped(r, maxBytes) else null }
            } catch (_: IOException) {
                null
            }
        }
    }

    private fun readCapped(r: Response, maxBytes: Int): String? {
        if (r.body.contentLength() > maxBytes) return null
        val source = r.body.source()
        source.request(maxBytes.toLong() + 1)
        if (source.buffer.size > maxBytes) return null
        return source.buffer.readByteArray().toString(Charsets.UTF_8)
    }

    companion object {
        /** Decodes a 200 answer's body, turning unreadable JSON into [SourceException.BadResponse]. */
        fun <T> decode(r: Response, strategy: DeserializationStrategy<T>): T = try {
            SourceJson.decodeFromString(strategy, r.body.string())
        } catch (_: SerializationException) {
            throw SourceException.BadResponse("unreadable JSON")
        } catch (_: IllegalArgumentException) {
            throw SourceException.BadResponse("unreadable JSON")
        }

        /** Parses an ISO-8601 time such as `2026-11-23T19:41:54Z`, or 0 when it is missing or unreadable. */
        fun epochMs(iso: String?): Long = try {
            if (iso == null) 0 else java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        } catch (_: java.time.format.DateTimeParseException) {
            0
        }

        /** Whether a tag names a beta build by its own wording, for sources with no beta flag (GitLab). */
        fun tagLooksBeta(tag: String): Boolean = BETA_TAG.containsMatchIn(tag)

        private val BETA_TAG = Regex("(?i)[-_.+](alpha|beta|rc|pre|preview|dev|nightly)([-_.+]?\\d*)?(\\b|$)")
    }
}
