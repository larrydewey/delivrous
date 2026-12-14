package dev.delivrous.auth

import dev.delivrous.sources.api.Origins
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/**
 * A read-only token as Gneist hands it over in a QR code:
 * `delivrous://grant?forge=<origin>&token=<token>`.
 *
 * [toString] never prints the token, so a grant can't leak into a log or a crash report by accident.
 */
class GrantLink private constructor(val forge: String, val token: String) {
    override fun toString(): String = "GrantLink(forge=$forge)"

    override fun equals(other: Any?): Boolean = other is GrantLink && other.forge == forge && other.token == token

    override fun hashCode(): Int = forge.hashCode() * 31 + token.hashCode()

    /** Why a scanned or pasted text is not a grant, in terms the scanner screen can explain. */
    enum class Problem {
        /** Not a Delivrous grant at all, for example some other QR code. */
        NOT_A_GRANT,

        /** The forge address is missing or not HTTPS. */
        BAD_FORGE,

        /** The token is missing or has characters a Gneist token never has. */
        BAD_TOKEN,
    }

    sealed interface Parse {
        data class Ok(val grant: GrantLink) : Parse

        data class Invalid(val problem: Problem) : Parse
    }

    companion object {
        private val TOKEN = Regex("^[A-Za-z0-9._~-]{16,512}$")

        fun parse(text: String): Parse {
            val uri = try {
                URI(text.trim())
            } catch (_: URISyntaxException) {
                return Parse.Invalid(Problem.NOT_A_GRANT)
            }
            if (!uri.scheme.equals("delivrous", ignoreCase = true)) return Parse.Invalid(Problem.NOT_A_GRANT)
            // delivrous://grant?… parses as host "grant"; accept delivrous:grant?… too.
            val target = uri.host ?: uri.schemeSpecificPart?.substringBefore('?')
            if (target != "grant") return Parse.Invalid(Problem.NOT_A_GRANT)
            val params = query(uri.rawQuery ?: uri.rawSchemeSpecificPart?.substringAfter('?', "") ?: "")
            if (params == null) return Parse.Invalid(Problem.NOT_A_GRANT)
            val forge = params["forge"]?.let(Origins::parse) ?: return Parse.Invalid(Problem.BAD_FORGE)
            val token = params["token"]?.takeIf { TOKEN.matches(it) } ?: return Parse.Invalid(Problem.BAD_TOKEN)
            return Parse.Ok(GrantLink(forge, token))
        }

        /** Parses `a=1&b=2`; null when a key repeats, so a link can't carry two forges. */
        private fun query(raw: String): Map<String, String>? {
            val out = mutableMapOf<String, String>()
            for (part in raw.split('&')) {
                if (part.isEmpty()) continue
                val key = decode(part.substringBefore('=')) ?: return null
                val value = decode(part.substringAfter('=', "")) ?: return null
                if (out.put(key, value) != null) return null
            }
            return out
        }

        private fun decode(s: String): String? = try {
            // The charset-name overload: the Charset one needs API 33.
            URLDecoder.decode(s, "UTF-8")
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
