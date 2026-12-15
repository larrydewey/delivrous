package dev.delivrous.app.data

import androidx.room.withTransaction
import dev.delivrous.core.data.SettingsRepository
import dev.delivrous.core.data.ThemeChoice
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.data.db.DelivrousDatabase
import dev.delivrous.core.data.db.PinEntity
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.Origins
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The backup file: sources, followed apps, their rules and signer pins, and
 * settings. It never holds tokens: there is no field for one.
 */
@Serializable
data class BackupFile(
    val format: String = FORMAT,
    val version: Int = 1,
    @SerialName("exported_at") val exportedAt: Long,
    val sources: List<BackupSource>,
    val apps: List<BackupApp>,
    val settings: BackupSettings,
) {
    companion object {
        const val FORMAT = "delivrous-backup"
    }
}

@Serializable
data class BackupSource(
    val kind: SourceKind,
    @SerialName("base_url") val baseUrl: String,
    val name: String,
    /** F-Droid-style repositories: the index signing key. */
    @SerialName("repo_key") val repoKey: String? = null,
)

@Serializable
data class BackupApp(
    @SerialName("package_name") val packageName: String,
    /** Index into [BackupFile.sources]. */
    val source: Int,
    @SerialName("ref_path") val refPath: String,
    val name: String,
    @SerialName("build_choice") val buildChoice: String? = null,
    @SerialName("beta_builds") val betaBuilds: Boolean = false,
    @SerialName("held_at_version") val heldAtVersion: String? = null,
    @SerialName("skipped_version") val skippedVersion: String? = null,
    @SerialName("auto_update") val autoUpdate: Boolean = true,
    val alerts: Boolean = true,
    @SerialName("track_only") val trackOnly: Boolean = false,
    /** SHA-256 of each certificate the app must be signed with. */
    val pins: List<String>,
    @SerialName("signer_name") val signerName: String? = null,
)

@Serializable
data class BackupSettings(
    @SerialName("check_interval_hours") val checkIntervalHours: Int,
    @SerialName("unmetered_only") val unmeteredOnly: Boolean,
    @SerialName("auto_update") val autoUpdate: Boolean,
    @SerialName("beta_by_default") val betaByDefault: Boolean,
    val theme: ThemeChoice,
)

/** What a restore did. */
data class Restored(
    val sources: Int,
    val apps: Int,
    /** Installed here, but signed by another key than the backup's pin: not followed. */
    val signerDiffers: List<String>,
    /** Already followed here: left as they are. */
    val alreadyFollowed: Int,
)

/** Writes and reads the backup file. Tokens stay in the vault and are never part of it. */
class Backup(
    private val db: DelivrousDatabase,
    private val settings: SettingsRepository,
    private val installed: (String) -> InstalledPackage?,
    private val onSourcesChanged: suspend () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    class NotABackup : Exception("not a Delivrous backup")

    suspend fun export(): String {
        val sources = db.sources().all().sortedBy { it.id }
        val index = sources.withIndex().associate { (i, s) -> s.id to i }
        val apps = db.apps().all().mapNotNull { a ->
            val pins = db.pins().forApp(a.packageName)
            val source = index[a.sourceId] ?: return@mapNotNull null
            BackupApp(
                packageName = a.packageName,
                source = source,
                refPath = a.refPath,
                name = a.name,
                buildChoice = a.buildChoice,
                betaBuilds = a.betaBuilds,
                heldAtVersion = a.heldAtVersion,
                skippedVersion = a.skippedVersion,
                autoUpdate = a.autoUpdate,
                alerts = a.alerts,
                trackOnly = a.trackOnly,
                pins = pins.map { it.certSha256 }.sorted(),
                signerName = pins.firstOrNull()?.commonName,
            )
        }
        val s = settings.settings.first()
        val file = BackupFile(
            exportedAt = now(),
            sources = sources.map { BackupSource(it.kind, it.baseUrl, it.name, it.repoKey) },
            apps = apps,
            settings = BackupSettings(s.checkIntervalHours, s.unmeteredOnly, s.autoUpdate, s.betaByDefault, s.theme),
        )
        return json.encodeToString(BackupFile.serializer(), file)
    }

    /**
     * Restores sources, apps, rules, pins and settings. Nothing is installed:
     * an app not on this phone waits in the library, and its install must
     * pass both checks against the restored pin. An app that is installed but
     * signed by another key is not followed.
     */
    suspend fun restore(text: String): Restored {
        val file = try {
            json.decodeFromString(BackupFile.serializer(), text)
        } catch (_: SerializationException) {
            throw NotABackup()
        } catch (_: IllegalArgumentException) {
            throw NotABackup()
        }
        if (file.format != BackupFile.FORMAT || file.version != 1) throw NotABackup()
        var addedSources = 0
        var addedApps = 0
        var already = 0
        val differs = mutableListOf<String>()
        db.withTransaction {
            val ids = file.sources.map { s ->
                val origin = Origins.of(s.baseUrl) ?: throw NotABackup()
                val key = s.repoKey?.let { CertDigest.parse(it) ?: throw NotABackup() }
                if (s.kind == SourceKind.FDROID && key == null) throw NotABackup()
                db.sources().find(s.kind, s.baseUrl)?.id ?: run {
                    addedSources++
                    db.sources().insert(SourceEntity(kind = s.kind, baseUrl = if (s.kind == SourceKind.FDROID) s.baseUrl else origin, name = s.name, repoKey = key?.hex, addedAt = now()))
                }
            }
            for (a in file.apps) {
                val sourceId = ids.getOrNull(a.source) ?: throw NotABackup()
                val pins = a.pins.map { CertDigest.parse(it) ?: throw NotABackup() }.toSet()
                if (pins.isEmpty()) throw NotABackup()
                if (db.apps().get(a.packageName) != null) {
                    already++
                    continue
                }
                val here = installed(a.packageName)
                if (here != null && here.signers.isNotEmpty() && here.signers != pins) {
                    differs += a.name
                    continue
                }
                db.apps().upsert(
                    AppEntity(
                        packageName = a.packageName,
                        sourceId = sourceId,
                        refPath = a.refPath,
                        name = a.name,
                        installedVersionName = here?.versionName,
                        installedVersionCode = here?.versionCode,
                        buildChoice = a.buildChoice,
                        betaBuilds = a.betaBuilds,
                        heldAtVersion = a.heldAtVersion,
                        skippedVersion = a.skippedVersion,
                        autoUpdate = a.autoUpdate,
                        alerts = a.alerts,
                        trackOnly = a.trackOnly,
                        addedAt = now(),
                    ),
                )
                db.pins().replace(a.packageName, pins.map { PinEntity(a.packageName, it.hex, a.signerName, now()) })
                addedApps++
            }
        }
        with(file.settings) {
            settings.setCheckInterval(checkIntervalHours)
            settings.setUnmeteredOnly(unmeteredOnly)
            settings.setAutoUpdate(autoUpdate)
            settings.setBetaByDefault(betaByDefault)
            settings.setTheme(theme)
        }
        onSourcesChanged()
        return Restored(addedSources, addedApps, differs, already)
    }

    companion object {
        private val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** A file name such as `delivrous-backup-2026-12-14.json`. */
        fun fileName(epochMs: Long): String =
            "delivrous-backup-" + java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate() + ".json"
    }
}
