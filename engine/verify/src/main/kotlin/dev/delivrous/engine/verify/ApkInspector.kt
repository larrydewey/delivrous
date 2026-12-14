package dev.delivrous.engine.verify

import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkUtils
import com.android.apksig.internal.apk.AndroidBinXmlParser
import com.android.apksig.util.DataSources
import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.ApkInfo
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.Sha256
import dev.delivrous.core.model.Signer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

/**
 * One APK that came from a checked download, with what its manifest says and
 * who signed it. Only [ApkInspector] makes one.
 */
class InspectedApk internal constructor(
    val file: File,
    val info: ApkInfo,
    /** The current signing certificates. */
    val signers: List<Signer>,
    /** Every certificate in the APK's proof of key rotation, oldest first; empty without rotation. */
    val lineage: List<CertDigest>,
    /** The file's own digest, taken here so the installer can tell if it changed later. */
    val sha256: Sha256,
    internal val origin: DigestMatch,
)

sealed interface Inspection {
    data class Ok(val apks: List<InspectedApk>) : Inspection

    /** A file is not a readable APK. */
    data class Unreadable(val fileName: String) : Inspection

    /** A file's signature does not verify, so its signer cannot be trusted. */
    data class BadSignature(val fileName: String) : Inspection
}

/** Reads manifests and verifies signatures with apksig. */
object ApkInspector {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val ATTR_IS_FEATURE_SPLIT = 0x0101055b

    fun inspect(checked: CheckedApks): Inspection {
        val out = mutableListOf<InspectedApk>()
        for (file in checked.files) {
            val info = try {
                readInfo(file)
            } catch (_: Exception) {
                return Inspection.Unreadable(file.name)
            }
            val result = try {
                ApkVerifier.Builder(file).build().verify()
            } catch (_: Exception) {
                return Inspection.BadSignature(file.name)
            }
            if (!result.isVerified || result.signerCertificates.isEmpty()) return Inspection.BadSignature(file.name)
            val signers = result.signerCertificates.map { Signer(digestOf(it), commonName(it)) }
            val lineage = result.signingCertificateLineage?.certificatesInLineage?.map(::digestOf).orEmpty()
            out += InspectedApk(file, info, signers, lineage, Digests.sha256(file), checked.origin)
        }
        return Inspection.Ok(out)
    }

    internal fun readInfo(file: File): ApkInfo {
        val manifest: ByteBuffer = RandomAccessFile(file, "r").use { raf ->
            ApkUtils.getAndroidManifest(DataSources.asDataSource(raf))
        }
        val packageName = ApkUtils.getPackageNameFromBinaryAndroidManifest(manifest.duplicate())
        val versionCode = ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(manifest.duplicate())
        val minSdk = ApkUtils.getMinSdkVersionFromBinaryAndroidManifest(manifest.duplicate())
        var split: String? = null
        var configFor: String? = null
        var feature = false
        val parser = AndroidBinXmlParser(manifest.duplicate())
        loop@ while (true) {
            when (parser.next()) {
                AndroidBinXmlParser.EVENT_END_DOCUMENT -> break@loop
                AndroidBinXmlParser.EVENT_START_ELEMENT -> if (parser.depth == 1 && parser.name == "manifest") {
                    for (i in 0 until parser.attributeCount) {
                        val ns = parser.getAttributeNamespace(i)
                        val name = parser.getAttributeName(i)
                        when {
                            ns.isEmpty() && name == "split" -> split = parser.getAttributeStringValue(i)
                            ns.isEmpty() && name == "configForSplit" -> configFor = parser.getAttributeStringValue(i)
                            (ns == ANDROID_NS && name == "isFeatureSplit") ||
                                parser.getAttributeNameResourceId(i) == ATTR_IS_FEATURE_SPLIT ->
                                feature = parser.getAttributeBooleanValue(i)
                        }
                    }
                    break@loop
                }
            }
        }
        val abis = ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .mapNotNull { e -> e.name.takeIf { it.startsWith("lib/") && it.endsWith(".so") } }
                .mapNotNull { Abi.fromId(it.split('/')[1]) }
                .toSet()
        }
        return ApkInfo(file.name, packageName, versionCode, minSdk, split?.ifEmpty { null }, configFor?.ifEmpty { null }, feature, abis)
    }

    internal fun digestOf(cert: X509Certificate): CertDigest =
        CertDigest.of(MessageDigest.getInstance("SHA-256").digest(cert.encoded))

    /** The CN of the certificate's subject, without javax.naming (absent on Android). */
    internal fun commonName(cert: X509Certificate): String? =
        rdns(cert.subjectX500Principal.name).firstOrNull { it.first.equals("CN", ignoreCase = true) }?.second

    /** Splits an RFC 2253 name into (type, value) pairs, honouring backslash escapes. */
    internal fun rdns(name: String): List<Pair<String, String>> {
        val parts = mutableListOf<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < name.length) {
            val c = name[i]
            when {
                c == '\\' && i + 1 < name.length -> { cur.append(name[i + 1]); i++ }
                c == ',' || c == '+' -> { parts += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
            i++
        }
        parts += cur.toString()
        return parts.mapNotNull { p ->
            val eq = p.indexOf('=')
            if (eq <= 0) null else p.substring(0, eq).trim() to p.substring(eq + 1).trim()
        }
    }
}
