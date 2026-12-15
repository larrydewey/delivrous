package dev.delivrous.auth

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TokenInterceptorTest {
    private val tokens = mapOf("https://git.example.com" to "gnt_one", "https://nas.lan:8443" to "gnt_two", "https://github.com" to "ghp_three")
    private val scopes = listOf(
        TokenScope("https://git.example.com/api/v1/", "https://git.example.com"),
        TokenScope("https://nas.lan:8443/api/v1/", "https://nas.lan:8443"),
        TokenScope("https://api.github.com/", "https://github.com"),
    )

    /** Runs [url] through the interceptor and returns the Authorization header that would be sent. */
    private fun sent(url: String, preset: String? = null): String? {
        var seen: Request? = null
        val capture = Interceptor { chain ->
            seen = chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body("".toResponseBody()).build()
        }
        val client = OkHttpClient.Builder().addInterceptor(TokenInterceptor({ scopes }) { tokens[it] }).addInterceptor(capture).build()
        val b = Request.Builder().url(url)
        if (preset != null) b.header("Authorization", preset)
        client.newCall(b.build()).execute().close()
        return seen!!.header("Authorization")
    }

    @Test fun `adds the forge's own token to its api routes`() {
        assertEquals("Bearer gnt_one", sent("https://git.example.com/api/v1/repos"))
        assertEquals("Bearer gnt_one", sent("https://git.example.com/api/v1/repos/cella/releases/v1/files/cella.apk"))
        assertEquals("Bearer gnt_two", sent("https://nas.lan:8443/api/v1/repos"))
        assertEquals("Bearer ghp_three", sent("https://api.github.com/repos/a/b/releases"))
    }

    @Test fun `never adds a token anywhere else`() {
        assertNull(sent("https://git.example.com/r/wren/releases/v0.5.0/files/wren.apk"))
        assertNull(sent("https://other.example.com/api/v1/repos"))
        assertNull(sent("https://git.example.com:8443/api/v1/repos"))
        assertNull(sent("http://git.example.com/api/v1/repos"))
        assertNull(sent("https://github.com/api/v1/repos"))
        assertNull(sent("https://github.com/a/b/releases/download/v1/app.apk"))
        assertNull(sent("https://api.github.com.evil.example/repos"))
        assertNull(sent("https://git.example.com/api/v1/../../r/wren"))
    }

    @Test fun `keeps a header the caller set`() {
        assertEquals("Bearer scanned", sent("https://git.example.com/api/v1/repos", preset = "Bearer scanned"))
    }
}
