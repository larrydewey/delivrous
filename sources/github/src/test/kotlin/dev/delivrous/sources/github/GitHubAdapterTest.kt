package dev.delivrous.sources.github

import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.LatestCheck
import dev.delivrous.sources.api.SourceException
import dev.delivrous.sources.api.TokenCheck
import dev.delivrous.sources.api.TokenPresence
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** The GitHub adapter against responses recorded from api.github.com (trimmed). */
class GitHubAdapterTest {
    private val server = MockWebServer()
    private val github = Source(2, SourceKind.GITHUB, "https://github.com", "GitHub")
    private val obtainium = AppRef(github, "ImranR98/Obtainium")
    private var token = false
    private val hosts = mutableListOf<String>()
    private lateinit var adapter: GitHubAdapter

    @Before fun start() {
        server.start()
        val toServer = Interceptor { chain ->
            hosts += chain.request().url.host
            val url = chain.request().url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(url).build())
        }
        adapter = GitHubAdapter(OkHttpClient.Builder().addInterceptor(toServer).build(), TokenPresence { token }, now = { 1_800_000_000_000 })
    }

    @After fun stop() = server.close()

    private fun fixture(name: String) = javaClass.getResource("/github/$name")!!.readText()

    private fun respond(code: Int, file: String? = null, headers: Map<String, String> = emptyMap()) {
        val b = MockResponse.Builder().code(code)
        if (file != null) b.body(fixture(file))
        headers.forEach { (k, v) -> b.addHeader(k, v) }
        server.enqueue(b.build())
    }

    @Test fun `recognises repository links and nothing else`() {
        val sources = listOf(github)
        assertEquals("ImranR98/Obtainium", adapter.recognise("https://github.com/ImranR98/Obtainium", sources)?.path)
        assertEquals("ImranR98/Obtainium", adapter.recognise("https://github.com/ImranR98/Obtainium/releases/tag/v1.7.5", sources)?.path)
        assertEquals("a/b", adapter.recognise("https://github.com/a/b.git", sources)?.path)
        assertNull(adapter.recognise("https://github.com/settings/tokens", sources))
        assertNull(adapter.recognise("https://github.com/ImranR98", sources))
        assertNull(adapter.recognise("http://github.com/a/b", sources))
        assertNull(adapter.recognise("https://gitlab.com/a/b", sources))
        // GitHub must be one of the user's sources.
        assertNull(adapter.recognise("https://github.com/a/b", emptyList()))
    }

    @Test fun `latest stable release keeps the API digests`() = runTest {
        respond(200, "latest-obtainium.json", mapOf("ETag" to "W/\"abc\""))
        val found = adapter.latest(obtainium, includeBeta = false, etag = null) as LatestCheck.Found
        assertEquals("1.7.5", found.release.versionName)
        assertEquals("W/\"abc\"", found.etag)
        val apk = found.release.assets.first { it.name == "app-arm64-v8a-release.apk" }
        assertEquals("dd80da62348d5ad57a8d53ef4247f90d4f58c396a4ab797218ca3eb6d3b96918", apk.sha256?.hex)
        assertEquals("github.com", java.net.URI(apk.url).host)
        assertEquals("/repos/ImranR98/Obtainium/releases/latest", server.takeRequest().url.encodedPath)
        // Every asset had a digest: no checksum file was read.
        assertEquals(1, server.requestCount)
    }

    @Test fun `a release without API digests takes them from its checksum file`() = runTest {
        respond(200, "latest-no-digest.json")
        respond(200, "app-arm64-v8a-release.apk.sha256")
        val found = adapter.latest(obtainium, includeBeta = false, etag = null) as LatestCheck.Found
        val apk = found.release.assets.first { it.name == "app-arm64-v8a-release.apk" }
        assertEquals("dd80da62348d5ad57a8d53ef4247f90d4f58c396a4ab797218ca3eb6d3b96918", apk.sha256?.hex)
        // Files without a checksum file stay without a digest, and so cannot be installed.
        assertNull(found.release.assets.first { it.name == "app-release.apk" }.sha256)
        server.takeRequest()
        assertEquals("/ImranR98/Obtainium/releases/download/v1.7.5/app-arm64-v8a-release.apk.sha256", server.takeRequest().url.encodedPath)
    }

    @Test fun `an unchanged release costs a 304`() = runTest {
        respond(304)
        assertEquals(LatestCheck.NotModified, adapter.latest(obtainium, includeBeta = false, etag = "W/\"abc\""))
        assertEquals("W/\"abc\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test fun `beta builds come from the list, skipping drafts`() = runTest {
        respond(200, "releases-obtainium.json")
        val found = adapter.latest(obtainium, includeBeta = true, etag = null) as LatestCheck.Found
        assertEquals("v1.8.0-beta.1", found.release.tag)
        assertTrue(found.release.isBeta)
    }

    @Test fun `the release list hides beta builds unless asked`() = runTest {
        respond(200, "releases-obtainium.json")
        val tags = adapter.releases(obtainium, includeBeta = false).map { it.tag }
        assertEquals(listOf("v1.7.5", "v1.7.4", "v1.7.3", "v1.7.2"), tags)
    }

    @Test fun `no stable release is told apart from no repository`() = runTest {
        respond(404, "error-404.json")
        respondBody(200, "[]")
        assertEquals(LatestCheck.NoRelease, adapter.latest(obtainium, includeBeta = false, etag = null))

        respond(404, "error-404.json")
        respond(404, "error-404.json")
        try {
            adapter.latest(obtainium, includeBeta = false, etag = null)
            fail("expected NotFound")
        } catch (_: SourceException.NotFound) {
        }
    }

    @Test fun `an exhausted hourly limit reports when it resets`() = runTest {
        respond(403, headers = mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "1800000600"))
        try {
            adapter.summary(obtainium)
            fail("expected RateLimited")
        } catch (e: SourceException.RateLimited) {
            assertEquals(600L, e.retryAfterSeconds)
        }
    }

    @Test fun `summary reads the repository`() = runTest {
        respond(200, "repo-obtainium.json")
        val s = adapter.summary(obtainium)
        assertEquals("Obtainium", s.name)
        assertEquals(false, s.isPrivate)
    }

    @Test fun `with a token, files come through the API address`() = runTest {
        token = true
        respond(200, "latest-obtainium.json")
        val found = adapter.latest(obtainium, includeBeta = false, etag = null) as LatestCheck.Found
        assertTrue(found.release.assets.all { java.net.URI(it.url).host == "api.github.com" })
    }

    @Test fun `a refused token is told apart from a good one`() = runTest {
        respondBody(200, "{}")
        assertEquals(TokenCheck.OK, adapter.checkToken("ghp_example"))
        assertEquals("Bearer ghp_example", server.takeRequest().headers["Authorization"])
        respondBody(401, "{}")
        assertEquals(TokenCheck.REFUSED, adapter.checkToken("ghp_example"))
    }

    @Test fun `requests stay on GitHub's own hosts`() = runTest {
        respond(200, "latest-no-digest.json")
        respond(200, "app-arm64-v8a-release.apk.sha256")
        adapter.latest(obtainium, includeBeta = false, etag = null)
        assertTrue(hosts.all { it in GitHubAdapter.HOSTS })
        assertEquals(GitHubAdapter.HOSTS, adapter.hosts(github))
    }

    private fun respondBody(code: Int, body: String) = server.enqueue(MockResponse.Builder().code(code).body(body).build())
}
