package dev.delivrous.engine.select

import dev.delivrous.core.model.Abi

/** The file formats the engine can install. */
enum class PackageFormat(val extension: String) {
    APK("apk"),

    /** bundletool's split archive. */
    APKS("apks"),

    /** APKPure's archive: a manifest.json beside the APKs. */
    XAPK("xapk"),

    /** APKMirror's archive: an info.json beside the APKs. */
    APKM("apkm"),
    ;

    companion object {
        fun of(fileName: String): PackageFormat? {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { it.extension == ext }
        }
    }
}

/**
 * What a release file's name says about it. Names are only hints: the
 * manifest of the downloaded file has the last word.
 */
internal data class AssetName(
    val format: PackageFormat?,
    /** CPU types named in the file name; empty when none are named. */
    val abis: Set<Abi>,
    /** Says "universal", "all" or similar. */
    val universal: Boolean,
    val debug: Boolean,
    val unsigned: Boolean,
    /** The words left once versions, CPU types and boilerplate are removed. */
    val words: List<String>,
) {
    companion object {
        private val VERSION = Regex("""v?\d+(\.\d+)+([-+._]?(alpha|beta|rc|pre)[-.]?\d*)?""")
        private val ABI_PATTERNS: List<Pair<Abi, Regex>> = listOf(
            Abi.ARM64_V8A to Regex("""arm64[-_]?v8a|arm64|aarch64|armv8a?"""),
            Abi.ARMEABI_V7A to Regex("""armeabi[-_]?v7a|armv7a?|arm32|armhf"""),
            Abi.X86_64 to Regex("""x86[-_]64|x64|amd64"""),
            Abi.X86 to Regex("""x86|i[36]86"""),
            Abi.RISCV64 to Regex("""riscv64"""),
        )
        private val UNIVERSAL = setOf("universal", "all", "fat", "noarch", "multiarch", "allarch")
        private val BOILERPLATE = setOf("release", "signed", "app", "android", "apk", "final", "prod", "production")

        fun parse(fileName: String): AssetName {
            val format = PackageFormat.of(fileName)
            var rest = fileName.lowercase()
            if (format != null) rest = rest.removeSuffix("." + format.extension)
            val abis = mutableSetOf<Abi>()
            for ((abi, pattern) in ABI_PATTERNS) {
                // Match whole tokens only, so "x86" never matches inside "x86_64".
                val token = Regex("""(?<![a-z0-9])(?:${pattern.pattern})(?![a-z0-9])""")
                if (token.containsMatchIn(rest)) {
                    abis += abi
                    rest = token.replace(rest, " ")
                }
            }
            // A bare "arm" token means 32-bit ARM.
            val bareArm = Regex("""(?<![a-z0-9])(arm|armeabi)(?![a-z0-9])""")
            if (bareArm.containsMatchIn(rest)) {
                abis += Abi.ARMEABI_V7A
                rest = bareArm.replace(rest, " ")
            }
            rest = VERSION.replace(rest, " ")
            val tokens = rest.split(Regex("""[^a-z0-9]+""")).filter { it.isNotEmpty() }
            val universal = tokens.any { it in UNIVERSAL }
            val debug = "debug" in tokens
            val unsigned = "unsigned" in tokens
            val words = tokens.filter {
                it !in UNIVERSAL && it !in BOILERPLATE && it != "debug" && it != "unsigned" && !it.all(Char::isDigit)
            }
            return AssetName(format, abis, universal, debug, unsigned, words)
        }
    }
}
