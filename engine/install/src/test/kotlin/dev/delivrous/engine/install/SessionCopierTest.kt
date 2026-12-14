package dev.delivrous.engine.install

import dev.delivrous.core.model.Pin
import dev.delivrous.engine.verify.ApkInspector
import dev.delivrous.engine.verify.ArchiveOpen
import dev.delivrous.engine.verify.DigestCheck
import dev.delivrous.engine.verify.Digests
import dev.delivrous.engine.verify.Inspection
import dev.delivrous.engine.verify.PackageArchive
import dev.delivrous.engine.verify.VerifiedPackage
import dev.delivrous.engine.verify.Verdict
import dev.delivrous.engine.verify.Verifier
import dev.delivrous.engine.verify.testing.TestApks
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

class SessionCopierTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeSink : SessionSink {
        val written = linkedMapOf<String, ByteArrayOutputStream>()
        override fun openWrite(name: String, sizeBytes: Long): OutputStream = ByteArrayOutputStream().also { written[name] = it }
        override fun fsync(stream: OutputStream) = Unit
    }

    private fun verified(vararg splits: String): Pair<VerifiedPackage, List<File>> {
        val dir = tmp.newFolder()
        val files = listOf(TestApks.apk(dir, "base.apk")) + splits.map { TestApks.apk(dir, "$it.apk", split = it) }
        val download = if (splits.isEmpty()) files.single() else TestApks.archive(File(tmp.root, "app.apks"), files)
        val proof = (Digests.check(download, Digests.sha256(download)) as DigestCheck.Match).proof
        val open = PackageArchive.open(proof, splits.isNotEmpty(), tmp.newFolder()) as ArchiveOpen.Ok
        val apks = (ApkInspector.inspect(open.apks) as Inspection.Ok).apks
        val signer = apks.first().signers.single().digest
        val pkg = (Verifier.verify(proof, apks, Pin("org.example.wren", setOf(signer), 0), null) as Verdict.Verified).pkg
        return pkg to open.apks.files
    }

    @Test fun writesBaseAndSplitsIntoOneSession() {
        val (pkg, files) = verified("config.en", "config.xxhdpi")
        val sink = FakeSink()
        var lastProgress = 0L to 0L
        SessionCopier.copy(pkg, sink) { done, total -> lastProgress = done to total }
        assertEquals(listOf("base.apk", "split_1.apk", "split_2.apk"), sink.written.keys.toList())
        assertArrayEquals(pkg.files[0].file.readBytes(), sink.written.getValue("base.apk").toByteArray())
        val total = files.sumOf { it.length() }
        assertEquals(total to total, lastProgress)
    }

    @Test fun stopsWhenAFileChangesAfterVerification() {
        val (pkg, _) = verified()
        // Someone swaps the bytes between the check and the install.
        pkg.files.single().file.appendBytes(byteArrayOf(1, 2, 3))
        try {
            SessionCopier.copy(pkg, FakeSink())
            fail("a changed file must not be installed")
        } catch (e: TamperedFileException) {
            assertEquals(pkg.files.single().sha256, e.expected)
        }
    }
}
