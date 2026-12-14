package dev.delivrous.core.model

import kotlinx.serialization.Serializable

private val HEX64 = Regex("^[0-9a-f]{64}$")

/** A SHA-256 digest of a downloaded file, as lowercase hex. */
@Serializable
@JvmInline
value class Sha256 private constructor(val hex: String) {
    /** The short form shown in the trust panel, for example `e3b0c442…b855`. */
    fun short(): String = hex.take(8) + "…" + hex.takeLast(4)

    override fun toString(): String = hex

    companion object {
        /** Parses hex in either case, with an optional `sha256:` prefix as GitHub writes it. */
        fun parse(text: String): Sha256? {
            val hex = text.trim().removePrefix("sha256:").lowercase()
            return if (HEX64.matches(hex)) Sha256(hex) else null
        }

        fun of(bytes: ByteArray): Sha256 = Sha256(bytes.toHex())
    }
}

/**
 * The SHA-256 of a signing certificate (its DER encoding). This is what a
 * signer pin holds and what Android compares on an update.
 */
@Serializable
@JvmInline
value class CertDigest private constructor(val hex: String) {
    /** The fingerprint as people read it, for example `4F:A2:6B:…:3D:91:0C`. */
    fun fingerprint(): String = hex.uppercase().chunked(2).joinToString(":")

    /** The shortened fingerprint used on cards. */
    fun shortFingerprint(): String {
        val pairs = hex.uppercase().chunked(2)
        return (pairs.take(3) + "…" + pairs.takeLast(3)).joinToString(":")
    }

    override fun toString(): String = hex

    companion object {
        fun parse(text: String): CertDigest? {
            val hex = text.trim().replace(":", "").lowercase()
            return if (HEX64.matches(hex)) CertDigest(hex) else null
        }

        fun of(bytes: ByteArray): CertDigest = CertDigest(bytes.toHex())
    }
}

private fun ByteArray.toHex(): String {
    require(size == 32) { "a SHA-256 digest is 32 bytes" }
    return joinToString("") { "%02x".format(it) }
}
