package dev.delivrous.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import dev.delivrous.core.model.SourceKind

/** A forge, host or repository the user added. Network requests go only to these. */
@Entity(tableName = "sources", indices = [Index(value = ["kind", "base_url"], unique = true)])
data class SourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: SourceKind,
    @ColumnInfo(name = "base_url") val baseUrl: String,
    val name: String,
    /** F-Droid-style repositories: SHA-256 of the index signing certificate, pinned when added. */
    @ColumnInfo(name = "repo_key") val repoKey: String? = null,
    @ColumnInfo(name = "added_at") val addedAt: Long,
)

/** An app Delivrous follows, with its rules and what it last saw. */
@Entity(
    tableName = "apps",
    foreignKeys = [ForeignKey(entity = SourceEntity::class, parentColumns = ["id"], childColumns = ["source_id"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index("source_id")],
)
data class AppEntity(
    @PrimaryKey @ColumnInfo(name = "package_name") val packageName: String,
    @ColumnInfo(name = "source_id") val sourceId: Long,
    /** The app's place in its source: a repository path or a package name. */
    @ColumnInfo(name = "ref_path") val refPath: String,
    val name: String,
    @ColumnInfo(name = "icon_url") val iconUrl: String? = null,
    @ColumnInfo(name = "installed_version_name") val installedVersionName: String? = null,
    @ColumnInfo(name = "installed_version_code") val installedVersionCode: Long? = null,
    @ColumnInfo(name = "latest_tag") val latestTag: String? = null,
    @ColumnInfo(name = "latest_version_name") val latestVersionName: String? = null,
    @ColumnInfo(name = "latest_etag") val latestEtag: String? = null,
    @ColumnInfo(name = "last_checked_at") val lastCheckedAt: Long? = null,
    /** For the trust panel: the digest and version of the last checked download. */
    @ColumnInfo(name = "last_verified_sha256") val lastVerifiedSha256: String? = null,
    @ColumnInfo(name = "last_verified_version") val lastVerifiedVersion: String? = null,
    @ColumnInfo(name = "build_choice") val buildChoice: String? = null,
    @ColumnInfo(name = "beta_builds") val betaBuilds: Boolean = false,
    @ColumnInfo(name = "held_at_version") val heldAtVersion: String? = null,
    @ColumnInfo(name = "skipped_version") val skippedVersion: String? = null,
    @ColumnInfo(name = "auto_update") val autoUpdate: Boolean = true,
    val alerts: Boolean = true,
    @ColumnInfo(name = "track_only") val trackOnly: Boolean = false,
    @ColumnInfo(name = "added_at") val addedAt: Long,
)

/** One certificate of an app's signer pin. */
@Entity(
    tableName = "pins",
    primaryKeys = ["package_name", "cert_sha256"],
    foreignKeys = [ForeignKey(entity = AppEntity::class, parentColumns = ["package_name"], childColumns = ["package_name"], onDelete = ForeignKey.CASCADE)],
)
data class PinEntity(
    @ColumnInfo(name = "package_name") val packageName: String,
    @ColumnInfo(name = "cert_sha256") val certSha256: String,
    @ColumnInfo(name = "common_name") val commonName: String? = null,
    @ColumnInfo(name = "pinned_at") val pinnedAt: Long,
)

/** A release a source described, kept for the app page's version list. */
@Entity(
    tableName = "releases",
    primaryKeys = ["package_name", "tag"],
    foreignKeys = [ForeignKey(entity = AppEntity::class, parentColumns = ["package_name"], childColumns = ["package_name"], onDelete = ForeignKey.CASCADE)],
)
data class ReleaseEntity(
    @ColumnInfo(name = "package_name") val packageName: String,
    val tag: String,
    @ColumnInfo(name = "version_name") val versionName: String,
    @ColumnInfo(name = "published_at") val publishedAt: Long,
    @ColumnInfo(name = "is_beta") val isBeta: Boolean,
    val notes: String = "",
)

@Entity(
    tableName = "assets",
    primaryKeys = ["package_name", "tag", "name"],
    foreignKeys = [
        ForeignKey(
            entity = ReleaseEntity::class,
            parentColumns = ["package_name", "tag"],
            childColumns = ["package_name", "tag"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class AssetEntity(
    @ColumnInfo(name = "package_name") val packageName: String,
    val tag: String,
    val name: String,
    val url: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long? = null,
    val sha256: String? = null,
    /** Comma-separated ABI ids, when the source says. */
    val abis: String? = null,
    @ColumnInfo(name = "min_sdk") val minSdk: Int? = null,
    @ColumnInfo(name = "version_code") val versionCode: Long? = null,
    @ColumnInfo(name = "signer_sha256") val signerSha256: String? = null,
)

/** States of a queued install, in the order they normally pass. */
enum class QueueState { WAITING, DOWNLOADING, CHECKING, INSTALLING, NEEDS_YOU, PAUSED, FAILED }

/** One entry of the updates queue, which the user can reorder, pause or cancel. */
@Entity(tableName = "queue", indices = [Index("package_name", unique = true)])
data class QueueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "package_name") val packageName: String,
    val tag: String,
    val position: Int,
    val state: QueueState = QueueState.WAITING,
    @ColumnInfo(name = "bytes_done") val bytesDone: Long = 0,
    @ColumnInfo(name = "bytes_total") val bytesTotal: Long? = null,
    /** A short code for the UI to explain, never a raw message with URLs. */
    val error: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** Cached API answers by request key, so an unchanged release list costs a 304. */
@Entity(tableName = "etag_cache")
data class EtagEntity(
    @PrimaryKey val key: String,
    val etag: String?,
    @ColumnInfo(name = "last_modified") val lastModified: String?,
    val body: String,
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
)
