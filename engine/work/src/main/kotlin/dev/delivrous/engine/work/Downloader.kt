package dev.delivrous.engine.work

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.coroutineContext

sealed interface DownloadResult {
    data class Done(val file: File) : DownloadResult

    /** The server answered with an error status. */
    data class HttpError(val code: Int) : DownloadResult

    /** Larger than the release said, or than any app could be. */
    data object TooLarge : DownloadResult

    /** The connection dropped; the partial file is kept for a resume. */
    data object Interrupted : DownloadResult

    data object HostNotAllowed : DownloadResult
}

/**
 * Downloads release files into app-private storage, resuming after a dropped
 * connection with `Range` and `If-Range`. It never logs URLs: release URLs
 * can carry credentials.
 */
class Downloader(private val client: OkHttpClient) {
    /**
     * @param headers extra request headers, for example a source's token.
     * @param expectedSize the size the release published, if any.
     */
    suspend fun download(
        url: String,
        target: File,
        expectedSize: Long? = null,
        headers: Map<String, String> = emptyMap(),
        onProgress: (done: Long, total: Long?) -> Unit = { _, _ -> },
    ): DownloadResult = withContext(Dispatchers.IO) {
        val part = File(target.path + ".part")
        val validator = File(target.path + ".part.etag")
        val limit = expectedSize ?: MAX_BYTES
        var have = if (part.exists()) part.length() else 0L
        // Asks for the file itself: GitHub's API addresses for release files answer with JSON otherwise.
        val builder = Request.Builder().url(url).header("Accept", "application/octet-stream")
        headers.forEach { (k, v) -> builder.header(k, v) }
        val etag = validator.takeIf { it.exists() }?.readText()
        if (have > 0 && etag != null) {
            builder.header("Range", "bytes=$have-").header("If-Range", etag)
        } else {
            have = 0
        }
        try {
            client.newCall(builder.build()).execute().use { response ->
                when (response.code) {
                    206 -> Unit
                    200 -> have = 0 // the server sent the whole file again
                    416 -> {
                        // Already complete, if the size agrees; otherwise start over next time.
                        if (expectedSize != null && part.length() == expectedSize) return@withContext finish(part, validator, target)
                        part.delete(); validator.delete()
                        return@withContext DownloadResult.HttpError(416)
                    }
                    else -> return@withContext DownloadResult.HttpError(response.code)
                }
                response.header("ETag")?.takeIf { !it.startsWith("W/") }?.let { validator.writeText(it) } ?: validator.delete()
                val body = response.body
                val total = body.contentLength().takeIf { it >= 0 }?.let { it + have }
                if (total != null && total > limit) return@withContext DownloadResult.TooLarge
                FileOutputStream(part, have > 0).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var done = have
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            done += n
                            if (done > limit) {
                                part.delete(); validator.delete()
                                return@withContext DownloadResult.TooLarge
                            }
                            out.write(buf, 0, n)
                            onProgress(done, total)
                        }
                    }
                }
            }
        } catch (_: HostNotAllowedException) {
            return@withContext DownloadResult.HostNotAllowed
        } catch (_: IOException) {
            return@withContext DownloadResult.Interrupted
        }
        if (expectedSize != null && part.length() != expectedSize) return@withContext DownloadResult.Interrupted
        finish(part, validator, target)
    }

    private fun finish(part: File, validator: File, target: File): DownloadResult {
        target.delete()
        if (!part.renameTo(target)) return DownloadResult.Interrupted
        validator.delete()
        return DownloadResult.Done(target)
    }

    companion object {
        /** No real app comes near this; anything larger is refused. */
        const val MAX_BYTES = 4L * 1024 * 1024 * 1024
    }
}
