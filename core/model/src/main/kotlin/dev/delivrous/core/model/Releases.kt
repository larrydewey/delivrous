package dev.delivrous.core.model

import kotlinx.serialization.Serializable

/** Where apps come from. Each kind has one SourceAdapter. */
@Serializable
enum class SourceKind { GNEIST, GITHUB, FORGEJO, GITLAB, FDROID }

/** A forge, host or repository the user added. Requests go only to these. */
@Serializable
data class Source(
    val id: Long,
    val kind: SourceKind,
    val baseUrl: String,
    val name: String,
    /** For F-Droid-style repositories: the index signing key pinned when the repo was added. */
    val repoKey: CertDigest? = null,
)

/**
 * What a source already knows about an asset before it is downloaded. Every
 * field is optional; F-Droid indexes fill most of them, release pages few.
 */
@Serializable
data class AssetHints(
    val abis: Set<Abi>? = null,
    val minSdk: Int? = null,
    val versionCode: Long? = null,
    val signer: CertDigest? = null,
)

/** One downloadable file of a release. */
@Serializable
data class Asset(
    val name: String,
    val url: String,
    val sizeBytes: Long? = null,
    /** The digest the source publishes. No digest, no install. */
    val sha256: Sha256? = null,
    val hints: AssetHints = AssetHints(),
)

/** One release of an app, as a source describes it. */
@Serializable
data class Release(
    val tag: String,
    val versionName: String,
    val publishedAtEpochMs: Long,
    /** A beta build: what forges call a pre-release. */
    val isBeta: Boolean,
    val notes: String = "",
    val assets: List<Asset> = emptyList(),
)
