package dev.delivrous.engine.verify

import dev.delivrous.core.model.Sha256
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Proof that [file]'s SHA-256 matched the digest its source published. Only
 * [Digests.check] makes one, so nothing downstream can skip the check.
 */
class DigestMatch internal constructor(val file: File, val sha256: Sha256)

sealed interface DigestCheck {
    data class Match(val proof: DigestMatch) : DigestCheck

    data class Mismatch(val expected: Sha256, val actual: Sha256) : DigestCheck
}

object Digests {
    private const val BUFFER = 64 * 1024

    fun sha256(file: File): Sha256 = file.inputStream().use { sha256(it) }

    fun sha256(input: InputStream): Sha256 {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return Sha256.of(md.digest())
    }

    /** Compares [file] with the digest the release or signed index published. */
    fun check(file: File, expected: Sha256): DigestCheck {
        val actual = sha256(file)
        return if (actual == expected) DigestCheck.Match(DigestMatch(file, actual)) else DigestCheck.Mismatch(expected, actual)
    }
}
