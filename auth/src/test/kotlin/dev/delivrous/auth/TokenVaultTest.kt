package dev.delivrous.auth

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.delivrous.core.model.Source
import dev.delivrous.core.model.SourceKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A software stand-in for the Keystore cipher: the same AES-GCM with AAD, in memory. */
class SoftwareCipher : TokenCipher {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    override fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return iv + c.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12))
        c.updateAAD(aad)
        return c.doFinal(blob, 12, blob.size - 12)
    }
}

class TokenVaultTest {
    @get:Rule val tmp = TemporaryFolder()

    private val token = "gnt_4f2c0b1e9d8a7c6b5a4f3e2d1c0b9a8f"
    private val forge = Source(1, SourceKind.GNEIST, "https://git.example.com", "Your Gneist forge")

    @Test fun `stores encrypted and reads back per forge`() = runTest {
        val file = tmp.newFile("tokens.preferences_pb").also { it.delete() }
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val vault = TokenVault(store, SoftwareCipher(), backgroundScope, now = { 42L })

        assertFalse(vault.hasToken(forge))
        vault.put("https://git.example.com/", token)
        assertTrue(vault.hasToken(forge))
        assertEquals(token, vault.tokenFor("https://git.example.com"))
        assertNull(vault.tokenFor("https://other.example.com"))
        assertEquals(listOf(StoredToken("https://git.example.com", 42L)), vault.tokens.first())

        // At rest the file holds no trace of the token.
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains(token))

        vault.remove("https://git.example.com")
        assertFalse(vault.hasToken(forge))
        assertNull(vault.tokenFor("https://git.example.com"))
    }

    @Test fun `a blob copied to another forge does not open`() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { tmp.newFolder().resolve("t.preferences_pb") }
        val cipher = SoftwareCipher()
        val vault = TokenVault(store, cipher, backgroundScope)
        vault.put("https://git.example.com", token)
        val blob = cipher.encrypt(token.toByteArray(), "https://git.example.com".toByteArray())
        try {
            cipher.decrypt(blob, "https://evil.example.com".toByteArray())
            throw AssertionError("decrypted under the wrong forge")
        } catch (_: javax.crypto.AEADBadTagException) {
        }
    }

    @Test fun `a token that cannot be opened reads as none`() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { tmp.newFolder().resolve("t.preferences_pb") }
        TokenVault(store, SoftwareCipher(), backgroundScope).put("https://git.example.com", token)
        // A new key, as after a Keystore reset: the old blob no longer opens.
        val reset = TokenVault(store, SoftwareCipher(), backgroundScope)
        assertNull(reset.tokenFor("https://git.example.com"))
    }
}
