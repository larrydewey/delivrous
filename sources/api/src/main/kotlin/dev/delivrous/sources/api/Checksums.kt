package dev.delivrous.sources.api

import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.Release
import dev.delivrous.core.model.Sha256

/**
 * SHA-256 digests published as files next to a release's APKs, for forges
 * whose API carries no digest (Forgejo, GitLab, older GitHub releases).
 *
 * Two layouts are understood:
 * - one file per asset: `app.apk.sha256`, `app.apk.sha256sum` or
 *   `app.apk.sha256.txt`, holding the digest alone or a `sha256sum` line;
 * - one file for the release: `SHA256SUMS`, `sha256sums.txt`,
 *   `checksums.txt` and similar, in `sha256sum` (`<hex>  <name>`, `<hex> *<name>`)
 *   or BSD (`SHA256 (<name>) = <hex>`) format.
 *
 * A digest found this way is only used for the asset it names. Nothing here
 * weakens the install rule: an asset that still has no digest is not installed.
 */
object Checksums {
    /** The largest checksum file read; a real one is a few lines. */
    const val MAX_BYTES = 64 * 1024

    private val PER_FILE = listOf(".sha256", ".sha256sum", ".sha256.txt")
    private val RELEASE_FILES = setOf(
        "sha256sums", "sha256sums.txt", "sha256sum", "sha256sum.txt",
        "checksums", "checksums.txt", "checksums.sha256", "checksum.txt",
    )
    private val HEX = Regex("^[0-9a-fA-F]{64}$")
    private val GNU = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")
    private val BSD = Regex("^SHA256\\s*\\((.+)\\)\\s*=\\s*([0-9a-fA-F]{64})$", RegexOption.IGNORE_CASE)

    /** Whether [name] is a checksum file rather than something to install. */
    fun isChecksumFile(name: String): Boolean {
        val n = name.lowercase()
        return n in RELEASE_FILES || PER_FILE.any { n.endsWith(it) }
    }

    /**
     * Reads a checksum file. Lines that name a file map that name (without
     * any leading path) to its digest; a file holding only a digest maps the
     * empty name to it.
     */
    fun parse(text: String): Map<String, Sha256> {
        val out = LinkedHashMap<String, Sha256>()
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        if (lines.size == 1 && HEX.matches(lines[0])) {
            Sha256.parse(lines[0])?.let { out[""] = it }
            return out
        }
        for (line in lines) {
            val gnu = GNU.matchEntire(line)
            val bsd = if (gnu == null) BSD.matchEntire(line) else null
            val (hex, name) = when {
                gnu != null -> gnu.groupValues[1] to gnu.groupValues[2]
                bsd != null -> bsd.groupValues[2] to bsd.groupValues[1]
                else -> continue
            }
            val digest = Sha256.parse(hex) ?: continue
            val key = name.trim().substringAfterLast('/')
            // A name listed twice with different digests is ambiguous: use neither.
            val earlier = out[key]
            if (earlier != null && earlier != digest) out.remove(key) else if (earlier == null) out[key] = digest
        }
        return out
    }

    /**
     * Fills the digest of every asset in [release] that has none, from the
     * release's checksum files. [fetch] reads one checksum file and returns
     * its text, or null when it cannot be read; each file is read at most once.
     */
    suspend fun fill(release: Release, fetch: suspend (Asset) -> String?): Release {
        val wanting = release.assets.filter { it.sha256 == null && !isChecksumFile(it.name) }
        if (wanting.isEmpty()) return release
        val byName = release.assets.associateBy { it.name.lowercase() }
        val read = HashMap<String, Map<String, Sha256>>()
        suspend fun digests(file: Asset): Map<String, Sha256> =
            read.getOrPut(file.name) { fetch(file)?.let(::parse) ?: emptyMap() }

        val releaseFiles = release.assets.filter { it.name.lowercase() in RELEASE_FILES }
        val filled = release.assets.map { asset ->
            if (asset !in wanting) return@map asset
            val own = PER_FILE.firstNotNullOfOrNull { byName[(asset.name + it).lowercase()] }
            val fromOwn = own?.let { f ->
                val d = digests(f)
                d[asset.name] ?: d[""]?.takeIf { d.size == 1 }
            }
            val digest = fromOwn ?: releaseFiles.firstNotNullOfOrNull { digests(it)[asset.name] }
            if (digest != null) asset.copy(sha256 = digest) else asset
        }
        return release.copy(assets = filled)
    }
}
