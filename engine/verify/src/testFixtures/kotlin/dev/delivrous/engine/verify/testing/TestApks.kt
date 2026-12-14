package dev.delivrous.engine.verify.testing

import com.android.apksig.ApkSigner
import com.android.apksig.KeyConfig
import com.android.apksig.SigningCertificateLineage
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builds real, signed APKs and split archives for tests. */
object TestApks {
    fun apk(
        dir: File,
        fileName: String,
        packageName: String = "org.example.wren",
        versionCode: Int = 5,
        key: TestKey = TestKeys.named("Larry Dewey"),
        minSdk: Int = 31,
        split: String? = null,
        configForSplit: String? = null,
        isFeatureSplit: Boolean = false,
        nativeAbis: List<String> = emptyList(),
        rotatedFrom: TestKey? = null,
    ): File {
        dir.mkdirs()
        val unsigned = File(dir, "$fileName.unsigned")
        ZipOutputStream(unsigned.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(BinaryManifest.write(packageName, versionCode, minSdk = minSdk, split = split, configForSplit = configForSplit, isFeatureSplit = isFeatureSplit))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write("dex\n035\u0000".toByteArray())
            zip.closeEntry()
            for (abi in nativeAbis) {
                zip.putNextEntry(ZipEntry("lib/$abi/libnative.so"))
                zip.write(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
                zip.closeEntry()
            }
        }
        val out = File(dir, fileName)
        val signerConfig = { k: TestKey -> ApkSigner.SignerConfig.Builder(k.name, KeyConfig.Jca(k.privateKey), listOf(k.certificate)).build() }
        val builder = if (rotatedFrom == null) {
            ApkSigner.Builder(listOf(signerConfig(key)))
        } else {
            val lineage = SigningCertificateLineage.Builder(
                SigningCertificateLineage.SignerConfig.Builder(KeyConfig.Jca(rotatedFrom.privateKey), rotatedFrom.certificate).build(),
                SigningCertificateLineage.SignerConfig.Builder(KeyConfig.Jca(key.privateKey), key.certificate).build(),
            ).build()
            ApkSigner.Builder(listOf(signerConfig(rotatedFrom), signerConfig(key))).setSigningCertificateLineage(lineage)
        }
        builder.setInputApk(unsigned).setOutputApk(out).setMinSdkVersion(minSdk)
            .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .build().sign()
        unsigned.delete()
        return out
    }

    /** Zips [apks] into an archive, optionally under a folder as bundletool does with `splits/`. */
    fun archive(target: File, apks: List<File>, folder: String = "", extra: Map<String, ByteArray> = emptyMap()): File {
        ZipOutputStream(target.outputStream()).use { zip ->
            for (apk in apks) {
                zip.putNextEntry(ZipEntry(folder + apk.name))
                apk.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            for ((name, bytes) in extra) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return target
    }
}
