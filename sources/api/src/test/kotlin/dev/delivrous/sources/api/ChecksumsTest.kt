package dev.delivrous.sources.api

import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.Release
import dev.delivrous.core.model.Sha256
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChecksumsTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    @Test fun `reads sha256sum, BSD and bare formats`() {
        assertEquals(mapOf("app.apk" to Sha256.parse(a)), Checksums.parse("$a  app.apk\n"))
        assertEquals(mapOf("app.apk" to Sha256.parse(a)), Checksums.parse("$a *out/app.apk"))
        assertEquals(mapOf("app.apk" to Sha256.parse(b)), Checksums.parse("SHA256 (app.apk) = $b"))
        assertEquals(mapOf("" to Sha256.parse(a)), Checksums.parse("${a.uppercase()}\n"))
        assertEquals(emptyMap<String, Sha256>(), Checksums.parse("not a checksum file"))
    }

    @Test fun `a name listed twice with different digests is used for neither`() {
        assertEquals(emptyMap<String, Sha256>(), Checksums.parse("$a  app.apk\n$b  app.apk\n"))
    }

    @Test fun `tells checksum files from apps`() {
        assertTrue(Checksums.isChecksumFile("app.apk.sha256"))
        assertTrue(Checksums.isChecksumFile("SHA256SUMS"))
        assertTrue(Checksums.isChecksumFile("checksums.txt"))
        assertFalse(Checksums.isChecksumFile("app.apk"))
        assertFalse(Checksums.isChecksumFile("app.apk.asc"))
    }

    private fun asset(name: String, sha: Sha256? = null) = Asset(name, "https://example.org/$name", sha256 = sha)

    @Test fun `fills from a per-file checksum, then from the release file`() = runTest {
        val r = Release(
            "v1", "1", 0, false,
            assets = listOf(asset("one.apk"), asset("one.apk.sha256"), asset("two.apk"), asset("SHA256SUMS"), asset("three.apk")),
        )
        val files = mapOf("one.apk.sha256" to a, "SHA256SUMS" to "$b  two.apk\n$a  other.apk\n")
        val fetched = mutableListOf<String>()
        val out = Checksums.fill(r) { fetched += it.name; files[it.name] }
        assertEquals(a, out.assets.first { it.name == "one.apk" }.sha256?.hex)
        assertEquals(b, out.assets.first { it.name == "two.apk" }.sha256?.hex)
        // three.apk is listed nowhere: it stays without a digest and cannot be installed.
        assertNull(out.assets.first { it.name == "three.apk" }.sha256)
        // Each checksum file is read once.
        assertEquals(fetched.distinct(), fetched)
    }

    @Test fun `a per-file checksum naming another file is not used`() = runTest {
        val r = Release("v1", "1", 0, false, assets = listOf(asset("one.apk"), asset("one.apk.sha256")))
        val out = Checksums.fill(r) { "$a  something-else.apk" }
        assertNull(out.assets.first().sha256)
    }

    @Test fun `a published digest is never replaced`() = runTest {
        val r = Release("v1", "1", 0, false, assets = listOf(asset("one.apk", Sha256.parse(b)), asset("one.apk.sha256")))
        var asked = false
        val out = Checksums.fill(r) { asked = true; a }
        assertEquals(b, out.assets.first().sha256?.hex)
        assertFalse(asked)
    }

    @Test fun `beta wording in tags`() {
        assertTrue(SourceHttp.tagLooksBeta("v1.2.0-beta.1"))
        assertTrue(SourceHttp.tagLooksBeta("2.0-rc2"))
        assertFalse(SourceHttp.tagLooksBeta("v1.2.0"))
        assertFalse(SourceHttp.tagLooksBeta("devtools-1.0"))
    }
}
