package dev.delivrous.app

import dev.delivrous.app.data.BuildFilter
import dev.delivrous.app.data.KnownRepo
import dev.delivrous.app.data.MoveState
import dev.delivrous.app.data.ObtainiumImport
import dev.delivrous.app.data.ObtainiumMapping
import dev.delivrous.app.data.ObtainiumMapping.Reason
import dev.delivrous.app.data.Problem
import dev.delivrous.app.data.SignerCheck
import dev.delivrous.app.data.SourceNeed
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.data.Takeover
import dev.delivrous.app.data.TakeoverPorts
import dev.delivrous.core.model.AppRules
import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.core.model.Release
import dev.delivrous.core.model.Signer
import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.AppSummary
import dev.delivrous.sources.api.LatestCheck
import dev.delivrous.sources.api.SourceAdapter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObtainiumImportTest {
    private val export = javaClass.getResource("/obtainium/obtainium-export.json")!!.readText()
    private val apps = ObtainiumImport.parse(export)
    private fun app(id: String) = apps.single { it.packageName == id }
    private fun mapped(id: String, origins: Set<String> = emptySet()) = ObtainiumImport.map(app(id), origins) as ObtainiumMapping.Mapped

    @Test fun `reads every app with a valid package name and its double-encoded settings`() {
        assertEquals(11, apps.size)
        val molly = app("im.molly.app")
        assertEquals("Molly", molly.name)
        assertTrue(molly.includePrereleases)
        assertEquals("FOSS", molly.apkFilter)
        assertNull(app("org.example.notinstalled").installedVersion)
    }

    @Test fun `never reads Obtainium's settings, where its tokens live`() {
        assertFalse(apps.toString().contains("ghp_"))
    }

    @Test fun `accepts the legacy shape and a bare list`() {
        val one = """{"id":"com.beemdevelopment.aegis","url":"https://github.com/beemdevelopment/Aegis","name":"Aegis","additionalSettings":"{}"}"""
        assertEquals(1, ObtainiumImport.parse("""{"apps":[$one]}""").size)
        assertEquals(1, ObtainiumImport.parse("[$one]").size)
    }

    @Test(expected = ObtainiumImport.NotAnExport::class)
    fun `refuses a file that is not an export`() {
        ObtainiumImport.parse("""{"sources":[]}""")
    }

    @Test fun `GitHub, Codeberg and GitLab map straight across`() {
        assertEquals(SourceNeed.GitHub, mapped("com.beemdevelopment.aegis").need)
        assertEquals("https://github.com/beemdevelopment/Aegis", mapped("com.beemdevelopment.aegis").link)
        assertEquals(SourceNeed.Forgejo(SourcesRepository.CODEBERG), mapped("com.machiav3lli.fdroid").need)
        // GitLab's "/-/releases" page is cut back to the project.
        assertEquals("https://gitlab.com/bitfireAT/davx5-ose", mapped("at.bitfire.davdroid").link)
        assertEquals(SourceNeed.GitLab(SourcesRepository.GITLAB), mapped("at.bitfire.davdroid").need)
    }

    @Test fun `F-Droid and IzzyOnDroid map to their repositories with the keys built in`() {
        val fdroid = mapped("de.dennisguse.opentracks")
        assertEquals("https://f-droid.org/packages/de.dennisguse.opentracks", fdroid.link)
        assertEquals(KnownRepo.FDROID, (fdroid.need as SourceNeed.Fdroid).known)
        assertEquals(KnownRepo.IZZY, (mapped("com.aurora.store").need as SourceNeed.Fdroid).known)
    }

    @Test fun `settings become rules`() {
        assertEquals(AppRules(betaBuilds = true), mapped("im.molly.app").rules)
        assertEquals(AppRules(trackOnly = true), mapped("de.dennisguse.opentracks").rules)
        // "Exempt from background updates" and "Skip update notifications": two plain switches.
        assertEquals(AppRules(autoUpdate = false, alerts = false), mapped("com.machiav3lli.fdroid").rules)
    }

    @Test fun `an APK filter picks the build and an inverted one excludes it`() {
        val molly = mapped("im.molly.app").buildFilter!!
        assertTrue(molly.accepts("Molly-FOSS-v7.30.1-1.apk"))
        assertFalse(molly.accepts("Molly-v7.30.1-1.apk"))
        val davx5 = mapped("at.bitfire.davdroid").buildFilter!!
        assertFalse(davx5.accepts("davx5-gplay-release.apk"))
        assertTrue(davx5.accepts("davx5-ose-release.apk"))
        // A filter Kotlin can't compile filters nothing out rather than failing the import.
        assertTrue(BuildFilter("([", invert = false).accepts("anything.apk"))
    }

    @Test fun `APKPure and scraped pages need a source`() {
        assertEquals(Reason.UNSUPPORTED, (ObtainiumImport.map(app("com.example.pure")) as ObtainiumMapping.NeedsSource).reason)
        assertEquals(Reason.UNSUPPORTED, (ObtainiumImport.map(app("org.example.scraped")) as ObtainiumMapping.NeedsSource).reason)
    }

    @Test fun `an unknown repository or self-hosted forge maps once the user added it`() {
        assertEquals(Reason.ADD_SOURCE_FIRST, (ObtainiumImport.map(app("net.example.repoapp")) as ObtainiumMapping.NeedsSource).reason)
        assertEquals(Reason.ADD_SOURCE_FIRST, (ObtainiumImport.map(app("com.example.selfhosted")) as ObtainiumMapping.NeedsSource).reason)
        val repo = mapped("net.example.repoapp", setOf("https://repo.example.net"))
        assertEquals(SourceNeed.Fdroid("https://repo.example.net/fdroid/repo"), repo.need)
        assertEquals("https://repo.example.net/packages/net.example.repoapp", repo.link)
        assertEquals(SourceNeed.Forgejo("https://git.example.com"), mapped("com.example.selfhosted", setOf("https://git.example.com")).need)
    }

    @Test fun `obtainium links`() {
        assertEquals("https://github.com/beemdevelopment/Aegis", ObtainiumImport.addLink("obtainium://add/https%3A%2F%2Fgithub.com%2Fbeemdevelopment%2FAegis"))
        assertNull(ObtainiumImport.addLink("obtainium://add/http%3A%2F%2Fexample.org"))
        val one = """{"id":"com.beemdevelopment.aegis","url":"https://github.com/beemdevelopment/Aegis","name":"Aegis","additionalSettings":"{\"includePrereleases\":true}"}"""
        val parsed = ObtainiumImport.parseLink("obtainium://app/" + java.net.URLEncoder.encode(one, Charsets.UTF_8))!!
        assertTrue(parsed.single().includePrereleases)
    }

    // ---- Checking signers and following ----------------------------------------------------

    private val keyA = CertDigest.parse("aa".repeat(32))!!
    private val keyB = CertDigest.parse("bb".repeat(32))!!

    private class FakeAdapter(override val kind: SourceKind) : SourceAdapter {
        override fun recognise(url: String, sources: List<Source>): AppRef? = null
        override suspend fun summary(ref: AppRef) = AppSummary(ref, ref.path)
        override suspend fun releases(ref: AppRef, includeBeta: Boolean) = emptyList<Release>()
        override suspend fun latest(ref: AppRef, includeBeta: Boolean, etag: String?) = LatestCheck.NoRelease
    }

    private inner class Ports(
        private val installed: Map<String, InstalledPackage>,
        private val signers: Map<String, CertDigest>,
        private val installer: Map<String, String> = emptyMap(),
    ) : TakeoverPorts {
        val sources = mutableListOf<SourceNeed>()
        val adopted = mutableMapOf<String, AppRules>()

        override suspend fun addedOrigins() = emptySet<String>()
        override suspend fun ensure(need: SourceNeed): Boolean = sources.add(need)
        override suspend fun resolve(link: String): Pair<SourceAdapter, AppRef> {
            val kind = if ("github" in link) SourceKind.GITHUB else SourceKind.FDROID
            return FakeAdapter(kind) to AppRef(Source(1, kind, "https://x", "x"), link.substringAfterLast('/'))
        }
        override fun installed(packageName: String) = installed[packageName]
        override suspend fun isFollowed(packageName: String) = packageName in adopted
        override suspend fun check(adapter: SourceAdapter, ref: AppRef, installed: InstalledPackage, filter: BuildFilter?, beta: Boolean): SignerCheck {
            val found = signers[installed.packageName] ?: return SignerCheck.Failed(Problem.NO_RELEASE)
            if (found !in installed.signers) return SignerCheck.Different(listOf(found))
            val release = Release("v1", "1", 0, false, assets = listOf(Asset("app.apk", "https://x/app.apk")))
            return SignerCheck.Same(release, release.assets.single(), null, listOf(Signer(found)))
        }
        override suspend fun adopt(ref: AppRef, name: String, installed: InstalledPackage, check: SignerCheck.Same, rules: AppRules) {
            adopted[installed.packageName] = rules
        }
        override fun installsUpdates(packageName: String) = installer[packageName] == "self"
    }

    private fun on(pkg: String, key: CertDigest) = pkg to InstalledPackage(pkg, "1", 1, setOf(key), "dev.imranr.obtainium")

    @Test fun `apps whose source signs like the installed copy are followed, others held back`() = runTest {
        val ports = Ports(
            installed = mapOf(
                on("com.beemdevelopment.aegis", keyA),
                on("im.molly.app", keyA),
                // A GitHub build on the phone, an F-Droid build in the repository: held back.
                on("de.dennisguse.opentracks", keyA),
                on("com.example.pure", keyA),
            ),
            signers = mapOf("com.beemdevelopment.aegis" to keyA, "im.molly.app" to keyA, "de.dennisguse.opentracks" to keyB),
            installer = mapOf("im.molly.app" to "self"),
        )
        val takeover = Takeover(ports)
        val plan = takeover.plan(apps)
        val states = plan.associate { it.app.packageName to takeover.take(it) }

        assertEquals(MoveState.Ready, states["com.beemdevelopment.aegis"])
        // Delivrous is already its installer: nothing to hand over.
        assertEquals(MoveState.HandedOver, states["im.molly.app"])
        assertEquals(MoveState.DifferentSigner(listOf(keyB)), states["de.dennisguse.opentracks"])
        assertEquals(MoveState.NeedsSource(Reason.UNSUPPORTED), states["com.example.pure"])
        assertEquals(MoveState.NotInstalled("https://github.com/example/not-installed"), states["org.example.notinstalled"])
        // Nothing installed for the rest: listed to add from their link, not followed.
        assertTrue(states["com.aurora.store"] is MoveState.NotInstalled)

        assertEquals(setOf("com.beemdevelopment.aegis", "im.molly.app"), ports.adopted.keys)
        assertEquals(AppRules(betaBuilds = true), ports.adopted["im.molly.app"])
        assertFalse("de.dennisguse.opentracks" in ports.adopted)
    }

    @Test fun `names the sources it will add before importing`() = runTest {
        val takeover = Takeover(Ports(emptyMap(), emptyMap()))
        val needs = takeover.missingSources(takeover.plan(apps))
        assertEquals(
            setOf(
                SourceNeed.GitHub,
                SourceNeed.Fdroid(KnownRepo.FDROID.address),
                SourceNeed.Fdroid(KnownRepo.IZZY.address),
                SourceNeed.Forgejo(SourcesRepository.CODEBERG),
                SourceNeed.GitLab(SourcesRepository.GITLAB),
            ),
            needs.toSet(),
        )
    }
}
