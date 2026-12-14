package dev.delivrous.engine.verify

import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.core.model.Pin
import dev.delivrous.core.model.Sha256
import dev.delivrous.engine.verify.testing.TestApks
import dev.delivrous.engine.verify.testing.TestKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VerifierTest {
    @get:Rule val tmp = TemporaryFolder()

    private val larry = TestKeys.named("Larry Dewey")
    private val stranger = TestKeys.named("Someone Else")
    private val larryDigest = ApkInspector.digestOf(larry.certificate)
    private val pkg = "org.example.wren"
    private val pin = Pin(pkg, setOf(larryDigest), 0, "Larry Dewey")

    private fun checked(file: File): DigestMatch =
        (Digests.check(file, Digests.sha256(file)) as DigestCheck.Match).proof

    private fun inspect(proof: DigestMatch, isArchive: Boolean = false): List<InspectedApk> {
        val open = PackageArchive.open(proof, isArchive, tmp.newFolder()) as ArchiveOpen.Ok
        return (ApkInspector.inspect(open.apks) as Inspection.Ok).apks
    }

    private fun installed(code: Long, signer: CertDigest = larryDigest) =
        InstalledPackage(pkg, "0.$code", code, setOf(signer))

    @Test fun refusesAWrongSha256() {
        val apk = TestApks.apk(tmp.root, "wren.apk")
        val published = Sha256.parse("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")!!
        val check = Digests.check(apk, published)
        assertTrue(check is DigestCheck.Mismatch)
        assertEquals(published, (check as DigestCheck.Mismatch).expected)
        assertEquals(Digests.sha256(apk), check.actual)
    }

    @Test fun acceptsTheMatchingDigestInEitherCase() {
        val apk = TestApks.apk(tmp.root, "wren.apk")
        val upper = Sha256.parse(Digests.sha256(apk).hex.uppercase())!!
        assertTrue(Digests.check(apk, upper) is DigestCheck.Match)
        assertTrue(Digests.check(apk, Sha256.parse("sha256:" + upper.hex)!!) is DigestCheck.Match)
    }

    @Test fun verifiesAPinnedSignerAndReadsItsName() {
        val proof = checked(TestApks.apk(tmp.root, "wren.apk", versionCode = 6))
        val verdict = Verifier.verify(proof, inspect(proof), pin, installed(5)) as Verdict.Verified
        assertEquals(pkg, verdict.pkg.packageName)
        assertEquals(6, verdict.pkg.versionCode)
        assertEquals("Larry Dewey", verdict.pkg.signers.single().commonName)
        assertEquals(proof.sha256, verdict.pkg.downloadSha256)
        assertNull(verdict.pkg.rotatedPin)
    }

    @Test fun refusesAWrongSigner() {
        val proof = checked(TestApks.apk(tmp.root, "wren.apk", versionCode = 6, key = stranger))
        val verdict = Verifier.verify(proof, inspect(proof), pin, installed(5))
        val reason = (verdict as Verdict.Refused).reason as Refusal.SignerMismatch
        assertEquals(setOf(larryDigest), reason.pinned)
        assertEquals("Someone Else", reason.found.single().commonName)
    }

    @Test fun refusesASignerThatDiffersFromTheInstalledCopy() {
        // Even with a matching pin, Android would refuse; say so first.
        val proof = checked(TestApks.apk(tmp.root, "wren.apk", versionCode = 6))
        val other = ApkInspector.digestOf(stranger.certificate)
        val verdict = Verifier.verify(proof, inspect(proof), pin, installed(5, signer = other))
        assertTrue((verdict as Verdict.Refused).reason is Refusal.SignerMismatch)
    }

    @Test fun refusesASplitWithADifferentSigner() {
        val dir = tmp.newFolder("splits")
        val base = TestApks.apk(dir, "base.apk", versionCode = 6)
        val abi = TestApks.apk(dir, "config.arm64_v8a.apk", versionCode = 6, split = "config.arm64_v8a", nativeAbis = listOf("arm64-v8a"))
        val evil = TestApks.apk(dir, "config.en.apk", versionCode = 6, split = "config.en", key = stranger)
        val proof = checked(TestApks.archive(File(tmp.root, "wren.apks"), listOf(base, abi, evil), folder = "splits/"))
        val verdict = Verifier.verify(proof, inspect(proof, isArchive = true), pin, installed(5))
        val reason = (verdict as Verdict.Refused).reason as Refusal.SplitSignerMismatch
        assertEquals("config.en", reason.split)
    }

    @Test fun verifiesEverySplitOfAGoodArchive() {
        val dir = tmp.newFolder("splits")
        val apks = listOf(
            TestApks.apk(dir, "base.apk", versionCode = 6),
            TestApks.apk(dir, "config.arm64_v8a.apk", versionCode = 6, split = "config.arm64_v8a", nativeAbis = listOf("arm64-v8a")),
            TestApks.apk(dir, "config.xxhdpi.apk", versionCode = 6, split = "config.xxhdpi"),
        )
        val proof = checked(TestApks.archive(File(tmp.root, "wren.apks"), apks, folder = "splits/", extra = mapOf("toc.pb" to byteArrayOf(1, 2))))
        val verdict = Verifier.verify(proof, inspect(proof, isArchive = true), pin, installed(5)) as Verdict.Verified
        assertEquals(listOf(null, "config.arm64_v8a", "config.xxhdpi"), verdict.pkg.files.map { it.splitName })
    }

    @Test fun refusesADowngradeWithoutAnExplicitChoice() {
        val proof = checked(TestApks.apk(tmp.root, "wren.apk", versionCode = 4))
        val refused = Verifier.verify(proof, inspect(proof), pin, installed(5)) as Verdict.Refused
        assertEquals(Refusal.Downgrade(5, 4), refused.reason)
        // Consent for another version does not count.
        val wrong = Verifier.verify(proof, inspect(proof), pin, installed(5), DowngradeConsent.explicit(pkg, 3))
        assertTrue(wrong is Verdict.Refused)
        val ok = Verifier.verify(proof, inspect(proof), pin, installed(5), DowngradeConsent.explicit(pkg, 4))
        assertTrue(ok is Verdict.Verified)
    }

    @Test fun allowsReinstallingTheSameVersion() {
        // The Obtainium hand-over reinstalls the current version.
        val proof = checked(TestApks.apk(tmp.root, "wren.apk", versionCode = 5))
        assertTrue(Verifier.verify(proof, inspect(proof), pin, installed(5)) is Verdict.Verified)
    }

    @Test fun refusesAnotherApp() {
        val proof = checked(TestApks.apk(tmp.root, "evil.apk", packageName = "org.example.evil"))
        val verdict = Verifier.verify(proof, inspect(proof), pin, null) as Verdict.Refused
        assertEquals(Refusal.WrongPackage(pkg, "org.example.evil"), verdict.reason)
    }

    @Test fun refusesApksFromAnotherDownload() {
        val a = checked(TestApks.apk(tmp.newFolder(), "a.apk"))
        val b = checked(TestApks.apk(tmp.newFolder(), "b.apk"))
        val verdict = Verifier.verify(a, inspect(b), pin, null) as Verdict.Refused
        assertEquals(Refusal.NotFromThisDownload, verdict.reason)
    }

    @Test fun refusesSplitsOfDifferentVersions() {
        val dir = tmp.newFolder("splits")
        val apks = listOf(
            TestApks.apk(dir, "base.apk", versionCode = 6),
            TestApks.apk(dir, "config.en.apk", versionCode = 5, split = "config.en"),
        )
        val proof = checked(TestApks.archive(File(tmp.root, "wren.xapk"), apks))
        val verdict = Verifier.verify(proof, inspect(proof, isArchive = true), pin, null) as Verdict.Refused
        assertEquals(Refusal.MixedSplits, verdict.reason)
    }

    @Test fun acceptsAKeyRotationProvenByThePinnedKey() {
        val newKey = TestKeys.named("Larry Dewey 2027")
        val proof = checked(TestApks.apk(tmp.root, "wren.apk", versionCode = 6, key = newKey, rotatedFrom = larry, minSdk = 33))
        val verdict = Verifier.verify(proof, inspect(proof), pin, installed(5)) as Verdict.Verified
        val rotated = verdict.pkg.rotatedPin
        assertNotNull(rotated)
        assertEquals(setOf(ApkInspector.digestOf(newKey.certificate)), rotated!!.signers)
    }
}
