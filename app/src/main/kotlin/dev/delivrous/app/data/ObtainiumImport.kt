package dev.delivrous.app.data

import dev.delivrous.core.model.AppRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One app from Obtainium's export, with only the fields Delivrous uses. */
data class ObtainiumApp(
    val packageName: String,
    val url: String,
    val name: String,
    val installedVersion: String?,
    /** Obtainium's own name for the source it used, when the user picked one by hand. */
    val overrideSource: String?,
    val includePrereleases: Boolean,
    val trackOnly: Boolean,
    val apkFilter: String?,
    val invertApkFilter: Boolean,
    val exemptFromBackgroundUpdates: Boolean,
    val skipUpdateNotifications: Boolean,
)

/** A source an imported app needs: added when the user confirms the import. */
sealed interface SourceNeed {
    data object GitHub : SourceNeed

    data class Forgejo(val origin: String) : SourceNeed

    data class GitLab(val origin: String) : SourceNeed

    /** An F-Droid-style repository; a well-known one has its key built in. */
    data class Fdroid(val address: String) : SourceNeed {
        val known: KnownRepo? get() = KnownRepo.of(address)
    }
}

/** How one Obtainium app moves across. */
sealed interface ObtainiumMapping {
    val app: ObtainiumApp

    /**
     * Delivrous can follow it: [link] is recognised once [need] is one of the
     * user's sources. [rules] carry Obtainium's settings across.
     */
    data class Mapped(
        override val app: ObtainiumApp,
        val need: SourceNeed,
        val link: String,
        val rules: AppRules,
        /** Obtainium's APK filter, used once to pick the build; never kept as a regex. */
        val buildFilter: BuildFilter?,
    ) : ObtainiumMapping

    /** No source Delivrous supports: listed as "Needs a source". */
    data class NeedsSource(override val app: ObtainiumApp, val reason: Reason) : ObtainiumMapping

    enum class Reason {
        /** APKPure, APKMirror, a scraped web page and the like. */
        UNSUPPORTED,

        /** A self-hosted Forgejo or GitLab, or an F-Droid repository whose key Delivrous doesn't know: the user adds it first. */
        ADD_SOURCE_FIRST,

        /** Obtainium installed it, but the export (perhaps an old one) doesn't list it. */
        NOT_IN_EXPORT,
    }
}

/** Obtainium's per-app APK filter: the asset names it matches (or, inverted, doesn't). */
data class BuildFilter(val pattern: String, val invert: Boolean) {
    private val regex: Regex? = runCatching { Regex(pattern) }.getOrNull()

    fun accepts(fileName: String): Boolean {
        val r = regex ?: return true
        return r.containsMatchIn(fileName) != invert
    }
}

/**
 * Reads Obtainium's export file (Settings, Import/export) and maps each app
 * to a Delivrous source and rules. It makes no network request.
 */
object ObtainiumImport {
    private val json = Json { ignoreUnknownKeys = true }

    /** The file can't be read as an Obtainium export. */
    class NotAnExport : Exception("not an Obtainium export")

    /** Parses the three shapes Obtainium writes or accepts: `{schemaVersion, apps}`, `{apps}`, or a bare list. */
    fun parse(text: String): List<ObtainiumApp> {
        val root = try {
            json.parseToJsonElement(text)
        } catch (_: IllegalArgumentException) {
            throw NotAnExport()
        }
        val list = when (root) {
            is JsonArray -> root
            is JsonObject -> root["apps"] as? JsonArray ?: throw NotAnExport()
            else -> throw NotAnExport()
        }
        return list.mapNotNull { (it as? JsonObject)?.let(::app) }
    }

    /** Parses an `obtainium://app/<json>` or `obtainium://apps/<json>` link's payload. */
    fun parseLink(link: String): List<ObtainiumApp>? {
        val m = Regex("""^obtainium://(app|apps)/(.+)$""", RegexOption.DOT_MATCHES_ALL).find(link.trim()) ?: return null
        val payload = java.net.URLDecoder.decode(m.groupValues[2].replace("+", "%2B"), "UTF-8")
        return runCatching {
            when (m.groupValues[1]) {
                "app" -> parse("[$payload]")
                else -> parse(payload)
            }
        }.getOrNull()
    }

    /** The web address in an `obtainium://add/<url>` link, for the add screen. */
    fun addLink(link: String): String? {
        val m = Regex("""^obtainium://add/(.+)$""").find(link.trim()) ?: return null
        return java.net.URLDecoder.decode(m.groupValues[1].replace("+", "%2B"), "UTF-8").takeIf { it.startsWith("https://") }
    }

    private fun app(o: JsonObject): ObtainiumApp? {
        val id = o.str("id") ?: return null
        if (!PACKAGE.matches(id)) return null
        val url = o.str("url") ?: return null
        // Obtainium stores its settings as JSON inside a string.
        val settings = when (val s = o["additionalSettings"]) {
            is JsonPrimitive -> s.contentOrNull?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
            is JsonObject -> s
            else -> null
        } ?: JsonObject(emptyMap())
        return ObtainiumApp(
            packageName = id,
            url = url.trim(),
            name = settings.str("appName")?.takeIf { it.isNotBlank() } ?: o.str("name") ?: id,
            installedVersion = o.str("installedVersion"),
            overrideSource = o.str("overrideSource"),
            includePrereleases = settings.bool("includePrereleases"),
            trackOnly = settings.bool("trackOnly"),
            apkFilter = settings.str("apkFilterRegEx")?.takeIf { it.isNotBlank() },
            invertApkFilter = settings.bool("invertAPKFilter"),
            exemptFromBackgroundUpdates = settings.bool("exemptFromBackgroundUpdates"),
            skipUpdateNotifications = settings.bool("skipUpdateNotifications"),
        )
    }

    /**
     * Maps one app. [addedOrigins] are the origins of sources the user
     * already has, so a self-hosted forge or repository they added maps too.
     */
    fun map(app: ObtainiumApp, addedOrigins: Set<String> = emptySet()): ObtainiumMapping {
        val rules = AppRules(
            betaBuilds = app.includePrereleases,
            trackOnly = app.trackOnly,
            // "Exempt from background updates": still checked, never installed unattended.
            autoUpdate = !app.exemptFromBackgroundUpdates,
            alerts = !app.skipUpdateNotifications,
        )
        val filter = app.apkFilter?.let { BuildFilter(it, app.invertApkFilter) }
        fun mapped(need: SourceNeed, link: String) = ObtainiumMapping.Mapped(app, need, link, rules, filter)
        fun needs(reason: ObtainiumMapping.Reason) = ObtainiumMapping.NeedsSource(app, reason)

        val url = app.url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return needs(ObtainiumMapping.Reason.UNSUPPORTED)
        val host = url.host.removePrefix("www.")
        val origin = "https://${url.host}" + if (url.port != 443) ":${url.port}" else ""
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        val override = app.overrideSource?.lowercase()

        // A third-party F-Droid repository: Obtainium keeps the repo address and `?appId=`.
        val appId = url.queryParameter("appId")
        if (override == "fdroidrepo" || appId != null) {
            val id = appId ?: app.packageName
            val address = url.newBuilder().query(null).build().toString().trimEnd('/')
            val need = SourceNeed.Fdroid(address)
            if (need.known == null && origin !in addedOrigins) return needs(ObtainiumMapping.Reason.ADD_SOURCE_FIRST)
            return mapped(need, "$origin/packages/$id")
        }
        return when {
            host == "github.com" && segments.size >= 2 -> mapped(SourceNeed.GitHub, "https://github.com/${segments[0]}/${segments[1]}")
            host == "codeberg.org" && segments.size >= 2 -> mapped(SourceNeed.Forgejo(SourcesRepository.CODEBERG), "${SourcesRepository.CODEBERG}/${segments[0]}/${segments[1]}")
            host == "gitlab.com" && segments.size >= 2 -> mapped(SourceNeed.GitLab(SourcesRepository.GITLAB), "${SourcesRepository.GITLAB}/" + segments.takeWhile { it != "-" }.joinToString("/"))
            host == "f-droid.org" -> {
                val id = segments.lastOrNull()?.takeIf { PACKAGE.matches(it) } ?: app.packageName
                mapped(SourceNeed.Fdroid(KnownRepo.FDROID.address), "https://f-droid.org/packages/$id")
            }
            host.endsWith("izzysoft.de") -> {
                val id = segments.lastOrNull()?.takeIf { PACKAGE.matches(it) } ?: app.packageName
                mapped(SourceNeed.Fdroid(KnownRepo.IZZY.address), "https://apt.izzysoft.de/fdroid/index/apk/$id")
            }
            // A self-hosted Forgejo, Gitea or GitLab that Obtainium was told about.
            override in FORGEJO_NAMES && segments.size >= 2 ->
                if (origin in addedOrigins) mapped(SourceNeed.Forgejo(origin), "$origin/${segments[0]}/${segments[1]}") else needs(ObtainiumMapping.Reason.ADD_SOURCE_FIRST)
            override == "gitlab" && segments.size >= 2 ->
                if (origin in addedOrigins) mapped(SourceNeed.GitLab(origin), "$origin/" + segments.takeWhile { it != "-" }.joinToString("/")) else needs(ObtainiumMapping.Reason.ADD_SOURCE_FIRST)
            else -> needs(ObtainiumMapping.Reason.UNSUPPORTED)
        }
    }

    private val FORGEJO_NAMES = setOf("codeberg", "forgejo", "gitea")
    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
}
