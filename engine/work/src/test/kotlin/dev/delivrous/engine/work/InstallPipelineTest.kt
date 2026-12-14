package dev.delivrous.engine.work

import androidx.test.core.app.ApplicationProvider
import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.DeviceProfile
import dev.delivrous.core.model.Pin
import dev.delivrous.core.model.Sha256
import dev.delivrous.engine.install.Installer
import dev.delivrous.engine.verify.Digests
import dev.delivrous.engine.verify.Refusal
import dev.delivrous.engine.verify.testing.TestApks
import dev.delivrous.engine.verify.testing.TestKey
import dev.delivrous.engine.verify.testing.TestKeys
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
class InstallPipelineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val device = DeviceProfile(listOf(Abi.ARM64_V8A), 420, 36, listOf("en-US"))
    private val larry = TestKeys.named("Larry Dewey")
    private lateinit var pipeline: InstallPipeline

    @Before fun start() {
        server.start()
        val client = OkHttpClient.Builder().addNetworkInterceptor(HostGuard { setOf(server.hostName.lowercase()) }).build()
        pipeline = InstallPipeline(Downloader(client), Installer(ApplicationProvider.getApplicationContext()), tmp.newFolder("work")) { device }
    }

    @After fun stop() = server.close()

    private fun digest(key: TestKey) = CertDigest.of(MessageDigest.getInstance("SHA-256").digest(key.certificate.encoded))

    private fun serve(file: File): Asset {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(file.readBytes())).build())
        return Asset(file.name, server.url("/r/wren/releases/v0.5.0/files/${file.name}").toString(), file.length(), Digests.sha256(file))
    }

    @Test fun `a release without a digest is never downloaded`() = runTest {
        val r = pipeline.prepare(Asset("wren.apk", server.url("/wren.apk").toString(), sha256 = null))
        assertEquals(Prepare.Stopped(Stop.NoDigest), r)
        assertEquals(0, server.requestCount)
    }

    @Test fun `a file that differs from the release stops before anything is read`() = runTest {
        val apk = TestApks.apk(tmp.newFolder(), "wren.apk")
        val wrong = Sha256.parse("0".repeat(64))!!
        val asset = serve(apk).copy(sha256 = wrong)
        val r = pipeline.prepare(asset) as Prepare.Stopped
        assertTrue(r.stop is Stop.DigestMismatch)
    }

    @Test fun `a checked download shows its package and signer`() = runTest {
        val apk = TestApks.apk(tmp.newFolder(), "wren-0.5.0-arm64-v8a.apk", versionCode = 5)
        val r = pipeline.prepare(serve(apk)) as Prepare.Ready
        assertEquals("org.example.wren", r.pkg.packageName)
        assertEquals(5L, r.pkg.versionCode)
        assertEquals(digest(larry), r.pkg.signers.single().digest)
        assertEquals("Larry Dewey", r.pkg.signers.single().commonName)
    }

    @Test fun `a build signed by someone other than the index states is refused`() = runTest {
        val apk = TestApks.apk(tmp.newFolder(), "wren.apk", key = TestKeys.named("Someone Else"))
        val asset = serve(apk).let { it.copy(hints = it.hints.copy(signer = digest(larry))) }
        val r = pipeline.prepare(asset) as Prepare.Stopped
        assertEquals(digest(larry), (r.stop as Stop.NotStatedSigner).stated)
    }

    @Test fun `a build signed as the index states is ready`() = runTest {
        val apk = TestApks.apk(tmp.newFolder(), "wren.apk")
        val asset = serve(apk).let { it.copy(hints = it.hints.copy(signer = digest(larry))) }
        assertTrue(pipeline.prepare(asset) is Prepare.Ready)
    }

    @Test fun `a signer other than the pin is refused before Android sees it`() = runTest {
        val apk = TestApks.apk(tmp.newFolder(), "wren.apk", key = TestKeys.named("Someone Else"))
        val ready = pipeline.prepare(serve(apk)) as Prepare.Ready
        val steps = pipeline.install(ready.pkg, Pin("org.example.wren", setOf(digest(larry)), 0L), installed = null).toList()
        assertEquals(InstallStep.CheckingSigner, steps.first())
        val stop = (steps.last() as InstallStep.Stopped).stop as Stop.Refused
        assertTrue(stop.refusal is Refusal.SignerMismatch)
        assertTrue(steps.none { it is InstallStep.Verified || it is InstallStep.Android })
    }

    @Test fun `a split archive with one foreign split is refused`() = runTest {
        val dir = tmp.newFolder()
        val base = TestApks.apk(dir, "base.apk")
        val abi = TestApks.apk(dir, "split_config.arm64_v8a.apk", split = "config.arm64_v8a", nativeAbis = listOf("arm64-v8a"), key = TestKeys.named("Someone Else"))
        val archive = TestApks.archive(File(dir, "wren-0.5.0.apks"), listOf(base, abi))
        val ready = pipeline.prepare(serve(archive)) as Prepare.Ready
        val steps = pipeline.install(ready.pkg, Pin("org.example.wren", setOf(digest(larry)), 0L), installed = null).toList()
        val stop = (steps.last() as InstallStep.Stopped).stop as Stop.Refused
        assertTrue(stop.refusal is Refusal.SplitSignerMismatch)
    }
}
