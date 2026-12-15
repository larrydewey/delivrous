package dev.delivrous.sources.fdroid

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

// ---- entry.json, inside the signed entry.jar --------------------------------------------

@Serializable
internal data class EntryDto(val timestamp: Long, val version: Long = 0, val index: EntryFileDto)

@Serializable
internal data class EntryFileDto(val name: String, val sha256: String, val size: Long? = null)

// ---- index-v2.json, read as a stream with only the fields Delivrous uses ------------------

@Serializable
internal data class IndexDto(
    val repo: IndexRepoDto = IndexRepoDto(),
    @Serializable(with = CompactPackages::class) val packages: Map<String, IndexPackage> = emptyMap(),
)

@Serializable
internal data class IndexRepoDto(val name: Map<String, String> = emptyMap(), val timestamp: Long = 0)

@Serializable
internal data class PackageDto(val metadata: MetadataDto = MetadataDto(), val versions: Map<String, VersionDto> = emptyMap())

@Serializable
internal data class MetadataDto(val name: Map<String, String>? = null, val summary: Map<String, String>? = null)

@Serializable
internal data class VersionDto(
    val added: Long = 0,
    val file: FileDto,
    val manifest: ManifestDto = ManifestDto(),
    val releaseChannels: List<String> = emptyList(),
)

@Serializable
internal data class FileDto(val name: String, val sha256: String, val size: Long? = null)

@Serializable
internal data class ManifestDto(
    val versionName: String = "",
    val versionCode: Long = 0,
    val usesSdk: UsesSdkDto? = null,
    val nativecode: List<String> = emptyList(),
    val signer: SignerDto? = null,
)

@Serializable
internal data class UsesSdkDto(val minSdkVersion: Int? = null)

@Serializable
internal data class SignerDto(val sha256: List<String> = emptyList())

// ---- The compact copy Delivrous keeps on disk ---------------------------------------------

/** What Delivrous keeps of a repository's verified index: a few fields per package. */
@Serializable
data class RepoIndex(
    val name: String,
    val timestamp: Long,
    /** The SHA-256 of the index-v2.json this copy was made from, as the signed entry named it. */
    val indexSha256: String,
    val packages: Map<String, IndexPackage>,
    /** The entry.jar's ETag, for a cheap "anything new?" check. */
    val entryEtag: String? = null,
)

@Serializable
data class IndexPackage(val name: String, val summary: String = "", val versions: List<IndexVersion>)

@Serializable
data class IndexVersion(
    val added: Long,
    /** The file's path in the repository, for example `/org.example_12.apk`. */
    val file: String,
    val sha256: String,
    val size: Long? = null,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int? = null,
    val abis: List<String> = emptyList(),
    /** The SHA-256 of the APK's signing certificate, as the index states it. */
    val signer: String? = null,
    val beta: Boolean = false,
)

/** Picks the English text of a localised field, or any text when there is no English. */
internal fun Map<String, String>?.pick(): String? =
    this?.let { it["en-US"] ?: it["en"] ?: it.entries.firstOrNull { (k, _) -> k.startsWith("en") }?.value ?: it.values.firstOrNull() }

/**
 * Decodes the index's package map one package at a time, keeping only the
 * compact form, so a large index (F-Droid's is about 80 MB) never sits in
 * memory as a whole.
 */
@OptIn(ExperimentalSerializationApi::class)
internal object CompactPackages : KSerializer<Map<String, IndexPackage>> {
    private val values = PackageDto.serializer()
    override val descriptor: SerialDescriptor = MapSerializer(String.serializer(), values).descriptor

    override fun deserialize(decoder: Decoder): Map<String, IndexPackage> {
        val out = HashMap<String, IndexPackage>()
        val c = decoder.beginStructure(descriptor)
        var key = ""
        while (true) {
            val i = c.decodeElementIndex(descriptor)
            if (i == CompositeDecoder.DECODE_DONE) break
            if (i % 2 == 0) {
                key = c.decodeStringElement(descriptor, i)
            } else {
                val dto = c.decodeNullableSerializableElement(descriptor, i, values)
                dto?.compact(key)?.let { out[key] = it }
            }
        }
        c.endStructure(descriptor)
        return out
    }

    override fun serialize(encoder: Encoder, value: Map<String, IndexPackage>) =
        throw UnsupportedOperationException("the index is only read")

    private fun PackageDto.compact(packageName: String): IndexPackage? {
        val versions = versions.values.map { v ->
            IndexVersion(
                added = v.added,
                file = v.file.name,
                sha256 = v.file.sha256,
                size = v.file.size,
                versionName = v.manifest.versionName,
                versionCode = v.manifest.versionCode,
                minSdk = v.manifest.usesSdk?.minSdkVersion,
                abis = v.manifest.nativecode,
                signer = v.manifest.signer?.sha256?.firstOrNull(),
                beta = v.releaseChannels.any { it.equals("Beta", ignoreCase = true) },
            )
        }
        if (versions.isEmpty()) return null
        return IndexPackage(
            name = metadata.name.pick() ?: packageName,
            summary = metadata.summary.pick().orEmpty(),
            versions = versions.sortedByDescending { it.versionCode },
        )
    }
}
