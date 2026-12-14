package dev.delivrous.auth

import dev.delivrous.auth.GrantLink.Parse
import dev.delivrous.auth.GrantLink.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class GrantLinkTest {
    private val token = "gnt_4f2c0b1e9d8a7c6b5a4f3e2d1c0b9a8f"

    private fun ok(text: String) = (GrantLink.parse(text) as Parse.Ok).grant

    private fun problem(text: String) = (GrantLink.parse(text) as Parse.Invalid).problem

    @Test fun `reads the forge and token`() {
        val g = ok("delivrous://grant?forge=https%3A%2F%2Fgit.example.com&token=$token")
        assertEquals("https://git.example.com", g.forge)
        assertEquals(token, g.token)
        assertEquals("https://git.example.com", ok("delivrous://grant?token=$token&forge=https://git.example.com/").forge)
        assertEquals("https://nas.lan:8443", ok("  delivrous://grant?forge=https://nas.lan:8443&token=$token \n").forge)
    }

    @Test fun `the token never shows in toString`() {
        assertFalse(ok("delivrous://grant?forge=https://git.example.com&token=$token").toString().contains(token))
    }

    @Test fun `other QR codes are not grants`() {
        assertEquals(Problem.NOT_A_GRANT, problem("https://git.example.com/r/wren"))
        assertEquals(Problem.NOT_A_GRANT, problem("delivrous://open?forge=https://git.example.com&token=$token"))
        assertEquals(Problem.NOT_A_GRANT, problem("WIFI:S:home;T:WPA;P:secret;;"))
        assertEquals(Problem.NOT_A_GRANT, problem(""))
    }

    @Test fun `the forge must be plain https`() {
        assertEquals(Problem.BAD_FORGE, problem("delivrous://grant?token=$token"))
        assertEquals(Problem.BAD_FORGE, problem("delivrous://grant?forge=http://git.example.com&token=$token"))
        assertEquals(Problem.BAD_FORGE, problem("delivrous://grant?forge=https://u:p@git.example.com&token=$token"))
    }

    @Test fun `a repeated key is refused so a link cannot name two forges`() {
        assertEquals(Problem.NOT_A_GRANT, problem("delivrous://grant?forge=https://a.example&forge=https://b.example&token=$token"))
    }

    @Test fun `the token must look like a token`() {
        assertEquals(Problem.BAD_TOKEN, problem("delivrous://grant?forge=https://git.example.com"))
        assertEquals(Problem.BAD_TOKEN, problem("delivrous://grant?forge=https://git.example.com&token=short"))
        assertEquals(Problem.BAD_TOKEN, problem("delivrous://grant?forge=https://git.example.com&token=has%20spaces%20in%20it%20yes"))
    }
}
