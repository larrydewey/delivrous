package dev.delivrous.sources.gitlab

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

/** The GitLab adapter against responses recorded from gitlab.com (trimmed). */
class GitLabAdapterTest {
    private val server = MockWebServer()
    private val gitlab = Source(4, SourceKind.GITLAB, "https://gitlab.com", "GitLab")
    private val waveUp = AppRef(gitlab, "juanitobananas/wave-up")
    private var token = false
    private lateinit var adapter: GitLabAdapter

    @Before fun start() {
        server.start()
        val toServer = Interceptor { chain ->
            val url = chain.request().url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(url).build())
        }
        adapter = GitLabAdapter(OkHttpClient.Builder().addInterceptor(toServer).build(), TokenPresence { token })
    }

    @After fun stop() = server.close()

    private fun respond(code: Int, file: String? = null, etag: String? = null) {
        val b = MockResponse.Builder().code(code)
        if (file != null) b.body(javaClass.getResource("/gitlab/$file")!!.readText())
        if (etag != null) b.addHeader("ETag", etag)
        server.enqueue(b.build())
    }

    @Test fun `recognises project links, nested groups included`() {
        val sources = listOf(gitlab)
        assertEquals("juanitobananas/wave-up", adapter.recognise("https://gitlab.com/juanitobananas/wave-up/-/releases", sources)?.path)
        assertEquals("fdroid/fdroidclient", adapter.recognise("https://gitlab.com/fdroid/fdroidclient.git", sources)?.path)
        assertEquals("a/b/c", adapter.recognise("https://gitlab.com/a/b/c", sources)?.path)
        assertNull(adapter.recognise("https://gitlab.com/explore/projects", sources))
        assertNull(adapter.recognise("https://gitlab.com/juanitobananas", sources))
        assertNull(adapter.recognise("https://gitlab.example.com/a/b", sources))
    }

    @Test fun `the project path is sent as one encoded segment`() = runTest {
        respond(200, "project-waveup.json")
        assertEquals("WaveUp", adapter.summary(waveUp).name)
        assertEquals("/api/v4/projects/juanitobananas%2Fwave-up", server.takeRequest().url.encodedPath)
    }

    @Test fun `latest skips upcoming releases and beta tags`() = runTest {
        respond(200, "releases-waveup.json", etag = "W/\"7d7f\"")
        val found = adapter.latest(waveUp, includeBeta = false, etag = null) as LatestCheck.Found
        assertEquals("v3.2.40", found.release.tag)
        assertEquals("W/\"7d7f\"", found.etag)
        val apk = found.release.assets.single()
        assertEquals("wave-up-standard-release-3.2.40.apk", apk.name)
        assertTrue(apk.url.startsWith("https://gitlab.com/juanitobananas/wave-up/-/releases/v3.2.40/downloads/"))
        // GitLab publishes no digest and this release has no checksum file.
        assertNull(apk.sha256)
    }

    @Test fun `beta tags count as beta builds, and links to other hosts are left out`() = runTest {
        respond(200, "releases-waveup.json")
        val found = adapter.latest(waveUp, includeBeta = true, etag = null) as LatestCheck.Found
        assertEquals("v3.3.0-beta.1", found.release.tag)
        assertTrue(found.release.isBeta)
        assertTrue(found.release.assets.none { it.name == "mirror.apk" })
    }

    @Test fun `an unchanged list costs a 304`() = runTest {
        respond(304)
        assertEquals(LatestCheck.NotModified, adapter.latest(waveUp, includeBeta = false, etag = "W/\"7d7f\""))
        assertEquals("W/\"7d7f\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test fun `a linked checksum file gives the APK its digest`() = runTest {
        respond(200, "releases-with-checksum.json")
        respond(200, "app-release.apk.sha256")
        val found = adapter.latest(AppRef(gitlab, "example/app"), includeBeta = false, etag = null) as LatestCheck.Found
        val apk = found.release.assets.first { it.name == "app-release.apk" }
        assertEquals("0d1e2f3a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e", apk.sha256?.hex)
    }

    @Test fun `package registry links are kept`() = runTest {
        respond(200, "releases-fdroidclient.json")
        val found = adapter.latest(AppRef(gitlab, "fdroid/fdroidclient"), includeBeta = false, etag = null) as LatestCheck.Found
        assertTrue(found.release.assets.any { it.name == "org.fdroid.fdroid_1023052.apk" })
    }

    @Test fun `a private project without a token looks missing, and a refused token asks again`() = runTest {
        respond(401)
        try {
            adapter.summary(waveUp)
            fail("expected NotFound")
        } catch (_: SourceException.NotFound) {
        }
        token = true
        respond(401)
        try {
            adapter.summary(waveUp)
            fail("expected Unauthorized")
        } catch (_: SourceException.Unauthorized) {
        }
    }

    @Test fun `token scope is the server's API only`() = runTest {
        assertEquals("https://gitlab.com/api/v4/", adapter.tokenScope(gitlab))
        server.enqueue(MockResponse.Builder().code(200).body("{}").build())
        assertEquals(TokenCheck.OK, adapter.checkToken("https://gitlab.com", "glpat-example"))
        assertEquals("Bearer glpat-example", server.takeRequest().headers["Authorization"])
    }

    @Test fun `probe accepts a GitLab server`() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("[{\"id\":1}]").build())
        assertEquals("https://gitlab.com", adapter.probe("gitlab.com"))
        server.enqueue(MockResponse.Builder().code(200).body("{\"version\":\"x\"}").build())
        try {
            adapter.probe("example.com")
            fail("expected BadResponse")
        } catch (_: SourceException.BadResponse) {
        }
    }
}
