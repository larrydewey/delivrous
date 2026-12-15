package dev.delivrous.app.ui.settings

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.delivrous.app.BuildConfig
import dev.delivrous.app.R
import dev.delivrous.app.data.Backup
import dev.delivrous.app.data.Restored
import dev.delivrous.app.ui.components.ScreenHeader
import dev.delivrous.app.ui.components.SectionHeader
import dev.delivrous.app.ui.components.SwitchRow
import dev.delivrous.app.ui.theme.Tokens
import dev.delivrous.core.data.Settings
import dev.delivrous.core.data.SettingsRepository
import dev.delivrous.core.data.ThemeChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What a backup or restore reported, for one dialog. */
sealed interface BackupResult {
    data object Saved : BackupResult

    data class RestoredOk(val restored: Restored) : BackupResult

    data object NotABackup : BackupResult

    data object Failed : BackupResult
}

class SettingsViewModel(
    private val repo: SettingsRepository,
    private val backup: Backup,
    private val readText: suspend (Uri) -> String?,
    private val writeText: suspend (Uri, String) -> Boolean,
) : ViewModel() {
    val settings = repo.settings

    private val _result = MutableStateFlow<BackupResult?>(null)
    val result: StateFlow<BackupResult?> = _result

    fun setInterval(hours: Int) = viewModelScope.launch { repo.setCheckInterval(hours) }

    fun setUnmetered(on: Boolean) = viewModelScope.launch { repo.setUnmeteredOnly(on) }

    fun setAutoUpdate(on: Boolean) = viewModelScope.launch { repo.setAutoUpdate(on) }

    fun setBeta(on: Boolean) = viewModelScope.launch { repo.setBetaByDefault(on) }

    fun setTheme(t: ThemeChoice) = viewModelScope.launch { repo.setTheme(t) }

    fun showTutorialAgain(then: () -> Unit) = viewModelScope.launch {
        repo.setTutorialDone(false)
        repo.resetTips()
        then()
    }

    fun save(uri: Uri) = viewModelScope.launch {
        val text = backup.export()
        _result.value = if (writeText(uri, text)) BackupResult.Saved else BackupResult.Failed
    }

    fun restore(uri: Uri) = viewModelScope.launch {
        val text = readText(uri) ?: return@launch run { _result.value = BackupResult.Failed }
        _result.value = try {
            BackupResult.RestoredOk(backup.restore(text))
        } catch (_: Backup.NotABackup) {
            BackupResult.NotABackup
        }
    }

    fun resultShown() {
        _result.value = null
    }
}

private val INTERVALS = listOf(1, 2, 4, 6, 12, 24)

/** Settings, not mocked: built from the spec's list and the design tokens. */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onSources: () -> Unit,
    onObtainium: () -> Unit,
    onAdopt: () -> Unit,
    onTutorial: () -> Unit,
) {
    val s by viewModel.settings.collectAsStateWithLifecycle(Settings())
    val result by viewModel.result.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var alertsOn by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { alertsOn = NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val askAlerts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { alertsOn = it }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(viewModel::save) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::restore) }
    var intervalDialog by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        ScreenHeader(stringResource(R.string.settings), onBack = null)

        SectionHeader(stringResource(R.string.settings_updates))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { intervalDialog = true }.padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_interval), style = MaterialTheme.typography.bodyLarge)
                Text(pluralStringResource(R.plurals.settings_every_hours, s.checkIntervalHours, s.checkIntervalHours), style = MaterialTheme.typography.bodySmall, color = Tokens.colors.muted)
            }
        }
        SwitchRow(stringResource(R.string.settings_unmetered), stringResource(R.string.settings_unmetered_help), s.unmeteredOnly, viewModel::setUnmetered)
        SwitchRow(stringResource(R.string.rule_auto), stringResource(R.string.rule_auto_help), s.autoUpdate, viewModel::setAutoUpdate)
        SwitchRow(stringResource(R.string.settings_beta), stringResource(R.string.settings_beta_help), s.betaByDefault, viewModel::setBeta)
        SwitchRow(
            stringResource(R.string.settings_alerts),
            stringResource(if (alertsOn) R.string.settings_alerts_on else R.string.settings_alerts_help),
            alertsOn,
            { on ->
                if (on && android.os.Build.VERSION.SDK_INT >= 33) askAlerts.launch(Manifest.permission.POST_NOTIFICATIONS) else openNotificationSettings(context)
            },
        )

        SectionHeader(stringResource(R.string.settings_look))
        Column(Modifier.selectableGroup()) {
            for (t in ThemeChoice.entries) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = s.theme == t, role = Role.RadioButton) { viewModel.setTheme(t) }.padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected = s.theme == t, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Tokens.colors.ember))
                    Text(stringResource(themeRes(t)), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }

        SectionHeader(stringResource(R.string.settings_sources))
        NavRow(stringResource(R.string.settings_sources_row), stringResource(R.string.settings_sources_help), onSources)

        SectionHeader(stringResource(R.string.settings_your_apps))
        NavRow(stringResource(R.string.settings_obtainium), stringResource(R.string.settings_obtainium_help), onObtainium)
        NavRow(stringResource(R.string.settings_adopt), stringResource(R.string.settings_adopt_help), onAdopt)
        NavRow(stringResource(R.string.settings_backup), stringResource(R.string.settings_backup_help)) { save.launch(Backup.fileName(System.currentTimeMillis())) }
        NavRow(stringResource(R.string.settings_restore), stringResource(R.string.settings_restore_help)) { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }

        SectionHeader(stringResource(R.string.settings_help))
        NavRow(stringResource(R.string.settings_tutorial), null) { viewModel.showTutorialAgain(onTutorial) }
        NavRow(stringResource(R.string.settings_about), stringResource(R.string.settings_version, BuildConfig.VERSION_NAME)) { about = true }
    }

    if (intervalDialog) {
        AlertDialog(
            onDismissRequest = { intervalDialog = false },
            title = { Text(stringResource(R.string.settings_interval)) },
            text = {
                Column(Modifier.selectableGroup()) {
                    for (h in INTERVALS) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = h == s.checkIntervalHours, role = Role.RadioButton) {
                                viewModel.setInterval(h)
                                intervalDialog = false
                            },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = h == s.checkIntervalHours, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Tokens.colors.ember))
                            Text(pluralStringResource(R.plurals.settings_every_hours, h, h))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { intervalDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (about) AboutDialog { about = false }
    result?.let { r ->
        AlertDialog(
            onDismissRequest = viewModel::resultShown,
            title = { Text(stringResource(if (r is BackupResult.Saved) R.string.settings_backup else R.string.settings_restore)) },
            text = {
                Text(
                    when (r) {
                        BackupResult.Saved -> stringResource(R.string.backup_saved)
                        BackupResult.Failed -> stringResource(R.string.backup_failed)
                        BackupResult.NotABackup -> stringResource(R.string.backup_not_a_backup)
                        is BackupResult.RestoredOk -> buildString {
                            append(pluralStringResource(R.plurals.backup_restored_apps, r.restored.apps, r.restored.apps))
                            if (r.restored.signerDiffers.isNotEmpty()) {
                                append("\n\n").append(stringResource(R.string.backup_signer_differs, r.restored.signerDiffers.joinToString()))
                            }
                        }
                    },
                )
            },
            confirmButton = { TextButton(onClick = viewModel::resultShown) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun NavRow(title: String, help: String?, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (help != null) Text(help, style = MaterialTheme.typography.bodySmall, color = Tokens.colors.muted)
    }
}

private fun themeRes(t: ThemeChoice) = when (t) {
    ThemeChoice.SYSTEM -> R.string.settings_theme_system
    ThemeChoice.LIGHT -> R.string.settings_theme_light
    ThemeChoice.DARK -> R.string.settings_theme_dark
}

private fun openNotificationSettings(context: android.content.Context) {
    val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: android.content.ActivityNotFoundException) {
    }
}

/** Version and licences: every library and font in the app, and its licence. */
@Composable
private fun AboutDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_about)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.about_body, BuildConfig.VERSION_NAME))
                for (line in LICENCES) Text(line, style = MaterialTheme.typography.bodySmall, color = Tokens.colors.muted)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

private val LICENCES = listOf(
    "AndroidX (Compose, Core, Activity, Lifecycle, Navigation, Room, DataStore, WorkManager, CameraX) · Apache License 2.0",
    "Kotlin, kotlinx.coroutines, kotlinx.serialization · Apache License 2.0",
    "OkHttp, Okio · Apache License 2.0",
    "apksig · Apache License 2.0",
    "ZXing core · Apache License 2.0",
    "Inter, Space Grotesk · SIL Open Font License 1.1",
)
