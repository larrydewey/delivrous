package dev.delivrous.sources.gneist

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** The Gneist adapter against responses recorded from Gneist's API shapes. */
class GneistAdapterTest {
    private val server = MockWebServer()
    private val forge = Source(1, SourceKind.GNEIST, "https://git.example.com", "Your Gneist forge")
    private val wren = AppRef(forge, "wren")
    private var token = false
    private lateinit var adapter: GneistAdapter

    @Before fun start() {
        server.start()
        // Forges are HTTPS only; send the requests to the local fake instead.
        val toServer = Interceptor { chain ->
            val url = chain.request().url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(url).build())
        }
        val client = OkHttpClient.Builder().addInterceptor(toServer).build()
        adapter = GneistAdapter(client, TokenPresence { token })
    }

    @After fun stop() = server.close()

    private fun fixture(name: String) = javaClass.getResource("/gneist/$name")!!.readText()

    private fun respond(code: Int, file: String? = null, etag: String? = null) {
        val b = MockResponse.Builder().code(code)
        if (file != null) b.body(fixture(file)).addHeader("Content-Type", "application/json")
        if (etag != null) b.addHeader("ETag", etag)
        server.enqueue(b.build())
    }

    @Test fun `probe reads the version and capabilities`() = runTest {
        respond(200, "info.json")
        val f = adapter.probe("git.example.com")
        assertEquals("https://git.example.com", f.origin)
        assertEquals("0.3.0", f.version)
        assertTrue(f.publicReleases)
        assertTrue(f.releasesRead)
        assertEquals("/api/v1/info", server.takeRequest().url.encodedPath)
    }

    @Test fun `an older forge has no public releases API`() = runTest {
        respond(200, "info-old.json")
        val f = adapter.probe("https://git.example.com")
        assertFalse(f.publicReleases)
        assertFalse(f.releasesRead)
    }

    @Test fun `an address that is not a forge is refused`() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("<html>hello</html>").build())
        try {
            adapter.probe("https://git.example.com")
            fail()
        } catch (_: SourceException.BadResponse) {
        }
    }

    @Test fun `recognises repository links on an added forge only`() {
        assertEquals(wren, adapter.recognise("https://git.example.com/r/wren", listOf(forge)))
        assertEquals(wren, adapter.recognise("https://git.example.com/r/wren/releases/v0.5.0", listOf(forge)))
        assertNull(adapter.recognise("https://other.example.com/r/wren", listOf(forge)))
        assertNull(adapter.recognise("https://git.example.com/settings", listOf(forge)))
        assertNull(adapter.recognise("http://git.example.com/r/wren", listOf(forge)))
    }

    @Test fun `latest stable release maps files to public download links`() = runTest {
        respond(200, "latest-wren.json", etag = "\"r5\"")
        val r = adapter.latest(wren, includeBeta = false, etag = null) as LatestCheck.Found
        assertEquals("\"r5\"", r.etag)
        assertEquals("v0.5.0", r.release.tag)
        assertEquals("0.5.0", r.release.versionName)
        assertFalse(r.release.isBeta)
        assertEquals(1797100000_000L, r.release.publishedAtEpochMs)
        val apk = r.release.assets.first()
        assertEquals("https://git.example.com/r/wren/releases/v0.5.0/files/wren-0.5.0-arm64-v8a.apk", apk.url)
        assertEquals("4fa26b00000000000000000000000000000000000000000000000000003d910c", apk.sha256?.hex)
        assertEquals(10276044L, apk.sizeBytes)
        val req = server.takeRequest()
        assertEquals("/api/v1/public/repos/wren/releases/latest", req.url.encodedPath)
        assertNull(req.headers["Authorization"])
    }

    @Test fun `an unchanged release costs a 304`() = runTest {
        respond(304)
        assertEquals(LatestCheck.NotModified, adapter.latest(wren, includeBeta = false, etag = "\"r5\""))
        assertEquals("\"r5\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test fun `with beta builds the newest release of any kind wins`() = runTest {
        respond(200, "releases-wren.json", etag = "\"l9\"")
        val r = adapter.latest(wren, includeBeta = true, etag = null) as LatestCheck.Found
        assertEquals("v0.6.0-beta.1", r.release.tag)
        assertTrue(r.release.isBeta)
        assertEquals("/api/v1/public/repos/wren/releases", server.takeRequest().url.encodedPath)
    }

    @Test fun `only beta builds means no release for a stable follower`() = runTest {
        respond(404, "error-404.json")
        respond(200, "releases-beta-only.json")
        assertEquals(LatestCheck.NoRelease, adapter.latest(AppRef(forge, "starjack"), includeBeta = false, etag = null))
    }

    @Test fun `a private or missing repository is not found`() = runTest {
        respond(404, "error-404.json")
        respond(404, "error-404.json")
        try {
            adapter.latest(AppRef(forge, "secret"), includeBeta = false, etag = null)
            fail()
        } catch (_: SourceException.NotFound) {
        }
    }

    @Test fun `a forge without the public API says it needs a newer Gneist`() = runTest {
        respond(401, "error-401.json")
        try {
            adapter.latest(wren, includeBeta = false, etag = null)
            fail()
        } catch (e: SourceException.Unsupported) {
            assertEquals(GneistAdapter.CAP_PUBLIC, e.detail)
        }
    }

    @Test fun `releases hide beta builds unless asked`() = runTest {
        respond(200, "releases-wren.json")
        assertEquals(listOf("v0.5.0"), adapter.releases(wren, includeBeta = false).map { it.tag })
        respond(200, "releases-wren.json")
        assertEquals(listOf("v0.6.0-beta.1", "v0.5.0"), adapter.releases(wren, includeBeta = true).map { it.tag })
    }

    @Test fun `browse lists public repositories anonymously`() = runTest {
        respond(200, "public-repos.json")
        val apps = adapter.browse(forge)
        assertEquals(listOf("wren", "starjack"), apps.map { it.name })
        assertFalse(apps.any { it.isPrivate })
        assertEquals("/api/v1/public/repos", server.takeRequest().url.encodedPath)
    }

    @Test fun `with a token the private routes and file links are used`() = runTest {
        token = true
        respond(200, "repos.json")
        val apps = adapter.browse(forge)
        assertTrue(apps.first { it.name == "cella" }.isPrivate)
        assertEquals("/api/v1/repos", server.takeRequest().url.encodedPath)

        respond(200, "latest-wren.json")
        val r = adapter.latest(wren, includeBeta = false, etag = null) as LatestCheck.Found
        assertEquals("https://git.example.com/api/v1/repos/wren/releases/v0.5.0/files/wren-0.5.0-arm64-v8a.apk", r.release.assets.first().url)
        val req = server.takeRequest()
        assertEquals("/api/v1/repos/wren/releases/latest", req.url.encodedPath)
        // The adapter never adds the token itself; the app's HTTP client does.
        assertNull(req.headers["Authorization"])

        respond(200, "repo-cella.json")
        val s = adapter.summary(AppRef(forge, "cella"))
        assertEquals("Private cellar notes", s.description)
        assertTrue(s.isPrivate)
    }

    @Test fun `a refused token reads as unauthorized`() = runTest {
        token = true
        respond(401, "error-401.json")
        try {
            adapter.latest(wren, includeBeta = false, etag = null)
            fail()
        } catch (_: SourceException.Unauthorized) {
        }
    }

    @Test fun `a scanned token is checked before it is stored`() = runTest {
        respond(200, "repos.json")
        assertEquals(TokenCheck.OK, adapter.checkToken("https://git.example.com", "gnt_abc"))
        val req = server.takeRequest()
        assertEquals("/api/v1/repos", req.url.encodedPath)
        assertEquals("Bearer gnt_abc", req.headers["Authorization"])
        respond(401, "error-401.json")
        assertEquals(TokenCheck.REFUSED, adapter.checkToken("https://git.example.com", "gnt_old"))
    }

    @Test fun `names are percent-encoded so they cannot add path levels`() = runTest {
        respond(200, "latest-wren.json")
        adapter.latest(AppRef(forge, "../admin"), includeBeta = false, etag = null)
        assertEquals("/api/v1/public/repos/..%2Fadmin/releases/latest", server.takeRequest().url.encodedPath)
    }

    @Test fun `recorded 0_3_0 releases use the forge's own file links`() = runTest {
        respond(200, "releases-open.json", etag = "\"ad04\"")
        val open = AppRef(forge, "open")
        val r = adapter.latest(open, includeBeta = true, etag = null) as LatestCheck.Found
        assertEquals("v2-rc", r.release.tag)
        assertTrue(r.release.isBeta)
        assertEquals("https://git.example.com/r/open/releases/v2-rc/files/app.apk", r.release.assets.single().url)
        assertEquals(8L, r.release.assets.single().sizeBytes)
        respond(200, "releases-open.json")
        assertEquals(listOf("v1"), adapter.releases(open, includeBeta = false).map { it.tag })
    }

    @Test fun `recorded token release links go through the api route`() = runTest {
        token = true
        respond(200, "latest-secret.json")
        val r = adapter.latest(AppRef(forge, "secret"), includeBeta = false, etag = null) as LatestCheck.Found
        assertEquals("https://git.example.com/api/v1/repos/secret/releases/v1/files/app.apk", r.release.assets.single().url)
        assertEquals("7138fe7bf7190e5a982f6dd0abb5344ac5fe44159baecc51253146e2fbf3dde3", r.release.assets.single().sha256?.hex)
    }

    @Test fun `a file link to another host is ignored`() = runTest {
        respond(200, "latest-foreign-url.json")
        val r = adapter.latest(AppRef(forge, "open"), includeBeta = false, etag = null) as LatestCheck.Found
        assertEquals("https://git.example.com/r/open/releases/v1/files/app.apk", r.release.assets.single().url)
    }

    @Test fun `rate limits carry the retry delay`() = runTest {
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "120").build())
        try {
            adapter.browse(forge)
            fail()
        } catch (e: SourceException.RateLimited) {
            assertEquals(120L, e.retryAfterSeconds)
        }
    }

    @Test fun `unreadable JSON is a bad response, not a crash`() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("{\"oops\":").build())
        try {
            adapter.browse(forge)
            fail()
        } catch (_: SourceException.BadResponse) {
        }
    }
}
