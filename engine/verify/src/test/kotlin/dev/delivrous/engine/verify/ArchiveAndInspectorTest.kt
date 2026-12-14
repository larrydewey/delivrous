package dev.delivrous.engine.verify

import dev.delivrous.core.model.Abi
import dev.delivrous.engine.verify.testing.TestApks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ArchiveAndInspectorTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun checked(file: File) = (Digests.check(file, Digests.sha256(file)) as DigestCheck.Match).proof

    @Test fun readsManifestFacts() {
        val apk = TestApks.apk(tmp.root, "maps.apk", versionCode = 42, minSdk = 33, split = "maps", isFeatureSplit = true, nativeAbis = listOf("arm64-v8a", "x86_64"))
        val info = ApkInspector.readInfo(apk)
        assertEquals("org.example.wren", info.packageName)
        assertEquals(42L, info.versionCode)
        assertEquals(33, info.minSdk)
        assertEquals("maps", info.splitName)
        assertTrue(info.isFeatureSplit)
        assertEquals(setOf(Abi.ARM64_V8A, Abi.X86_64), info.nativeAbis)
    }

    @Test fun readsConfigSplitOwner() {
        val apk = TestApks.apk(tmp.root, "c.apk", split = "config.xxhdpi", configForSplit = "maps")
        assertEquals("maps", ApkInspector.readInfo(apk).configForSplit)
    }

    @Test fun extractsApkmAndXapkButSkipsStandalones() {
        val dir = tmp.newFolder("in")
        val base = TestApks.apk(dir, "base.apk")
        val en = TestApks.apk(dir, "split_config.en.apk", split = "config.en")
        val apkm = TestApks.archive(File(tmp.root, "app.apkm"), listOf(base, en), extra = mapOf("info.json" to "{}".toByteArray(), "standalones/standalone.apk" to byteArrayOf(0)))
        val open = PackageArchive.open(checked(apkm), isArchive = true, tmp.newFolder("out")) as ArchiveOpen.Ok
        assertEquals(setOf("base.apk", "split_config.en.apk"), open.apks.files.map { it.name }.toSet())
    }

    @Test fun keepsExtractedFilesInsideTheWorkFolder() {
        val dir = tmp.newFolder("in")
        val base = TestApks.apk(dir, "base.apk")
        val evil = TestApks.archive(File(tmp.root, "evil.apks"), listOf(base), folder = "../../")
        val out = tmp.newFolder("out")
        val open = PackageArchive.open(checked(evil), isArchive = true, out) as ArchiveOpen.Ok
        assertTrue(open.apks.files.all { it.parentFile.canonicalPath == out.canonicalPath })
    }

    @Test fun refusesObbGamesAndNonArchives() {
        val dir = tmp.newFolder("in")
        val base = TestApks.apk(dir, "base.apk")
        val xapk = TestApks.archive(File(tmp.root, "game.xapk"), listOf(base), extra = mapOf("Android/obb/org.example/main.1.obb" to byteArrayOf(0)))
        assertEquals(ArchiveOpen.Failed(ArchiveError.NeedsObbFiles), PackageArchive.open(checked(xapk), true, tmp.newFolder()))
        val junk = File(tmp.root, "junk.apks").apply { writeText("not a zip") }
        assertEquals(ArchiveOpen.Failed(ArchiveError.NotAZip), PackageArchive.open(checked(junk), true, tmp.newFolder()))
    }

    @Test fun refusesAnUnsignedApk() {
        val dir = tmp.newFolder("in")
        val signed = TestApks.apk(dir, "base.apk")
        // Strip the signature by rewriting the zip without its signing block.
        val unsigned = File(tmp.root, "unsigned.apk")
        java.util.zip.ZipFile(signed).use { zin ->
            java.util.zip.ZipOutputStream(unsigned.outputStream()).use { zout ->
                for (e in zin.entries()) {
                    zout.putNextEntry(java.util.zip.ZipEntry(e.name))
                    zin.getInputStream(e).use { it.copyTo(zout) }
                    zout.closeEntry()
                }
            }
        }
        val open = PackageArchive.open(checked(unsigned), false, tmp.newFolder()) as ArchiveOpen.Ok
        assertEquals(Inspection.BadSignature("unsigned.apk"), ApkInspector.inspect(open.apks))
    }

    @Test fun commonNameParsingHandlesEscapes() {
        assertEquals(listOf("CN" to "Dewey, Larry", "O" to "Delivrous"), ApkInspector.rdns("CN=Dewey\\, Larry,O=Delivrous"))
    }
}
