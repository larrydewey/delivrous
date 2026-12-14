package dev.delivrous.app.data

import dev.delivrous.auth.TokenScope
import dev.delivrous.core.model.Source
import dev.delivrous.sources.api.Origins
import java.util.concurrent.ConcurrentHashMap

/**
 * What requests may reach, from the sources the user added: the hosts each
 * source's adapter names (its own host, plus for GitHub the hosts it sends
 * files from), and where each source's token may go. A host the user is
 * adding right now is allowed too, for the one check before it is saved.
 */
class HostAllowlist(
    private val hostsOf: (Source) -> Set<String> = { setOfNotNull(Origins.hostOf(it.baseUrl)) },
    private val scopeOf: (Source) -> String? = { null },
) {
    @Volatile private var hosts: Set<String> = emptySet()

    @Volatile private var scopes: List<TokenScope> = emptyList()
    private val adding = ConcurrentHashMap.newKeySet<String>()

    fun current(): Set<String> = hosts + adding

    fun tokenScopes(): List<TokenScope> = scopes

    fun setSources(sources: List<Source>) {
        hosts = sources.flatMap(hostsOf).map { it.lowercase() }.toSet()
        // A token is keyed by its source's address, as the vault stores it.
        scopes = sources.mapNotNull { s -> scopeOf(s)?.let { TokenScope(it, s.baseUrl) } }
    }

    /** Allows the host of [url] while [block] runs: the user typed it and asked Delivrous to check it. */
    suspend fun <T> whileAdding(url: String, block: suspend () -> T): T {
        val host = Origins.hostOf(url) ?: return block()
        val added = adding.add(host)
        try {
            return block()
        } finally {
            if (added) adding.remove(host)
        }
    }
}
