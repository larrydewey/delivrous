package dev.delivrous.sources.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginsTest {
    @Test fun `a bare host becomes an https origin`() {
        assertEquals("https://git.example.com", Origins.parse("git.example.com"))
        assertEquals("https://git.example.com", Origins.parse("  https://Git.Example.com/  "))
        assertEquals("https://git.example.com", Origins.parse("https://git.example.com/r/wren/releases"))
        assertEquals("https://nas.lan:8443", Origins.parse("nas.lan:8443"))
        assertEquals("https://git.example.com", Origins.parse("https://git.example.com:443"))
    }

    @Test fun `plain http, credentials and queries are refused`() {
        assertNull(Origins.parse("http://git.example.com"))
        assertNull(Origins.parse("https://user:pass@git.example.com"))
        assertNull(Origins.parse("https://git.example.com/?token=abc"))
        assertNull(Origins.parse("ftp://git.example.com"))
        assertNull(Origins.parse(""))
        assertNull(Origins.parse("git example com"))
    }

    @Test fun `same origin compares scheme host and port`() {
        assertTrue(Origins.sameOrigin("https://git.example.com/r/wren", "https://git.example.com"))
        assertFalse(Origins.sameOrigin("https://git.example.com:8443/r/wren", "https://git.example.com"))
        assertFalse(Origins.sameOrigin("http://git.example.com/r/wren", "https://git.example.com"))
        assertFalse(Origins.sameOrigin("https://evil.example.com/r/wren", "https://git.example.com"))
    }
}
