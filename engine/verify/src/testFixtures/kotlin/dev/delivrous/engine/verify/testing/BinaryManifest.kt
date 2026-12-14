package dev.delivrous.engine.verify.testing

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writes the smallest binary AndroidManifest.xml that Android's tools
 * accept: a `<manifest>` with package, version and split attributes and a
 * `<uses-sdk>`. Enough for apksig to sign and read it back in tests.
 */
object BinaryManifest {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val ATTR_VERSION_CODE = 0x0101021b
    private const val ATTR_VERSION_NAME = 0x0101021c
    private const val ATTR_MIN_SDK = 0x0101020c
    private const val ATTR_IS_FEATURE_SPLIT = 0x0101055b
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_BOOLEAN = 0x12

    fun write(
        packageName: String,
        versionCode: Int,
        versionName: String = "1.0",
        minSdk: Int = 31,
        split: String? = null,
        configForSplit: String? = null,
        isFeatureSplit: Boolean = false,
    ): ByteArray {
        // Attribute names with resource ids come first, matching the resource map.
        val strings = mutableListOf("versionCode", "versionName", "minSdkVersion", "isFeatureSplit")
        val resIds = listOf(ATTR_VERSION_CODE, ATTR_VERSION_NAME, ATTR_MIN_SDK, ATTR_IS_FEATURE_SPLIT)
        fun idx(s: String): Int = strings.indexOf(s).takeIf { it >= 0 } ?: strings.size.also { strings += s }

        class Attr(val ns: Int, val name: Int, val raw: Int, val type: Int, val data: Int)
        val androidNs = idx(ANDROID_NS)
        val androidPrefix = idx("android")
        val manifestAttrs = mutableListOf(
            Attr(-1, idx("package"), idx(packageName), TYPE_STRING, idx(packageName)),
            Attr(androidNs, idx("versionCode"), -1, TYPE_INT_DEC, versionCode),
            Attr(androidNs, idx("versionName"), idx(versionName), TYPE_STRING, idx(versionName)),
        )
        if (split != null) manifestAttrs += Attr(-1, idx("split"), idx(split), TYPE_STRING, idx(split))
        if (configForSplit != null) manifestAttrs += Attr(-1, idx("configForSplit"), idx(configForSplit), TYPE_STRING, idx(configForSplit))
        if (isFeatureSplit) manifestAttrs += Attr(androidNs, idx("isFeatureSplit"), -1, TYPE_BOOLEAN, -1)
        val usesSdkAttrs = listOf(Attr(androidNs, idx("minSdkVersion"), -1, TYPE_INT_DEC, minSdk))
        val manifest = idx("manifest")
        val usesSdk = idx("uses-sdk")

        val body = ByteArrayOutputStream()
        body.write(stringPool(strings))
        body.write(chunk(0x0180, 8, ByteBuffer.allocate(resIds.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { resIds.forEach { putInt(it) } }.array()))
        body.write(namespace(0x0100, androidPrefix, androidNs))
        fun start(name: Int, attrs: List<Attr>) {
            val b = le(20 + attrs.size * 20)
            b.putInt(-1); b.putInt(name)
            b.putShort(20); b.putShort(20); b.putShort(attrs.size.toShort())
            b.putShort(0); b.putShort(0); b.putShort(0)
            for (a in attrs) {
                b.putInt(a.ns); b.putInt(a.name); b.putInt(a.raw)
                b.putShort(8); b.put(0); b.put(a.type.toByte()); b.putInt(a.data)
            }
            body.write(node(0x0102, b.array()))
        }
        fun end(name: Int) = body.write(node(0x0103, le(8).putInt(-1).putInt(name).array()))
        start(manifest, manifestAttrs)
        start(usesSdk, usesSdkAttrs)
        end(usesSdk)
        end(manifest)
        body.write(namespace(0x0101, androidPrefix, androidNs))
        return chunk(0x0003, 8, body.toByteArray())
    }

    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun chunk(type: Int, headerSize: Int, payload: ByteArray, extraHeader: ByteArray = ByteArray(0)): ByteArray {
        val b = le(8 + extraHeader.size + payload.size)
        b.putShort(type.toShort()); b.putShort(headerSize.toShort()); b.putInt(8 + extraHeader.size + payload.size)
        b.put(extraHeader); b.put(payload)
        return b.array()
    }

    /** A tree node: header of 16 bytes (line number and comment), then [ext]. */
    private fun node(type: Int, ext: ByteArray): ByteArray =
        chunk(type, 16, ext, le(8).putInt(1).putInt(-1).array())

    private fun namespace(type: Int, prefix: Int, uri: Int) = node(type, le(8).putInt(prefix).putInt(uri).array())

    private fun stringPool(strings: List<String>): ByteArray {
        val data = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()
        for (s in strings) {
            offsets += data.size()
            val b = le(2 + s.length * 2 + 2)
            b.putShort(s.length.toShort()); s.forEach { b.putChar(it) }; b.putShort(0)
            data.write(b.array())
        }
        while (data.size() % 4 != 0) data.write(0)
        val headerSize = 28
        val stringsStart = headerSize + strings.size * 4
        val header = le(20)
        header.putInt(strings.size); header.putInt(0); header.putInt(0); header.putInt(stringsStart); header.putInt(0)
        val payload = le(strings.size * 4 + data.size())
        offsets.forEach { payload.putInt(it) }
        payload.put(data.toByteArray())
        return chunk(0x0001, headerSize, payload.array(), header.array())
    }
}
