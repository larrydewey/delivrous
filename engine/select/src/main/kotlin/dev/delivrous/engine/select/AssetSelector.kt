package dev.delivrous.engine.select

import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.DeviceProfile

/** One build the user can pick between, for the chooser sheet. */
data class BuildOption(
    /** Stable across releases, for example "full" or "lite"; saved as the app's build choice. */
    val key: String,
    val asset: Asset,
)

/** Why no file of a release can go on this phone. */
sealed interface NoMatch {
    /** The release has no APK or supported archive. */
    data object NoInstallableFile : NoMatch

    /** Every build is for other CPU types. */
    data class NoBuildForCpu(val offered: Set<Abi>) : NoMatch

    /** Every build needs a newer Android version. */
    data class NeedsNewerAndroid(val minSdk: Int) : NoMatch

    /** Every build is signed by a key other than the installed copy's. */
    data object SignerDiffers : NoMatch
}

/** The outcome of picking a file from a release. */
sealed interface AssetChoice {
    data class Picked(val asset: Asset, val buildKey: String) : AssetChoice

    /** Two or more builds both fit: ask one plain question. */
    data class NeedsChoice(val options: List<BuildOption>, val recommended: String) : AssetChoice

    data class None(val reason: NoMatch) : AssetChoice
}

/**
 * Picks the release file for this phone: by CPU type, minimum Android
 * version and, when the source says so, the signer of the installed copy.
 * When two different builds both fit and no choice is saved, it asks.
 */
object AssetSelector {
    private val PREFERRED_WORDS = listOf("foss", "libre", "fdroid", "full", "standard", "default", "normal")
    private val AVOIDED_WORDS = listOf("gplay", "play", "google", "gms", "lite", "mini", "minimal")

    fun select(
        assets: List<Asset>,
        device: DeviceProfile,
        savedChoice: String? = null,
        installedSigners: Set<CertDigest>? = null,
    ): AssetChoice {
        val parsed = assets.map { it to AssetName.parse(it.name) }
            .filter { (_, name) -> name.format != null && !name.unsigned }
        if (parsed.isEmpty()) return AssetChoice.None(NoMatch.NoInstallableFile)
        // Debug builds only when nothing else is offered.
        val pool = parsed.filterNot { it.second.debug }.ifEmpty { parsed }

        val candidates = pool.map { (asset, name) -> Candidate(asset, name, abisOf(asset, name)) }
        val forCpu = candidates.filter { c -> c.abis.isEmpty() || c.abis.any { it in device.abis } }
        if (forCpu.isEmpty()) return AssetChoice.None(NoMatch.NoBuildForCpu(candidates.flatMap { it.abis }.toSet()))
        val forAndroid = forCpu.filter { (it.asset.hints.minSdk ?: 0) <= device.sdkInt }
        if (forAndroid.isEmpty()) {
            return AssetChoice.None(NoMatch.NeedsNewerAndroid(forCpu.minOf { it.asset.hints.minSdk ?: 0 }))
        }
        val forSigner = if (installedSigners == null) {
            forAndroid
        } else {
            forAndroid.filter { c -> c.asset.hints.signer.let { it == null || it in installedSigners } }
        }
        if (forSigner.isEmpty()) return AssetChoice.None(NoMatch.SignerDiffers)

        val keys = buildKeys(forSigner.map { it.name.words })
        val groups = forSigner.zip(keys).groupBy({ it.second }, { it.first })
        val best = groups.mapValues { (_, members) -> members.minWith(rank(device)) }
        if (best.size == 1) {
            val (key, c) = best.entries.single()
            return AssetChoice.Picked(c.asset, key)
        }
        savedChoice?.let { saved -> best[saved]?.let { return AssetChoice.Picked(it.asset, saved) } }
        val options = best.map { (key, c) -> BuildOption(key, c.asset) }.sortedBy { it.key }
        return AssetChoice.NeedsChoice(options, recommend(options))
    }

    private class Candidate(val asset: Asset, val name: AssetName, val abis: Set<Abi>)

    private fun abisOf(asset: Asset, name: AssetName): Set<Abi> =
        asset.hints.abis ?: if (name.universal) emptySet() else name.abis

    /**
     * Best first: a build for the phone's preferred CPU type, then other
     * matching CPU types, then universal builds; a single APK before an
     * archive; then the smaller file.
     */
    private fun rank(device: DeviceProfile): Comparator<Candidate> = compareBy<Candidate>(
        { c -> if (c.abis.isEmpty()) device.abis.size else c.abis.minOf { a -> device.abis.indexOf(a).let { if (it < 0) Int.MAX_VALUE else it } } },
        { c -> c.name.format!!.ordinal },
        { c -> c.asset.sizeBytes ?: Long.MAX_VALUE },
    )

    /** Each candidate's key: its words minus the words every candidate shares. */
    internal fun buildKeys(words: List<List<String>>): List<String> {
        val shared = words.map { it.toSet() }.reduce { a, b -> a intersect b }
        return words.map { w -> w.filter { it !in shared }.joinToString("-") }
    }

    private fun recommend(options: List<BuildOption>): String {
        fun score(key: String): Int {
            val words = key.split('-')
            return when {
                words.any { it in PREFERRED_WORDS } -> 0
                words.any { it in AVOIDED_WORDS } -> 2
                else -> 1
            }
        }
        return options.minWith(compareBy<BuildOption>({ score(it.key) }, { -(it.asset.sizeBytes ?: 0) })).key
    }
}
