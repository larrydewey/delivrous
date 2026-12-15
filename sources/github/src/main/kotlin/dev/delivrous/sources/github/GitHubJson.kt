package dev.delivrous.sources.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class RepoDto(
    val name: String,
    @SerialName("full_name") val fullName: String,
    val description: String? = null,
    val private: Boolean = false,
)

@Serializable
internal data class ReleaseDto(
    @SerialName("tag_name") val tag: String,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val assets: List<AssetDto> = emptyList(),
)

@Serializable
internal data class AssetDto(
    val name: String,
    /** The API address of the file; with `Accept: application/octet-stream` it answers with the file. */
    val url: String,
    @SerialName("browser_download_url") val browserUrl: String,
    val size: Long? = null,
    /** `sha256:<hex>` for files uploaded since mid-2025; null for older ones. */
    val digest: String? = null,
)
