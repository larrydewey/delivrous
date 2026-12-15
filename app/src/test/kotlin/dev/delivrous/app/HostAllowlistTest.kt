package dev.delivrous.app

import dev.delivrous.app.data.HostAllowlist
import dev.delivrous.auth.TokenScope
import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAllowlistTest {
    private fun source(kind: SourceKind, url: String) = Source(0, kind, url, url)

    @Test fun `only added sources and the source being added are allowed`() = runTest {
        val hosts = HostAllowlist()
        hosts.setSources(listOf(source(SourceKind.GNEIST, "https://git.example.com"), source(SourceKind.FORGEJO, "https://Codeberg.org")))
        assertEquals(setOf("git.example.com", "codeberg.org"), hosts.current())
        val during = hosts.whileAdding("https://new.example.com") { hosts.current() }
        assertTrue("new.example.com" in during)
        // Allowed only while the check runs.
        assertEquals(setOf("git.example.com", "codeberg.org"), hosts.current())
    }

    @Test fun `a source being added that is already a source stays allowed afterwards`() = runTest {
        val hosts = HostAllowlist()
        hosts.setSources(listOf(source(SourceKind.GNEIST, "https://git.example.com")))
        hosts.whileAdding("https://git.example.com") { }
        assertEquals(setOf("git.example.com"), hosts.current())
    }

    @Test fun `each source's adapter names its hosts and token scope`() {
        val hosts = HostAllowlist(
            hostsOf = { if (it.kind == SourceKind.GITHUB) setOf("github.com", "api.github.com") else setOf("f-droid.org") },
            scopeOf = { if (it.kind == SourceKind.GITHUB) "https://api.github.com/" else null },
        )
        hosts.setSources(listOf(source(SourceKind.GITHUB, "https://github.com"), source(SourceKind.FDROID, "https://f-droid.org/repo")))
        assertEquals(setOf("github.com", "api.github.com", "f-droid.org"), hosts.current())
        assertEquals(listOf(TokenScope("https://api.github.com/", "https://github.com")), hosts.tokenScopes())
    }
}
