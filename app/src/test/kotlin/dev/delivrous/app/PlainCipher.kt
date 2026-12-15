package dev.delivrous.app

import dev.delivrous.auth.TokenCipher

/** Not encryption: the vault's behaviour is tested in :auth. This only keeps tokens apart by forge. */
internal class PlainCipher : TokenCipher {
    override fun encrypt(plain: ByteArray, aad: ByteArray) = aad.size.toByte().let { byteArrayOf(it) } + aad + plain

    override fun decrypt(blob: ByteArray, aad: ByteArray): ByteArray {
        val n = blob[0].toInt()
        require(blob.copyOfRange(1, 1 + n).contentEquals(aad))
        return blob.copyOfRange(1 + n, blob.size)
    }
}
