package dev.delivrous.app

import dev.delivrous.app.data.HostAllowlist
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAllowlistTest {
    @Test fun `only added sources and the forge being added are allowed`() = runTest {
        val hosts = HostAllowlist()
        hosts.setSources(listOf("https://git.example.com", "https://Codeberg.org"))
        assertEquals(setOf("git.example.com", "codeberg.org"), hosts.current())
        val during = hosts.whileAdding("https://new.example.com") { hosts.current() }
        assertTrue("new.example.com" in during)
        // Allowed only while the check runs.
        assertEquals(setOf("git.example.com", "codeberg.org"), hosts.current())
    }

    @Test fun `a forge being added that is already a source stays allowed afterwards`() = runTest {
        val hosts = HostAllowlist()
        hosts.setSources(listOf("https://git.example.com"))
        hosts.whileAdding("https://git.example.com") { }
        assertEquals(setOf("git.example.com"), hosts.current())
    }
}
