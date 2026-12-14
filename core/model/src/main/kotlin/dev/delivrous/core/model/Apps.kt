package dev.delivrous.core.model

import kotlinx.serialization.Serializable

/** What Android reports about an installed copy of an app. */
data class InstalledPackage(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val signers: Set<CertDigest>,
    /** The installer of record, for example Obtainium's package. */
    val installerPackage: String? = null,
)

/** The per-app choices Delivrous remembers. */
@Serializable
data class AppRules(
    /** The build the user picked when two fit, as the engine's build key. */
    val buildChoice: String? = null,
    val betaBuilds: Boolean = false,
    /** Hold the app at this version: no updates until released. */
    val heldAtVersion: String? = null,
    /** Skip this one release and take the next. */
    val skippedVersion: String? = null,
    val autoUpdate: Boolean = true,
    val alerts: Boolean = true,
    /** Watch for releases but never install. */
    val trackOnly: Boolean = false,
)

/**
 * Facts about one APK file, read from its manifest and entries. Produced by
 * engine:verify and used by engine:select to pick splits.
 */
data class ApkInfo(
    val fileName: String,
    val packageName: String,
    val versionCode: Long,
    val minSdk: Int,
    /** Null for a base APK, for example `config.arm64_v8a` or `feature_maps`. */
    val splitName: String? = null,
    /** For a configuration split: the split it configures, or null for the base. */
    val configForSplit: String? = null,
    val isFeatureSplit: Boolean = false,
    /** CPU types this APK carries native code for, from its `lib/` folders. */
    val nativeAbis: Set<Abi> = emptySet(),
)
