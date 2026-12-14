package dev.delivrous.sources.fdroid

import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.CertDigest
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
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The F-Droid adapter against a small repository signed with a test key
 * (made with keytool and jarsigner), and against F-Droid's real entry.jar.
 */
class FdroidAdapterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val repoKey = CertDigest.parse("549f225cc31cbe29d1899215096776c3ac1f2f149301dc921c663435e654ac2e")!!
    private val repo = Source(5, SourceKind.FDROID, "https://repo.example.com/fdroid/repo", "Test repo", repoKey)
    private val wren = AppRef(repo, "dev.example.wren")
    private var clock = 1_800_000_000_000
    private lateinit var adapter: FdroidAdapter

    @Before fun start() {
        server.start()
        adapter = newAdapter()
    }

    private fun newAdapter(): FdroidAdapter {
        val toServer = Interceptor { chain ->
            val url = chain.request().url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(url).build())
        }
        return FdroidAdapter(OkHttpClient.Builder().addInterceptor(toServer).build(), tmp.root, now = { clock })
    }

    @After fun stop() = server.close()

    private fun bytes(name: String) = javaClass.getResource("/fdroid/$name")!!.readBytes()

    private fun respond(file: String, etag: String? = null) {
        val b = MockResponse.Builder().code(200).body(Buffer().write(bytes(file)))
        if (etag != null) b.addHeader("ETag", etag)
        server.enqueue(b.build())
    }

    private suspend fun expectUntrusted(block: suspend () -> Unit) {
        try {
            block()
            fail("expected Untrusted")
        } catch (_: SourceException.Untrusted) {
        }
    }

    @Test fun `reads the signed index and groups builds per CPU into one release`() = runTest {
        respond("entry.jar")
        respond("index-v2.json")
        val found = adapter.latest(wren, includeBeta = false, etag = null) as LatestCheck.Found
        assertEquals("/fdroid/repo/entry.jar", server.takeRequest().url.encodedPath)
        assertEquals("/fdroid/repo/index-v2.json", server.takeRequest().url.encodedPath)
        val r = found.release
        assertEquals("1.2.0", r.versionName)
        assertFalse(r.isBeta)
        assertEquals(2, r.assets.size)
        val arm = r.assets.first { it.hints.abis == setOf(Abi.ARM64_V8A) }
        assertEquals("dev.example.wren_1201.apk", arm.name)
        assertEquals("https://repo.example.com/fdroid/repo/dev.example.wren_1201.apk", arm.url)
        assertEquals("1".repeat(64), arm.sha256?.hex)
        assertEquals(1201L, arm.hints.versionCode)
        assertEquals(26, arm.hints.minSdk)
        assertEquals("a".repeat(64), arm.hints.signer?.hex)
    }

    @Test fun `beta builds only when asked`() = runTest {
        respond("entry.jar")
        respond("index-v2.json")
        val beta = adapter.latest(wren, includeBeta = true, etag = null) as LatestCheck.Found
        assertEquals("1.3.0-beta1", beta.release.versionName)
        assertTrue(beta.release.isBeta)
        assertEquals(listOf("1.2.0", "1.1.0"), adapter.releases(wren, includeBeta = false).map { it.versionName })
        // A build with no native code fits every CPU.
        assertEquals(emptySet<Abi>(), adapter.releases(wren, includeBeta = false).last().assets.single().hints.abis)
    }

    @Test fun `summary and browse use the English name`() = runTest {
        respond("entry.jar")
        respond("index-v2.json")
        val s = adapter.summary(wren)
        assertEquals("Wren", s.name)
        assertEquals("A small bird.", s.description)
        assertEquals("dev.example.wren", s.packageName)
        assertEquals(listOf("Cella", "Sneaky", "Wren"), adapter.browse(repo).map { it.name })
        assertEquals("Delivrous Test Repo", adapter.index(repo).name)
    }

    @Test fun `a file path that leaves the repository is dropped`() = runTest {
        respond("entry.jar")
        respond("index-v2.json")
        assertEquals(LatestCheck.NoRelease, adapter.latest(AppRef(repo, "dev.example.sneaky"), includeBeta = true, etag = null))
    }

    @Test fun `an entry signed by another key is refused`() = runTest {
        respond("entry-other-key.jar")
        expectUntrusted { adapter.index(repo) }
        assertEquals(1, server.requestCount)
    }

    @Test fun `an unsigned entry is refused`() = runTest {
        respond("entry-unsigned.jar")
        expectUntrusted { adapter.index(repo) }
    }

    @Test fun `an index that does not match the signed digest is refused`() = runTest {
        respond("entry-wrong-digest.jar")
        respond("index-v2.json")
        expectUntrusted { adapter.index(repo) }
    }

    @Test fun `an index older than one already seen is refused`() = runTest {
        respond("entry-newer.jar")
        respond("index-v2.json")
        adapter.index(repo)
        clock += 60 * 60 * 1000
        respond("entry-old.jar")
        expectUntrusted { adapter.index(repo) }
    }

    @Test fun `a repository with no pinned key is never read`() = runTest {
        expectUntrusted { adapter.index(repo.copy(repoKey = null)) }
        assertEquals(0, server.requestCount)
    }

    @Test fun `an unchanged entry costs one 304, and the cached index survives a restart`() = runTest {
        respond("entry.jar", etag = "\"e1\"")
        respond("index-v2.json")
        val first = adapter.latest(wren, includeBeta = false, etag = null) as LatestCheck.Found
        // A new adapter, as after the app restarts: it reads the cache from disk.
        adapter = newAdapter()
        server.enqueue(MockResponse.Builder().code(304).build())
        assertEquals(LatestCheck.NotModified, adapter.latest(wren, includeBeta = false, etag = first.etag))
        server.takeRequest()
        server.takeRequest()
        assertEquals("\"e1\"", server.takeRequest().headers["If-None-Match"])
    }

    @Test fun `a new entry with the same index digest skips the index download`() = runTest {
        respond("entry.jar")
        respond("index-v2.json")
        adapter.index(repo)
        clock += 60 * 60 * 1000
        respond("entry-newer.jar")
        adapter.index(repo)
        assertEquals(3, server.requestCount)
    }

    @Test fun `probe returns F-Droid's real signing key`() = runTest {
        respond("fdroid-org-entry.jar")
        val p = adapter.probe("https://f-droid.org/repo")
        assertEquals("43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab", p.signer.hex)
        assertEquals("https://f-droid.org/repo", p.address)
    }

    @Test fun `recognises package pages`() {
        val fdroid = Source(6, SourceKind.FDROID, "https://f-droid.org/repo", "F-Droid", repoKey)
        val izzy = Source(7, SourceKind.FDROID, "https://apt.izzysoft.de/fdroid/repo", "IzzyOnDroid", repoKey)
        val sources = listOf(fdroid, izzy)
        assertEquals(fdroid, adapter.recognise("https://f-droid.org/en/packages/org.example.app/", sources)?.source)
        assertEquals("org.example.app", adapter.recognise("https://f-droid.org/packages/org.example.app", sources)?.path)
        assertEquals(izzy, adapter.recognise("https://apt.izzysoft.de/fdroid/index/apk/org.example.app", sources)?.source)
        assertNull(adapter.recognise("https://f-droid.org/en/about/", sources))
        assertNull(adapter.recognise("https://example.org/packages/org.example.app", sources))
    }

    @Test fun `repository addresses as people share them`() {
        assertEquals("https://f-droid.org/repo", FdroidAdapter.repoAddress("https://f-droid.org/repo/"))
        assertEquals("https://apt.izzysoft.de/fdroid/repo", FdroidAdapter.repoAddress("fdroidrepos://apt.izzysoft.de/fdroid/repo?fingerprint=3BF0"))
        assertNull(FdroidAdapter.repoAddress("http://f-droid.org/repo"))
        assertEquals(
            "3bf0d6abfeae2f401707b6d966be743bf0eee49c2561b9ba39073711f628937a",
            FdroidAdapter.fingerprintIn("https://apt.izzysoft.de/fdroid/repo?fingerprint=3BF0D6ABFEAE2F401707B6D966BE743BF0EEE49C2561B9BA39073711F628937A")?.hex,
        )
    }
}
