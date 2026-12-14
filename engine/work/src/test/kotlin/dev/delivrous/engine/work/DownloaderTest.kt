package dev.delivrous.engine.work

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val bytes = ByteArray(200_000) { (it % 251).toByte() }

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun client(allowed: Set<String> = setOf(server.hostName.lowercase())) =
        OkHttpClient.Builder().addNetworkInterceptor(HostGuard { allowed }).build()

    @Test fun downloadsAWholeFile() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(bytes)).build())
        val target = File(tmp.root, "app.apk")
        val r = Downloader(client()).download(server.url("/f.apk").toString(), target, bytes.size.toLong())
        assertEquals(DownloadResult.Done(target), r)
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun resumesAfterADroppedConnection() = runTest {
        val target = File(tmp.root, "app.apk")
        File(target.path + ".part").writeBytes(bytes.copyOfRange(0, 50_000))
        File(target.path + ".part.etag").writeText("\"v1\"")
        server.enqueue(
            MockResponse.Builder().code(206).addHeader("ETag", "\"v1\"")
                .body(Buffer().write(bytes.copyOfRange(50_000, bytes.size))).build(),
        )
        val r = Downloader(client()).download(server.url("/f.apk").toString(), target, bytes.size.toLong())
        assertEquals(DownloadResult.Done(target), r)
        assertArrayEquals(bytes, target.readBytes())
        val sent = server.takeRequest()
        assertEquals("bytes=50000-", sent.headers["Range"])
        assertEquals("\"v1\"", sent.headers["If-Range"])
    }

    @Test fun startsOverWhenTheServerIgnoresTheRange() = runTest {
        val target = File(tmp.root, "app.apk")
        File(target.path + ".part").writeBytes(ByteArray(10) { 9 })
        File(target.path + ".part.etag").writeText("\"old\"")
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(bytes)).build())
        Downloader(client()).download(server.url("/f.apk").toString(), target, bytes.size.toLong())
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun refusesFilesLargerThanTheRelease() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(bytes)).build())
        val r = Downloader(client()).download(server.url("/f.apk").toString(), File(tmp.root, "a.apk"), 1_000)
        assertEquals(DownloadResult.TooLarge, r)
    }

    @Test fun refusesHostsTheUserNeverAdded() = runTest {
        val r = Downloader(client(allowed = setOf("git.example.com"))).download(server.url("/f.apk").toString(), File(tmp.root, "a.apk"))
        assertEquals(DownloadResult.HostNotAllowed, r)
        assertEquals(0, server.requestCount)
    }

    @Test fun reportsHttpErrors() = runTest {
        server.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(DownloadResult.HttpError(404), Downloader(client()).download(server.url("/f.apk").toString(), File(tmp.root, "a.apk")))
    }
}
