package dev.delivrous.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.delivrous.app.data.HostAllowlist
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.data.Adapters
import dev.delivrous.app.data.KnownSource
import dev.delivrous.app.data.SourcesRepository.AddSource
import dev.delivrous.app.data.SourcesRepository.AddToken
import dev.delivrous.auth.GrantLink
import dev.delivrous.auth.TokenCipher
import dev.delivrous.auth.TokenVault
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.engine.work.HostGuard
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.fdroid.FdroidAdapter
import dev.delivrous.sources.forgejo.ForgejoAdapter
import dev.delivrous.sources.github.GitHubAdapter
import dev.delivrous.sources.gitlab.GitLabAdapter
import dev.delivrous.sources.api.Origins
import dev.delivrous.sources.gneist.GneistAdapter
import okio.Buffer
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Not encryption: the vault's behaviour is tested in :auth. This only keeps tokens apart by forge. */
private class PlainCipher : TokenCipher {
    override fun encrypt(plain: ByteArray, aad: ByteArray) = aad.size.toByte().let { byteArrayOf(it) } + aad + plain

    override fun decrypt(blob: ByteArray, aad: ByteArray): ByteArray {
        val n = blob[0].toInt()
        require(blob.copyOfRange(1, 1 + n).contentEquals(aad))
        return blob.copyOfRange(1 + n, blob.size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SourcesRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    // As in the app: each source's adapter names its hosts (GitHub's API host among them).
    private val hosts = HostAllowlist(hostsOf = { if (it.kind == SourceKind.GITHUB) GitHubAdapter.HOSTS else setOfNotNull(Origins.hostOf(it.baseUrl)) })
    private lateinit var db: DelivrousDatabase
    private lateinit var vault: TokenVault
    private lateinit var repo: SourcesRepository
    private val token = "gnt_4f2c0b1e9d8a7c6b5a4f3e2d1c0b9a8f00112233445"

    @Before fun start() {
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), DelivrousDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun stop() {
        db.close()
        server.close()
    }

    private fun build(scope: kotlinx.coroutines.CoroutineScope) {
        // The host guard sees the forge's real host; the request then goes to the local fake.
        val toServer = Interceptor { chain ->
            val url = chain.request().url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(url).build())
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(HostGuard(hosts::current))
            .addInterceptor(toServer)
            .build()
        val store = PreferenceDataStoreFactory.create(scope = scope) { tmp.newFolder().resolve("t.preferences_pb") }
        vault = TokenVault(store, PlainCipher(), scope)
        val adapters = Adapters(
            gneist = GneistAdapter(client, vault),
            github = GitHubAdapter(client, vault),
            forgejo = ForgejoAdapter(client),
            gitlab = GitLabAdapter(client, vault),
            fdroid = FdroidAdapter(client, tmp.newFolder("fdroid")),
        )
        repo = SourcesRepository(db.sources(), db.apps(), adapters, vault, hosts)
    }

    private fun info(version: String, caps: String) = MockResponse.Builder().code(200)
        .body("""{"site_name":"gneist","origin":"https://git.example.com","version":"$version"$caps}""").build()

    @Test fun `adding a forge reads its info through the host guard`() = runTest {
        build(backgroundScope)
        server.enqueue(info("0.3.0", ""","capabilities":["public_releases","releases_read"]"""))
        val r = repo.addGneist("git.example.com")
        assertTrue(r is AddSource.Added)
        assertEquals("https://git.example.com", db.sources().all().single().baseUrl)
    }

    @Test fun `a forge without the public API is not added`() = runTest {
        build(backgroundScope)
        server.enqueue(info("0.2.1", ""))
        assertEquals(AddSource.NeedsNewerGneist("0.2.1"), repo.addGneist("https://git.example.com"))
        assertTrue(db.sources().all().isEmpty())
    }

    @Test fun `a grant for another forge is refused without any request`() = runTest {
        build(backgroundScope)
        server.enqueue(info("0.3.0", ""","capabilities":["public_releases","releases_read"]"""))
        repo.addGneist("git.example.com")
        val forge = db.sources().all().single()
        val before = server.requestCount
        val grant = (GrantLink.parse("delivrous://grant?forge=https://evil.example.net&token=$token") as GrantLink.Parse.Ok).grant
        assertEquals(AddToken.WrongForge("https://evil.example.net"), repo.addToken(forge, grant))
        assertEquals(before, server.requestCount)
        assertNull(vault.tokenFor("https://evil.example.net"))
    }

    @Test fun `a grant for the forge is checked, then stored`() = runTest {
        build(backgroundScope)
        server.enqueue(info("0.3.0", ""","capabilities":["public_releases","releases_read"]"""))
        repo.addGneist("git.example.com")
        val forge = db.sources().all().single()
        server.enqueue(info("0.3.0", ""","capabilities":["public_releases","releases_read"]"""))
        server.enqueue(MockResponse.Builder().code(200).body("[]").build())
        val grant = (GrantLink.parse("delivrous://grant?forge=https%3A%2F%2Fgit.example.com&token=$token") as GrantLink.Parse.Ok).grant
        assertEquals(AddToken.Stored, repo.addToken(forge, grant))
        assertEquals(token, vault.tokenFor("https://git.example.com"))
    }

    @Test fun `a refused grant is not stored`() = runTest {
        build(backgroundScope)
        server.enqueue(info("0.3.0", ""","capabilities":["public_releases","releases_read"]"""))
        repo.addGneist("git.example.com")
        val forge = db.sources().all().single()
        server.enqueue(info("0.3.0", ""","capabilities":["public_releases","releases_read"]"""))
        server.enqueue(MockResponse.Builder().code(401).body("""{"error":"Sign in first."}""").build())
        val grant = (GrantLink.parse("delivrous://grant?forge=https://git.example.com&token=$token") as GrantLink.Parse.Ok).grant
        assertEquals(AddToken.Refused, repo.addToken(forge, grant))
        assertNull(vault.tokenFor("https://git.example.com"))
    }

    private fun jar(name: String) = MockResponse.Builder().code(200)
        .body(Buffer().write(javaClass.getResource("/fdroid/$name")!!.readBytes())).build()

    private val fdroidKey = CertDigest.parse("43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab")!!

    @Test fun `GitHub is added without any request`() = runTest {
        build(backgroundScope)
        assertTrue(repo.addGitHub() is AddSource.Added)
        assertEquals(0, server.requestCount)
        assertTrue(repo.addGitHub() is AddSource.AlreadyAdded)
    }

    @Test fun `a Forgejo server is checked before it is added`() = runTest {
        build(backgroundScope)
        server.enqueue(MockResponse.Builder().code(200).body("""{"version":"11.0.0+gitea-1.22.0"}""").build())
        val r = repo.addForgejo("codeberg.org") as AddSource.Added
        assertEquals("Codeberg", r.source.name)
        assertEquals("/api/v1/version", server.takeRequest().url.encodedPath)
    }

    @Test fun `F-Droid is added with its well-known key pinned`() = runTest {
        build(backgroundScope)
        server.enqueue(jar("fdroid-org-entry.jar"))
        val r = repo.addKnown(KnownSource.FDROID) as AddSource.Added
        assertEquals(SourceKind.FDROID, r.source.kind)
        assertEquals("https://f-droid.org/repo", r.source.baseUrl)
        assertEquals(fdroidKey.hex, r.source.repoKey)
        assertEquals("/repo/entry.jar", server.takeRequest().url.encodedPath)
    }

    @Test fun `a repository signed by another key than the link names is not added`() = runTest {
        build(backgroundScope)
        server.enqueue(jar("test-repo-entry.jar"))
        val r = repo.addFdroid("https://f-droid.org/repo")
        assertEquals(AddSource.KeyMismatch(fdroidKey, CertDigest.parse("549f225cc31cbe29d1899215096776c3ac1f2f149301dc921c663435e654ac2e")!!), r)
        assertTrue(db.sources().all().isEmpty())
    }

    @Test fun `an unknown repository's key is shown for the user to confirm, then pinned`() = runTest {
        build(backgroundScope)
        server.enqueue(jar("test-repo-entry.jar"))
        val ask = repo.addFdroid("https://repo.example.com/fdroid/repo") as AddSource.ConfirmKey
        assertTrue(db.sources().all().isEmpty())
        server.enqueue(jar("test-repo-entry.jar"))
        val added = repo.addFdroid(ask.address, ask.found) as AddSource.Added
        assertEquals(ask.found.hex, added.source.repoKey)
    }

    @Test fun `a pasted GitHub token is checked, then stored under GitHub's address`() = runTest {
        build(backgroundScope)
        val github = (repo.addGitHub() as AddSource.Added).source
        server.enqueue(MockResponse.Builder().code(200).body("{}").build())
        assertEquals(AddToken.Stored, repo.addPastedToken(github, "  github_pat_11AAAAexample0123456789  "))
        assertEquals("/user", server.takeRequest().url.encodedPath)
        assertEquals("github_pat_11AAAAexample0123456789", vault.tokenFor("https://github.com"))
    }

    @Test fun `text that cannot be a token is refused without a request`() = runTest {
        build(backgroundScope)
        val github = (repo.addGitHub() as AddSource.Added).source
        assertEquals(AddToken.NotAToken, repo.addPastedToken(github, "not a token"))
        assertEquals(0, server.requestCount)
    }

    @Test fun `a refused pasted token is not stored`() = runTest {
        build(backgroundScope)
        val github = (repo.addGitHub() as AddSource.Added).source
        server.enqueue(MockResponse.Builder().code(401).body("{}").build())
        assertEquals(AddToken.Refused, repo.addPastedToken(github, "github_pat_11AAAAexample0123456789"))
        assertNull(vault.tokenFor("https://github.com"))
    }
}
