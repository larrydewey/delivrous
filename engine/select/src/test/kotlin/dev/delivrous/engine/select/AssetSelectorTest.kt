package dev.delivrous.engine.select

import dev.delivrous.core.model.Abi
import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.AssetHints
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.DeviceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssetSelectorTest {
    private val pixel = DeviceProfile(listOf(Abi.ARM64_V8A), densityDpi = 430, sdkInt = 37, locales = listOf("en-US"))
    private val oldArm = DeviceProfile(listOf(Abi.ARMEABI_V7A, Abi.ARMEABI), densityDpi = 320, sdkInt = 31, locales = listOf("de-DE"))
    private val emulator = DeviceProfile(listOf(Abi.X86_64, Abi.ARM64_V8A), densityDpi = 420, sdkInt = 35, locales = listOf("en"))

    private fun asset(name: String, size: Long? = null, hints: AssetHints = AssetHints()) =
        Asset(name, "https://example.org/$name", size, hints = hints)

    private fun picked(choice: AssetChoice): String = (choice as AssetChoice.Picked).asset.name

    private val perAbi = listOf(
        asset("wren-0.5.0-arm64-v8a.apk", 9_800_000),
        asset("wren-0.5.0-armeabi-v7a.apk", 9_100_000),
        asset("wren-0.5.0-x86_64.apk", 10_200_000),
        asset("wren-0.5.0-x86.apk", 10_000_000),
        asset("wren-0.5.0-universal.apk", 31_000_000),
        asset("wren-0.5.0.apk.sha256"),
        asset("SHA256SUMS"),
    )

    @Test fun picksTheBuildForThePreferredCpu() {
        assertEquals("wren-0.5.0-arm64-v8a.apk", picked(AssetSelector.select(perAbi, pixel)))
        assertEquals("wren-0.5.0-armeabi-v7a.apk", picked(AssetSelector.select(perAbi, oldArm)))
        assertEquals("wren-0.5.0-x86_64.apk", picked(AssetSelector.select(perAbi, emulator)))
    }

    @Test fun x86NeverMatchesInsideX86_64() {
        val only32 = listOf(asset("app-x86.apk"))
        assertTrue(AssetSelector.select(only32, DeviceProfile(listOf(Abi.X86_64), 420, 35, emptyList())) is AssetChoice.None)
    }

    @Test fun fallsBackToUniversalWhenNoCpuSpecificBuildFits() {
        val assets = listOf(asset("app-arm64-v8a.apk"), asset("app-universal.apk"))
        assertEquals("app-universal.apk", picked(AssetSelector.select(assets, oldArm)))
    }

    @Test fun cpuSynonymsAreRecognised() {
        val assets = listOf(asset("tool_aarch64.apk"), asset("tool_armv7.apk"))
        assertEquals("tool_aarch64.apk", picked(AssetSelector.select(assets, pixel)))
        assertEquals("tool_armv7.apk", picked(AssetSelector.select(assets, oldArm)))
    }

    @Test fun reportsNoBuildForThisCpu() {
        val assets = listOf(asset("app-x86_64.apk"), asset("app-x86.apk"))
        val choice = AssetSelector.select(assets, pixel)
        assertEquals(AssetChoice.None(NoMatch.NoBuildForCpu(setOf(Abi.X86_64, Abi.X86))), choice)
    }

    @Test fun sourceHintsBeatFileNames() {
        // An index says this oddly named file is ARM64 only.
        val assets = listOf(asset("build-7.apk", hints = AssetHints(abis = setOf(Abi.ARM64_V8A))))
        assertTrue(AssetSelector.select(assets, oldArm) is AssetChoice.None)
        assertEquals("build-7.apk", picked(AssetSelector.select(assets, pixel)))
    }

    @Test fun respectsMinimumAndroidVersion() {
        val assets = listOf(
            asset("app-new.apk", hints = AssetHints(minSdk = 35)),
        )
        assertEquals(AssetChoice.None(NoMatch.NeedsNewerAndroid(35)), AssetSelector.select(assets, oldArm))
        assertEquals("app-new.apk", picked(AssetSelector.select(assets, pixel)))
    }

    @Test fun prefersAFileTheInstalledSignerCanUpdate() {
        val mine = CertDigest.parse("4f".repeat(32))!!
        val theirs = CertDigest.parse("7c".repeat(32))!!
        val assets = listOf(
            asset("app-1.0.apk", hints = AssetHints(signer = theirs)),
        )
        assertEquals(AssetChoice.None(NoMatch.SignerDiffers), AssetSelector.select(assets, pixel, installedSigners = setOf(mine)))
        val both = assets + asset("app-1.0-arm64.apk", hints = AssetHints(signer = mine))
        assertEquals("app-1.0-arm64.apk", picked(AssetSelector.select(both, pixel, installedSigners = setOf(mine))))
    }

    @Test fun asksWhenTwoBuildsBothFit() {
        val assets = listOf(
            asset("IronFrontier-full-0.6.2-arm64-v8a.apk", 210_000_000),
            asset("IronFrontier-lite-0.6.2-arm64-v8a.apk", 64_000_000),
            asset("IronFrontier-full-0.6.2-x86_64.apk", 215_000_000),
            asset("IronFrontier-lite-0.6.2-x86_64.apk", 66_000_000),
        )
        val choice = AssetSelector.select(assets, pixel) as AssetChoice.NeedsChoice
        assertEquals(listOf("full", "lite"), choice.options.map { it.key })
        assertEquals("full", choice.recommended)
        assertEquals("IronFrontier-full-0.6.2-arm64-v8a.apk", choice.options.first { it.key == "full" }.asset.name)
        // Once answered, the choice sticks for later releases.
        assertEquals("IronFrontier-lite-0.6.2-arm64-v8a.apk", picked(AssetSelector.select(assets, pixel, savedChoice = "lite")))
    }

    @Test fun recommendsTheBuildWithoutGoogle() {
        val assets = listOf(asset("molly-gplay-7.1.apk", 80), asset("molly-foss-7.1.apk", 70))
        assertEquals("foss", (AssetSelector.select(assets, pixel) as AssetChoice.NeedsChoice).recommended)
    }

    @Test fun boilerplateDoesNotSplitBuilds() {
        val assets = listOf(asset("app-release.apk"), asset("app-universal-release.apk"), asset("app-arm64-v8a-release.apk"))
        assertEquals("app-arm64-v8a-release.apk", picked(AssetSelector.select(assets, pixel)))
    }

    @Test fun skipsDebugAndUnsignedBuildsWhenThereIsARealOne() {
        val assets = listOf(asset("app-debug.apk"), asset("app-unsigned.apk"), asset("app.apk"))
        assertEquals("app.apk", picked(AssetSelector.select(assets, pixel)))
    }

    @Test fun takesASplitArchiveWhenThatIsAllThereIs() {
        val assets = listOf(asset("game-2.0.apks"), asset("game-2.0.aab"))
        assertEquals("game-2.0.apks", picked(AssetSelector.select(assets, pixel)))
    }

    @Test fun prefersASingleApkOverAnArchiveOfTheSameBuild() {
        val assets = listOf(asset("game-2.0.xapk", 50), asset("game-2.0.apk", 60), asset("game-2.0.apkm", 40))
        assertEquals("game-2.0.apk", picked(AssetSelector.select(assets, pixel)))
    }

    @Test fun nothingInstallable() {
        val assets = listOf(asset("source.tar.gz"), asset("app.aab"))
        assertEquals(AssetChoice.None(NoMatch.NoInstallableFile), AssetSelector.select(assets, pixel))
    }
}
