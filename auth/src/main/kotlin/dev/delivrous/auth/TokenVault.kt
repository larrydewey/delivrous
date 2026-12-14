package dev.delivrous.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.delivrous.core.model.Source
import dev.delivrous.sources.api.Origins
import dev.delivrous.sources.api.TokenPresence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import java.security.GeneralSecurityException
import java.util.Base64

/** What the Sources screen shows about a stored token, never the token itself. */
data class StoredToken(val forge: String, val addedAtMs: Long)

/**
 * Read-only forge tokens, encrypted with [cipher] and kept in a private
 * DataStore file that is excluded from backups. Keyed by forge origin.
 */
class TokenVault(
    private val store: DataStore<Preferences>,
    private val cipher: TokenCipher,
    scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) : TokenPresence {
    /** Encrypted blobs by origin, kept current for the HTTP client's synchronous lookups. */
    private val blobs: StateFlow<Map<String, ByteArray>?> = store.data
        .map { prefs -> prefs.asMap().mapNotNull { (k, v) -> if (k.name.startsWith(TOKEN)) k.name.removePrefix(TOKEN) to decode(v as String) else null }.toMap() }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val tokens: Flow<List<StoredToken>> = store.data.map { prefs ->
        prefs.asMap().keys.filter { it.name.startsWith(TOKEN) }.map { k ->
            val forge = k.name.removePrefix(TOKEN)
            StoredToken(forge, prefs[longPreferencesKey(ADDED + forge)] ?: 0L)
        }.sortedBy { it.forge }
    }

    suspend fun put(forge: String, token: String) {
        val origin = requireNotNull(Origins.parse(forge)) { "not an https forge" }
        val blob = cipher.encrypt(token.toByteArray(Charsets.UTF_8), origin.toByteArray(Charsets.UTF_8))
        store.edit {
            it[stringPreferencesKey(TOKEN + origin)] = Base64.getEncoder().encodeToString(blob)
            it[longPreferencesKey(ADDED + origin)] = now()
        }
    }

    suspend fun remove(forge: String) {
        val origin = Origins.parse(forge) ?: return
        store.edit {
            it.remove(stringPreferencesKey(TOKEN + origin))
            it.remove(longPreferencesKey(ADDED + origin))
        }
    }

    override suspend fun hasToken(source: Source): Boolean {
        val origin = Origins.parse(source.baseUrl) ?: return false
        return (blobs.value ?: current()).containsKey(origin)
    }

    /**
     * The token for [origin], decrypted for one request. Null when none is
     * stored or it can't be opened (the Keystore key was reset, or the blob
     * was changed), in which case the forge is read as if signed out.
     */
    fun tokenFor(origin: String): String? {
        val blob = (blobs.value ?: runBlocking { current() })[origin] ?: return null
        return try {
            String(cipher.decrypt(blob, origin.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private suspend fun current(): Map<String, ByteArray> =
        store.data.first().asMap().mapNotNull { (k, v) -> if (k.name.startsWith(TOKEN)) k.name.removePrefix(TOKEN) to decode(v as String) else null }.toMap()

    private fun decode(s: String): ByteArray = try {
        Base64.getDecoder().decode(s)
    } catch (_: IllegalArgumentException) {
        ByteArray(0)
    }

    companion object {
        private const val TOKEN = "token:"
        private const val ADDED = "added:"

        fun create(context: Context, scope: CoroutineScope): TokenVault = TokenVault(
            PreferenceDataStoreFactory.create(scope = scope) { context.preferencesDataStoreFile("tokens") },
            KeystoreTokenCipher(),
            scope,
        )
    }
}
