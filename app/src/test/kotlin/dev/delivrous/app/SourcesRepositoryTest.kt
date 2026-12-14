package dev.delivrous.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.delivrous.app.data.HostAllowlist
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.data.SourcesRepository.AddForge
import dev.delivrous.app.data.SourcesRepository.AddToken
import dev.delivrous.auth.GrantLink
import dev.delivrous.auth.TokenCipher
import dev.delivrous.auth.TokenVault
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.engine.work.HostGuard
import dev.delivrous.sources.gneist.GneistAdapter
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
    private val hosts = HostAllowlist()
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
        repo = SourcesRepository(db.sources(), db.apps(), GneistAdapter(client, vault), vault, hosts)
    }

    private fun info(version: String, caps: String) = MockResponse.Builder().code(200)
        .body("""{"site_name":"gneist","origin":"https://git.example.com","version":"$version"$caps}""").build()

    @Test fun `adding a forge reads its info through the host guard`() = runTest {
        build(backgroundScope)
        server.enqueue(info("0.3.0", ""","capabilities":["public_releases","releases_read"]"""))
        val r = repo.addGneist("git.example.com")
        assertTrue(r is AddForge.Added)
        assertEquals("https://git.example.com", db.sources().all().single().baseUrl)
    }

    @Test fun `a forge without the public API is not added`() = runTest {
        build(backgroundScope)
        server.enqueue(info("0.2.1", ""))
        assertEquals(AddForge.NeedsNewerGneist("0.2.1"), repo.addGneist("https://git.example.com"))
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
}
