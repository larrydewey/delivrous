package dev.delivrous.sources.forgejo

import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.LatestCheck
import dev.delivrous.sources.api.SourceException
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

/** The Forgejo adapter against responses recorded from Codeberg (trimmed). */
class ForgejoAdapterTest {
    private val server = MockWebServer()
    private val codeberg = Source(3, SourceKind.FORGEJO, "https://codeberg.org", "Codeberg")
    private val neo = AppRef(codeberg, "NeoApplications/Neo-Store")
    private lateinit var adapter: ForgejoAdapter

    @Before fun start() {
        server.start()
        val toServer = Interceptor { chain ->
            val url = chain.request().url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(url).build())
        }
        adapter = ForgejoAdapter(OkHttpClient.Builder().addInterceptor(toServer).build())
    }

    @After fun stop() = server.close()

    private fun respond(code: Int, file: String? = null) {
        val b = MockResponse.Builder().code(code)
        if (file != null) b.body(javaClass.getResource("/forgejo/$file")!!.readText())
        server.enqueue(b.build())
    }

    @Test fun `probe reads the version`() = runTest {
        respond(200, "version.json")
        val s = adapter.probe("codeberg.org")
        assertEquals("https://codeberg.org", s.origin)
        assertTrue(s.version.startsWith("17."))
        assertEquals("/api/v1/version", server.takeRequest().url.encodedPath)
    }

    @Test fun `probe refuses a server that is not Forgejo`() = runTest {
        respond(404)
        try {
            adapter.probe("example.com")
            fail("expected BadResponse")
        } catch (_: SourceException.BadResponse) {
        }
    }

    @Test fun `recognises repository links on an added server only`() {
        val sources = listOf(codeberg)
        assertEquals("NeoApplications/Neo-Store", adapter.recognise("https://codeberg.org/NeoApplications/Neo-Store/releases", sources)?.path)
        assertNull(adapter.recognise("https://codeberg.org/explore/repos", sources))
        assertNull(adapter.recognise("https://codeberg.org/NeoApplications", sources))
        assertNull(adapter.recognise("https://git.example.com/a/b", sources))
    }

    @Test fun `a release with no checksum file has no digest`() = runTest {
        respond(200, "latest-neostore.json")
        val found = adapter.latest(neo, includeBeta = false, etag = null) as LatestCheck.Found
        assertEquals("1.3.3", found.release.versionName)
        val apk = found.release.assets.single()
        assertEquals("Neo_Store_1.3.3_release.apk", apk.name)
        assertNull(apk.sha256)
        assertEquals("/api/v1/repos/NeoApplications/Neo-Store/releases/latest", server.takeRequest().url.encodedPath)
    }

    @Test fun `a SHA256SUMS file gives the APK its digest`() = runTest {
        respond(200, "latest-with-sums.json")
        respond(200, "SHA256SUMS")
        val found = adapter.latest(neo, includeBeta = false, etag = null) as LatestCheck.Found
        val apk = found.release.assets.first { it.name.endsWith(".apk") }
        assertEquals("5f0c1d6a8e1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5", apk.sha256?.hex)
        server.takeRequest()
        assertEquals("/NeoApplications/Neo-Store/releases/download/1.3.4/SHA256SUMS", server.takeRequest().url.encodedPath)
    }

    @Test fun `beta builds come from the list and files from elsewhere are left out`() = runTest {
        respond(200, "releases-neostore.json")
        val found = adapter.latest(neo, includeBeta = true, etag = null) as LatestCheck.Found
        assertEquals("1.4.0-beta1", found.release.tag)
        assertTrue(found.release.isBeta)
        assertEquals(listOf("Neo_Store_1.4.0-beta1.apk"), found.release.assets.map { it.name })
    }

    @Test fun `the list hides beta builds unless asked`() = runTest {
        respond(200, "releases-neostore.json")
        assertEquals(listOf("1.3.3", "1.3.2", "1.3.1"), adapter.releases(neo, includeBeta = false).map { it.tag })
    }

    @Test fun `no stable release is told apart from no repository`() = runTest {
        respond(404)
        server.enqueue(MockResponse.Builder().code(200).body("[]").build())
        assertEquals(LatestCheck.NoRelease, adapter.latest(neo, includeBeta = false, etag = null))
        respond(404)
        respond(404)
        try {
            adapter.latest(neo, includeBeta = false, etag = null)
            fail("expected NotFound")
        } catch (_: SourceException.NotFound) {
        }
    }

    @Test fun `summary reads the repository`() = runTest {
        respond(200, "repo-neostore.json")
        assertEquals("Neo-Store", adapter.summary(neo).name)
    }
}
