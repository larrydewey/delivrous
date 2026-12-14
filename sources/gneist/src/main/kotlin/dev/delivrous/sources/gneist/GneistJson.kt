package dev.delivrous.sources.gneist

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The JSON shapes of Gneist's v1 API (docs/api.md in the gneist repository). */
internal val GneistJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

@Serializable
internal data class InfoDto(
    @SerialName("site_name") val siteName: String = "",
    val origin: String = "",
    val version: String = "",
    /** For example `public_releases` and `releases_read`. Older forges have none. */
    val capabilities: List<String> = emptyList(),
)

@Serializable
internal data class RepoDto(
    val name: String,
    val description: String = "",
    val visibility: String = "public",
    @SerialName("default_branch") val defaultBranch: String? = null,
    val created: Long = 0,
)

/** `GET /api/v1/repos/{r}` wraps the repository with its branches and tags. */
@Serializable
internal data class RepoDetailDto(val repo: RepoDto)

@Serializable
internal data class ReleaseDto(
    val repo: String = "",
    val tag: String,
    val title: String = "",
    val notes: String = "",
    val prerelease: Boolean = false,
    /** Unix seconds: when the release was published. */
    val created: Long = 0,
    val files: List<FileDto> = emptyList(),
)

@Serializable
internal data class FileDto(
    val name: String,
    /** SHA-256 as lowercase hex, without a prefix. */
    val digest: String? = null,
    val size: Long? = null,
    /** Absolute and already percent-encoded, from Gneist 0.3.0. */
    val url: String? = null,
)
