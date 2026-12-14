package dev.delivrous.engine.select

import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.ApkInfo
import dev.delivrous.core.model.Density
import dev.delivrous.core.model.DeviceProfile

/** The outcome of picking APKs from a split archive. */
sealed interface SplitChoice {
    /** The base APK and the splits to install with it, in one session. */
    data class Picked(val base: ApkInfo, val splits: List<ApkInfo>) : SplitChoice {
        val all: List<ApkInfo> get() = listOf(base) + splits
    }

    data class Incompatible(val reason: Reason) : SplitChoice

    sealed interface Reason {
        /** The archive has no base APK, or more than one. */
        data object NoSingleBase : Reason

        /** The APKs are not all the same app and version. */
        data object MixedPackages : Reason

        data class NeedsNewerAndroid(val minSdk: Int) : Reason

        data class NoBuildForCpu(val offered: Set<Abi>) : Reason
    }
}

/**
 * Picks the base APK plus the splits this phone needs from a `.apks`,
 * `.xapk` or `.apkm` archive: every feature split, and for the base and each
 * feature the configuration splits for this phone's CPU type, screen
 * density and languages.
 */
object SplitSelector {
    private const val CONFIG = "config."

    fun select(apks: List<ApkInfo>, device: DeviceProfile): SplitChoice {
        val base = apks.filter { it.splitName == null }.singleOrNull()
            ?: return SplitChoice.Incompatible(SplitChoice.Reason.NoSingleBase)
        if (apks.any { it.packageName != base.packageName || it.versionCode != base.versionCode }) {
            return SplitChoice.Incompatible(SplitChoice.Reason.MixedPackages)
        }
        val tooNew = apks.filter { it.minSdk > device.sdkInt }
        if (base in tooNew) return SplitChoice.Incompatible(SplitChoice.Reason.NeedsNewerAndroid(base.minSdk))

        val features = apks.filter { it.splitName != null && it.isFeatureSplit && it !in tooNew }
        val configs = apks.filter { it.splitName?.let(::isConfigName) == true && it !in tooNew }
        // Configuration splits are grouped by the split they configure: "" for the base.
        val targets = listOf("") + features.map { it.splitName!! }
        val chosen = mutableListOf<ApkInfo>()
        for (target in targets) {
            val mine = configs.filter { (it.configForSplit ?: "") == target }
            val owner = if (target.isEmpty()) base else features.first { it.splitName == target }
            when (val abi = pickAbi(mine, owner, device)) {
                is AbiPick.Ok -> chosen += abi.splits
                is AbiPick.None -> {
                    if (target.isEmpty()) return SplitChoice.Incompatible(SplitChoice.Reason.NoBuildForCpu(abi.offered))
                    // A feature without native code for this phone is left out, not fatal.
                    continue
                }
            }
            chosen += pickDensity(mine, device)
            chosen += pickLanguages(mine, device)
        }
        val keptFeatures = features.filter { f ->
            val mine = configs.filter { it.configForSplit == f.splitName }
            pickAbi(mine, f, device) is AbiPick.Ok
        }
        return SplitChoice.Picked(base, keptFeatures + chosen)
    }

    private fun isConfigName(name: String) = name.startsWith(CONFIG)

    private fun qualifier(apk: ApkInfo) = apk.splitName!!.removePrefix(CONFIG)

    private fun abiOf(apk: ApkInfo): Abi? = Abi.fromId(qualifier(apk).replace('_', '-'))
        ?: Abi.fromId(qualifier(apk)) // "x86_64" keeps its underscore

    private sealed interface AbiPick {
        data class Ok(val splits: List<ApkInfo>) : AbiPick

        data class None(val offered: Set<Abi>) : AbiPick
    }

    private fun pickAbi(configs: List<ApkInfo>, owner: ApkInfo, device: DeviceProfile): AbiPick {
        val byAbi = configs.mapNotNull { apk -> abiOf(apk)?.let { it to apk } }.toMap()
        if (byAbi.isEmpty()) {
            // Native code, if any, lives in the owner itself.
            return if (owner.nativeAbis.isEmpty() || owner.nativeAbis.any { it in device.abis }) {
                AbiPick.Ok(emptyList())
            } else {
                AbiPick.None(owner.nativeAbis)
            }
        }
        val best = device.abis.firstOrNull { it in byAbi } ?: return AbiPick.None(byAbi.keys)
        return AbiPick.Ok(listOf(byAbi.getValue(best)))
    }

    private fun pickDensity(configs: List<ApkInfo>, device: DeviceProfile): List<ApkInfo> {
        val byDensity = configs.mapNotNull { apk -> Density.fromId(qualifier(apk))?.let { it to apk } }
        if (byDensity.isEmpty()) return emptyList()
        val target = device.densityDpi
        // The exact density, else the nearest above (scaling down looks better), else the largest below.
        val above = byDensity.filter { it.first.dpi >= target }.minByOrNull { it.first.dpi }
        val pick = above ?: byDensity.maxBy { it.first.dpi }
        return listOf(pick.second)
    }

    private fun pickLanguages(configs: List<ApkInfo>, device: DeviceProfile): List<ApkInfo> {
        val wanted = device.locales.map { it.substringBefore('-').substringBefore('_').lowercase() }.toSet()
        return configs.filter { apk ->
            val q = qualifier(apk)
            abiOf(apk) == null && Density.fromId(q) == null &&
                q.substringBefore('_').substringBefore('-').lowercase() in wanted
        }
    }
}
