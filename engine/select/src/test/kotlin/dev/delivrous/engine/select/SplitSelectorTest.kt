package dev.delivrous.engine.select

import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.ApkInfo
import dev.delivrous.core.model.DeviceProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class SplitSelectorTest {
    private val pixel = DeviceProfile(listOf(Abi.ARM64_V8A), densityDpi = 430, sdkInt = 37, locales = listOf("en-US", "de-DE"))
    private val tablet = DeviceProfile(listOf(Abi.ARMEABI_V7A), densityDpi = 160, sdkInt = 31, locales = listOf("fr-FR"))

    private fun apk(split: String?, configFor: String? = null, feature: Boolean = false, minSdk: Int = 26, abis: Set<Abi> = emptySet(), pkg: String = "org.example.game", code: Long = 20) =
        ApkInfo("${split ?: "base"}.apk", pkg, code, minSdk, split, configFor, feature, abis)

    private val bundle = listOf(
        apk(null),
        apk("config.arm64_v8a"),
        apk("config.armeabi_v7a"),
        apk("config.x86_64"),
        apk("config.mdpi"),
        apk("config.xhdpi"),
        apk("config.xxhdpi"),
        apk("config.xxxhdpi"),
        apk("config.en"),
        apk("config.de"),
        apk("config.fr"),
        apk("config.ja"),
    )

    private fun names(choice: SplitChoice) = (choice as SplitChoice.Picked).all.map { it.splitName ?: "base" }.toSet()

    @Test fun picksCpuDensityAndLanguages() {
        assertEquals(setOf("base", "config.arm64_v8a", "config.xxhdpi", "config.en", "config.de"), names(SplitSelector.select(bundle, pixel)))
        assertEquals(setOf("base", "config.armeabi_v7a", "config.mdpi", "config.fr"), names(SplitSelector.select(bundle, tablet)))
    }

    @Test fun densityFallsBackToTheLargestBelow() {
        val apks = listOf(apk(null), apk("config.mdpi"), apk("config.hdpi"))
        assertEquals(setOf("base", "config.hdpi"), names(SplitSelector.select(apks, pixel)))
    }

    @Test fun x86_64SplitKeepsItsUnderscore() {
        val emulator = DeviceProfile(listOf(Abi.X86_64), 420, 35, listOf("en"))
        assertEquals(setOf("base", "config.x86_64", "config.xxhdpi", "config.en"), names(SplitSelector.select(bundle, emulator)))
    }

    @Test fun refusesWhenNoCpuSplitFits() {
        val apks = listOf(apk(null), apk("config.x86_64"), apk("config.x86"))
        assertEquals(
            SplitChoice.Incompatible(SplitChoice.Reason.NoBuildForCpu(setOf(Abi.X86_64, Abi.X86))),
            SplitSelector.select(apks, pixel),
        )
    }

    @Test fun refusesABaseWithNativeCodeForOtherCpus() {
        val apks = listOf(apk(null, abis = setOf(Abi.X86_64)))
        assertEquals(SplitChoice.Incompatible(SplitChoice.Reason.NoBuildForCpu(setOf(Abi.X86_64))), SplitSelector.select(apks, pixel))
    }

    @Test fun respectsMinimumAndroidVersion() {
        val apks = listOf(apk(null, minSdk = 34), apk("config.arm64_v8a", minSdk = 34))
        assertEquals(SplitChoice.Incompatible(SplitChoice.Reason.NeedsNewerAndroid(34)), SplitSelector.select(apks, tablet.copy(abis = listOf(Abi.ARM64_V8A))))
    }

    @Test fun featureSplitsComeWithTheirOwnConfigs() {
        val apks = listOf(
            apk(null), apk("config.arm64_v8a"), apk("config.xxhdpi"),
            apk("maps", feature = true),
            apk("config.arm64_v8a", configFor = "maps").copy(fileName = "maps-arm64.apk"),
            apk("config.xxhdpi", configFor = "maps").copy(fileName = "maps-xxhdpi.apk"),
            apk("config.mdpi", configFor = "maps").copy(fileName = "maps-mdpi.apk"),
        )
        val picked = SplitSelector.select(apks, pixel) as SplitChoice.Picked
        assertEquals(
            setOf("base.apk", "config.arm64_v8a.apk", "config.xxhdpi.apk", "maps.apk", "maps-arm64.apk", "maps-xxhdpi.apk"),
            picked.all.map { it.fileName }.toSet(),
        )
    }

    @Test fun refusesArchivesWithoutExactlyOneBase() {
        assertEquals(SplitChoice.Incompatible(SplitChoice.Reason.NoSingleBase), SplitSelector.select(listOf(apk("config.en")), pixel))
        assertEquals(SplitChoice.Incompatible(SplitChoice.Reason.NoSingleBase), SplitSelector.select(listOf(apk(null), apk(null)), pixel))
    }

    @Test fun refusesMixedPackagesOrVersions() {
        assertEquals(SplitChoice.Incompatible(SplitChoice.Reason.MixedPackages), SplitSelector.select(listOf(apk(null), apk("config.en", pkg = "evil.app")), pixel))
        assertEquals(SplitChoice.Incompatible(SplitChoice.Reason.MixedPackages), SplitSelector.select(listOf(apk(null), apk("config.en", code = 19)), pixel))
    }
}
