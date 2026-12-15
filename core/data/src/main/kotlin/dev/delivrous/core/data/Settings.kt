package dev.delivrous.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeChoice { SYSTEM, LIGHT, DARK }

/** One-time tips, shown in context and never again once dismissed. */
enum class Tip { LIBRARY_ADD, TRUST_PANEL, SIGNER_STOP }

data class Settings(
    val checkIntervalHours: Int = DEFAULT_INTERVAL_HOURS,
    val unmeteredOnly: Boolean = true,
    val autoUpdate: Boolean = true,
    val betaByDefault: Boolean = false,
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    val tutorialDone: Boolean = false,
    val dismissedTips: Set<Tip> = emptySet(),
) {
    companion object {
        const val DEFAULT_INTERVAL_HOURS = 2
    }
}

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** App-wide settings in DataStore. Tokens never live here: see the auth module. */
class SettingsRepository(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.settingsStore)

    private object Keys {
        val interval = intPreferencesKey("check_interval_hours")
        val unmetered = booleanPreferencesKey("unmetered_only")
        val autoUpdate = booleanPreferencesKey("auto_update")
        val beta = booleanPreferencesKey("beta_by_default")
        val theme = stringPreferencesKey("theme")
        val tutorial = booleanPreferencesKey("tutorial_done")
        val tips = stringSetPreferencesKey("dismissed_tips")
    }

    val settings: Flow<Settings> = store.data.map { p ->
        Settings(
            checkIntervalHours = p[Keys.interval] ?: Settings.DEFAULT_INTERVAL_HOURS,
            unmeteredOnly = p[Keys.unmetered] ?: true,
            autoUpdate = p[Keys.autoUpdate] ?: true,
            betaByDefault = p[Keys.beta] ?: false,
            theme = p[Keys.theme]?.let { runCatching { ThemeChoice.valueOf(it) }.getOrNull() } ?: ThemeChoice.SYSTEM,
            tutorialDone = p[Keys.tutorial] ?: false,
            dismissedTips = p[Keys.tips].orEmpty().mapNotNull { runCatching { Tip.valueOf(it) }.getOrNull() }.toSet(),
        )
    }

    suspend fun setCheckInterval(hours: Int) = store.edit { it[Keys.interval] = hours.coerceIn(1, 24) }

    suspend fun setUnmeteredOnly(value: Boolean) = store.edit { it[Keys.unmetered] = value }

    suspend fun setAutoUpdate(value: Boolean) = store.edit { it[Keys.autoUpdate] = value }

    suspend fun setBetaByDefault(value: Boolean) = store.edit { it[Keys.beta] = value }

    suspend fun setTheme(value: ThemeChoice) = store.edit { it[Keys.theme] = value.name }

    suspend fun setTutorialDone(value: Boolean) = store.edit { it[Keys.tutorial] = value }

    /** For "Show tutorial again": the tips come back too. */
    suspend fun resetTips() = store.edit { it.remove(Keys.tips) }

    suspend fun dismissTip(tip: Tip) = store.edit { it[Keys.tips] = it[Keys.tips].orEmpty() + tip.name }
}
