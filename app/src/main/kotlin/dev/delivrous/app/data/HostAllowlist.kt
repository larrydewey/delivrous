package dev.delivrous.app.data

import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * The hosts requests may reach: those of the sources the user added, plus a
 * host the user is adding right now, for the one check before it is saved.
 */
class HostAllowlist {
    @Volatile private var sources: Set<String> = emptySet()
    private val adding = ConcurrentHashMap.newKeySet<String>()

    fun current(): Set<String> = sources + adding

    fun setSources(baseUrls: List<String>) {
        sources = baseUrls.mapNotNull(::hostOf).toSet()
    }

    /** Allows [origin] while [block] runs: the user typed or scanned it and asked Delivrous to check it. */
    suspend fun <T> whileAdding(origin: String, block: suspend () -> T): T {
        val host = hostOf(origin) ?: return block()
        val added = adding.add(host)
        try {
            return block()
        } finally {
            if (added) adding.remove(host)
        }
    }

    private fun hostOf(url: String): String? = runCatching { URI(url).host?.lowercase() }.getOrNull()
}
