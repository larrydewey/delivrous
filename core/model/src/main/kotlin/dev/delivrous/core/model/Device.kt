package dev.delivrous.core.model

/** Android CPU types, by the names the platform and APK `lib/` folders use. */
enum class Abi(val id: String) {
    ARM64_V8A("arm64-v8a"),
    ARMEABI_V7A("armeabi-v7a"),
    ARMEABI("armeabi"),
    X86_64("x86_64"),
    X86("x86"),
    RISCV64("riscv64"),
    ;

    companion object {
        fun fromId(id: String): Abi? = entries.firstOrNull { it.id == id }
    }
}

/** Screen density buckets, as used in resource and split names. */
enum class Density(val id: String, val dpi: Int) {
    LDPI("ldpi", 120),
    MDPI("mdpi", 160),
    TVDPI("tvdpi", 213),
    HDPI("hdpi", 240),
    XHDPI("xhdpi", 320),
    XXHDPI("xxhdpi", 480),
    XXXHDPI("xxxhdpi", 640),
    ;

    companion object {
        fun fromId(id: String): Density? = entries.firstOrNull { it.id == id }
    }
}

/**
 * What the engine needs to know about this phone to pick a build.
 *
 * @property abis supported CPU types, most preferred first (Build.SUPPORTED_ABIS).
 * @property locales language tags in the user's order, for example `en-US`.
 */
data class DeviceProfile(
    val abis: List<Abi>,
    val densityDpi: Int,
    val sdkInt: Int,
    val locales: List<String>,
)
