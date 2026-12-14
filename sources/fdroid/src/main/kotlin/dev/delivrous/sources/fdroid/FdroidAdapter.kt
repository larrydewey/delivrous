package dev.delivrous.sources.fdroid

import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.AssetHints
import dev.delivrous.core.model.CertDigest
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
import dev.delivrous.sources.api.SourceJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.decodeFromStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.DigestInputStream
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.jar.JarFile

/** What a repository's signed entry says, read before the repository is added. */
data class RepoProbe(val address: String, val signer: CertDigest, val timestamp: Long)

/**
 * F-Droid-style repositories (F-Droid, IzzyOnDroid and others) through their
 * index-v2. Every read starts from `entry.jar`, which must be signed by the
 * key pinned when the user added the repository. The entry names the index
 * file and its SHA-256; the index is used only if it matches, and never if it
 * is older than one already seen. Each APK then carries the SHA-256 and
 * signer the signed index states.
 *
 * A verified index is kept in [cacheDir] in compact form, so most checks cost
 * one conditional request for the entry.
 */
class FdroidAdapter(
    private val client: OkHttpClient,
    private val cacheDir: File,
    private val now: () -> Long = System::currentTimeMillis,
) : SourceAdapter {
    override val kind = SourceKind.FDROID

    private val locks = ConcurrentHashMap<String, Mutex>()
    private val loaded = ConcurrentHashMap<String, Pair<Long, RepoIndex>>()

    /**
     * Reads the repository's `entry.jar` and returns who signed it, so the user
     * can compare the key before the repository is added. Throws
     * [SourceException.Untrusted] when the entry is not signed.
     */
    suspend fun probe(address: String): RepoProbe {
        val base = repoAddress(address) ?: throw SourceException.BadResponse("not an https address")
        val entry = fetchEntry(base, etag = null) ?: throw SourceException.BadResponse("no entry")
        try {
            val (signer, dto) = readEntry(entry.file)
            return RepoProbe(base, signer, dto.timestamp)
        } finally {
            entry.file.delete()
        }
    }

    /** Recognises package pages on F-Droid and IzzyOnDroid, and `…/packages/{id}` pages on any added repository's host. */
    override fun recognise(url: String, sources: List<Source>): AppRef? {
        val parsed = url.trim().toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        val source = sources.firstOrNull { it.kind == SourceKind.FDROID && Origins.hostOf(it.baseUrl) == parsed.host } ?: return null
        val s = parsed.pathSegments.filter { it.isNotEmpty() }
        val i = s.indexOfFirst { it == "packages" || it == "apk" }
        val pkg = s.getOrNull(i + 1)?.takeIf { i >= 0 && PACKAGE.matches(it) } ?: return null
        return AppRef(source, pkg)
    }

    override fun releasePage(ref: AppRef, tag: String): String? = when (Origins.hostOf(ref.source.baseUrl)) {
        "f-droid.org" -> "https://f-droid.org/packages/${ref.path}/"
        "apt.izzysoft.de" -> "https://apt.izzysoft.de/fdroid/index/apk/${ref.path}"
        else -> null
    }

    override suspend fun summary(ref: AppRef): AppSummary {
        val p = index(ref.source).packages[ref.path] ?: throw SourceException.NotFound()
        return AppSummary(ref = ref, name = p.name, description = p.summary, packageName = ref.path)
    }

    override suspend fun browse(source: Source): List<AppSummary> = index(source).packages
        .map { (id, p) -> AppSummary(ref = AppRef(source, id), name = p.name, description = p.summary, packageName = id) }
        .sortedBy { it.name.lowercase() }

    override suspend fun releases(ref: AppRef, includeBeta: Boolean): List<Release> {
        val p = index(ref.source).packages[ref.path] ?: throw SourceException.NotFound()
        return toReleases(ref.source, p).filter { includeBeta || !it.isBeta }
    }

    override suspend fun latest(ref: AppRef, includeBeta: Boolean, etag: String?): LatestCheck {
        val index = index(ref.source)
        val p = index.packages[ref.path] ?: throw SourceException.NotFound()
        // The index digest stands for everything in it: unchanged index, unchanged app.
        if (etag != null && etag == index.indexSha256) return LatestCheck.NotModified
        val newest = toReleases(ref.source, p).firstOrNull { includeBeta || !it.isBeta } ?: return LatestCheck.NoRelease
        return LatestCheck.Found(newest, index.indexSha256)
    }

    /**
     * One release per version name: F-Droid publishes a build per CPU type as
     * separate versions sharing a name, which become one release's assets.
     */
    private fun toReleases(source: Source, p: IndexPackage): List<Release> = p.versions
        .groupBy { it.versionName }
        .map { (name, builds) ->
            Release(
                tag = name,
                versionName = name,
                publishedAtEpochMs = builds.maxOf { it.added },
                isBeta = builds.all { it.beta },
                assets = builds.mapNotNull { v -> asset(source, v) },
            )
        }
        .filter { it.assets.isNotEmpty() }
        .sortedByDescending { r -> r.assets.maxOf { it.hints.versionCode ?: 0 } }

    private fun asset(source: Source, v: IndexVersion): Asset? {
        if (!SAFE_PATH.matches(v.file) || ".." in v.file) return null
        return Asset(
            name = v.file.substringAfterLast('/'),
            url = source.baseUrl.trimEnd('/') + v.file,
            sizeBytes = v.size,
            sha256 = Sha256.parse(v.sha256),
            hints = AssetHints(
                abis = v.abis.mapNotNull(Abi::fromId).toSet().takeIf { it.isNotEmpty() || v.abis.isEmpty() },
                minSdk = v.minSdk,
                versionCode = v.versionCode,
                signer = v.signer?.let(CertDigest::parse),
            ),
        )
    }

    // ---- The verified index ---------------------------------------------------------------

    /** The repository's verified index, read again when the cached copy is more than a few minutes old. */
    suspend fun index(source: Source): RepoIndex {
        val key = source.repoKey ?: throw SourceException.Untrusted("no repository key pinned")
        val base = repoAddress(source.baseUrl) ?: throw SourceException.BadResponse("not an https address")
        return locks.getOrPut(base) { Mutex() }.withLock {
            loaded[base]?.let { (at, index) -> if (now() - at < FRESH_MS) return@withLock index }
            val cached = loaded[base]?.second ?: readCache(base)
            val fresh = refresh(base, key, cached)
            loaded[base] = now() to fresh
            fresh
        }
    }

    private suspend fun refresh(base: String, key: CertDigest, cached: RepoIndex?): RepoIndex {
        val entry = fetchEntry(base, cached?.entryEtag) ?: return cached!!
        val (signer, dto) = try {
            readEntry(entry.file)
        } finally {
            entry.file.delete()
        }
        if (signer != key) throw SourceException.Untrusted("signed by another key")
        if (cached != null && dto.timestamp < cached.timestamp) throw SourceException.Untrusted("older than the index already seen")
        val expected = Sha256.parse(dto.index.sha256) ?: throw SourceException.Untrusted("entry names no digest")
        if (cached != null && cached.indexSha256 == expected.hex) {
            return cached.copy(timestamp = dto.timestamp, entryEtag = entry.etag).also { writeCache(base, it) }
        }
        val index = downloadIndex(base, dto.index, expected).copy(timestamp = dto.timestamp, entryEtag = entry.etag)
        writeCache(base, index)
        return index
    }

    private class Fetched(val file: File, val etag: String?)

    /** Downloads `entry.jar`, or returns null when the server says it has not changed since [etag]. */
    private suspend fun fetchEntry(base: String, etag: String?): Fetched? = withContext(Dispatchers.IO) {
        val b = Request.Builder().url("$base/entry.jar")
        if (etag != null) b.header("If-None-Match", etag)
        client.newCall(b.build()).execute().use { r ->
            when (r.code) {
                304 -> if (etag != null) return@withContext null else throw SourceException.BadResponse("HTTP 304")
                200 -> Unit
                404 -> throw SourceException.BadResponse("no index-v2 entry (HTTP 404)")
                429 -> throw SourceException.RateLimited(r.header("Retry-After")?.toLongOrNull())
                else -> throw SourceException.BadResponse("HTTP ${r.code}")
            }
            val file = File.createTempFile("entry", ".jar", cacheDir.apply { mkdirs() })
            var total = 0L
            file.outputStream().use { out ->
                r.body.byteStream().use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ENTRY_BYTES) {
                            file.delete()
                            throw SourceException.BadResponse("entry too large")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            Fetched(file, r.header("ETag"))
        }
    }

    /**
     * Checks the JAR signature of `entry.json` and returns its one signer
     * with the entry. Any entry not signed, signed by more than one key or
     * unreadable is refused.
     */
    private fun readEntry(file: File): Pair<CertDigest, EntryDto> = try {
        JarFile(file, true).use { jar ->
            val e = jar.getJarEntry("entry.json") ?: throw SourceException.Untrusted("no entry.json")
            // Reading the entry to its end is what makes the JAR code check its digest.
            val bytes = jar.getInputStream(e).use { it.readBytes() }
            val signers = e.codeSigners ?: throw SourceException.Untrusted("entry is not signed")
            if (signers.size != 1) throw SourceException.Untrusted("entry has ${signers.size} signers")
            val cert = signers[0].signerCertPath.certificates.firstOrNull() as? X509Certificate
                ?: throw SourceException.Untrusted("no certificate")
            val digest = CertDigest.of(MessageDigest.getInstance("SHA-256").digest(cert.encoded))
            digest to SourceJson.decodeFromString(EntryDto.serializer(), bytes.toString(Charsets.UTF_8))
        }
    } catch (e: SecurityException) {
        throw SourceException.Untrusted("bad signature: ${e.javaClass.simpleName}")
    } catch (_: SerializationException) {
        throw SourceException.BadResponse("unreadable entry.json")
    } catch (_: IllegalArgumentException) {
        throw SourceException.BadResponse("unreadable entry.json")
    } catch (_: java.util.zip.ZipException) {
        throw SourceException.BadResponse("entry.jar is not a JAR")
    }

    /** Downloads the index the entry names, checks its SHA-256, and keeps the compact form. */
    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun downloadIndex(base: String, file: EntryFileDto, expected: Sha256): RepoIndex = withContext(Dispatchers.IO) {
        if (!SAFE_PATH.matches(file.name) || ".." in file.name) throw SourceException.Untrusted("odd index path")
        val limit = (file.size ?: MAX_INDEX_BYTES).coerceAtMost(MAX_INDEX_BYTES)
        val tmp = File.createTempFile("index", ".json", cacheDir.apply { mkdirs() })
        try {
            client.newCall(Request.Builder().url(base + file.name).build()).execute().use { r ->
                if (r.code != 200) throw SourceException.BadResponse("index HTTP ${r.code}")
                val md = MessageDigest.getInstance("SHA-256")
                var total = 0L
                tmp.outputStream().use { out ->
                    DigestInputStream(r.body.byteStream(), md).use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > limit) throw SourceException.Untrusted("index larger than the entry says")
                            out.write(buf, 0, n)
                        }
                    }
                }
                if (Sha256.of(md.digest()) != expected) throw SourceException.Untrusted("index does not match its signed digest")
            }
            val dto = try {
                tmp.inputStream().buffered().use { SourceJson.decodeFromStream(IndexDto.serializer(), it) }
            } catch (_: SerializationException) {
                throw SourceException.BadResponse("unreadable index")
            } catch (_: IllegalArgumentException) {
                throw SourceException.BadResponse("unreadable index")
            }
            RepoIndex(
                name = dto.repo.name.pick() ?: Origins.hostOf(base).orEmpty(),
                timestamp = dto.repo.timestamp,
                indexSha256 = expected.hex,
                packages = dto.packages,
            )
        } finally {
            tmp.delete()
        }
    }

    private fun cacheFile(base: String): File {
        val name = MessageDigest.getInstance("SHA-256").digest(base.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
        return File(cacheDir, "$name.json")
    }

    private fun readCache(base: String): RepoIndex? = try {
        cacheFile(base).takeIf { it.exists() }?.readText()?.let { SourceJson.decodeFromString(RepoIndex.serializer(), it) }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun writeCache(base: String, index: RepoIndex) {
        cacheDir.mkdirs()
        val target = cacheFile(base)
        val tmp = File(target.path + ".tmp")
        tmp.writeText(SourceJson.encodeToString(RepoIndex.serializer(), index))
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    /** Forgets the cached index of a repository the user removed. */
    fun forget(source: Source) {
        val base = repoAddress(source.baseUrl) ?: return
        loaded.remove(base)
        cacheFile(base).delete()
    }

    companion object {
        private const val FRESH_MS = 10 * 60 * 1000L
        private const val MAX_ENTRY_BYTES = 1L shl 20
        private const val MAX_INDEX_BYTES = 400L shl 20
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        private val SAFE_PATH = Regex("^/[A-Za-z0-9._/-]+$")

        /**
         * Turns a repository address as people share it into the form Delivrous
         * stores: `https://host/path`, with no trailing slash, query or
         * fragment. `fdroidrepos://` links become HTTPS; plain HTTP is refused.
         */
        fun repoAddress(input: String): String? {
            val text = input.trim().replaceFirst(Regex("^fdroidrepos://", RegexOption.IGNORE_CASE), "https://")
            val uri = try {
                URI(if ("://" in text) text else "https://$text")
            } catch (_: java.net.URISyntaxException) {
                return null
            }
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null) return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
            val path = (uri.rawPath ?: "").trimEnd('/')
            return "https://$host$port$path"
        }

        /** The `fingerprint` a shared repository link carries, if any. */
        fun fingerprintIn(input: String): CertDigest? = try {
            URI(input.trim()).rawQuery?.split('&')?.firstNotNullOfOrNull { part ->
                val (k, v) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@firstNotNullOfOrNull null
                if (k.equals("fingerprint", ignoreCase = true)) CertDigest.parse(v) else null
            }
        } catch (_: java.net.URISyntaxException) {
            null
        }
    }
}
