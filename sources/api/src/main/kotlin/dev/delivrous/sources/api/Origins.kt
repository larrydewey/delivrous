package dev.delivrous.sources.api

import java.net.URI
import java.net.URISyntaxException

/** Turns what the user typed or scanned into a forge origin. */
object Origins {
    /**
     * Returns `https://host[:port]` for input such as `git.example.com`,
     * `https://git.example.com/` or `https://git.example.com/r/wren`, or
     * null when it is not a plain HTTPS address. Addresses with a user name,
     * password, query or a scheme other than HTTPS are refused: Delivrous
     * talks to forges over HTTPS only and never puts credentials in URLs.
     */
    fun parse(input: String): String? {
        val text = input.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        val withScheme = if ("://" in text) text else "https://$text"
        val uri = try {
            URI(withScheme)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        return "https://$host$port"
    }

    /** Whether [url] is on the forge at [origin]: same scheme, host and port. */
    fun sameOrigin(url: String, origin: String): Boolean {
        val a = of(url) ?: return false
        return a == parse(origin)
    }

    /** The host of an HTTPS address, lowercased, or null. */
    fun hostOf(url: String): String? = of(url)?.removePrefix("https://")?.substringBefore(':')

    /** The origin of a full HTTPS address, keeping nothing of its path, or null. */
    fun of(url: String): String? = try {
        val uri = URI(url.trim())
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null) {
            null
        } else {
            val host = uri.host?.lowercase() ?: return null
            val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
            "https://$host$port"
        }
    } catch (_: URISyntaxException) {
        null
    }
}
