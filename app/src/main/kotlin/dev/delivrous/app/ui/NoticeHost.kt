package dev.delivrous.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.delivrous.app.R
import dev.delivrous.app.data.Delivery
import dev.delivrous.app.data.Notice
import dev.delivrous.app.ui.theme.Tokens
import dev.delivrous.core.model.Signer
import kotlinx.coroutines.launch

/** Shows what [Delivery] reports from background installs: prompts, stops and the signer stop. */
@Composable
fun NoticeHost(delivery: Delivery, snackbar: SnackbarHostState, showSignerTip: Boolean = false, onSignerTipSeen: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf<Notice?>(null) }
    var uninstalling by remember { mutableStateOf<Notice.SignerChanged?>(null) }
    val uninstalledText = uninstalling?.let { stringResource(R.string.signer_uninstalled, it.app) }
    val uninstall = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val n = uninstalling ?: return@rememberLauncherForActivityResult
        scope.launch {
            if (delivery.forgetIfUninstalled(n.packageName) && uninstalledText != null) snackbar.showSnackbar(uninstalledText)
            uninstalling = null
        }
    }
    val updatedFormat = stringResource(R.string.updated_notice)
    LaunchedEffect(delivery) {
        delivery.notices.collect { n ->
            when (n) {
                is Notice.Confirm -> try {
                    context.startActivity(n.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    // Nothing can show Android's prompt; the install stays pending and fails on its own.
                }
                is Notice.Installed -> launch { snackbar.showSnackbar(updatedFormat.format(n.app, n.version)) }
                else -> shown = n
            }
        }
    }
    when (val n = shown) {
        is Notice.Stopped -> AlertDialog(
            onDismissRequest = { shown = null },
            title = { Text(stringResource(R.string.problem_title, n.app)) },
            text = { Text(problemText(n.problem)) },
            confirmButton = { TextButton(onClick = { shown = null }) { Text(stringResource(R.string.ok)) } },
        )
        Notice.NeedsInstallPermission -> AlertDialog(
            onDismissRequest = { shown = null },
            title = { Text(stringResource(R.string.install_permission_title)) },
            text = { Text(stringResource(R.string.install_permission_body)) },
            confirmButton = {
                TextButton(onClick = {
                    shown = null
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text(stringResource(R.string.install_permission_open), color = Tokens.colors.ember) }
            },
            dismissButton = { TextButton(onClick = { shown = null }) { Text(stringResource(R.string.cancel)) } },
        )
        is Notice.SignerChanged -> SignerStop(
            n,
            // Kept for as long as this stop is open, though marking it seen turns the setting off.
            tip = remember(n) { showSignerTip },
            onKeep = {
                shown = null
                scope.launch { delivery.skip(n.packageName, n.version) }
            },
            onCheck = n.releasePage?.let { url ->
                {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: ActivityNotFoundException) {
                    }
                }
            },
            onUninstall = {
                shown = null
                uninstalling = n
                uninstall.launch(Intent(Intent.ACTION_DELETE, "package:${n.packageName}".toUri()))
            },
            onDismiss = { shown = null },
        )
        else -> Unit
    }
    // The tip explains what a signer is the first time a signer stop appears, then never again.
    if (shown is Notice.SignerChanged && showSignerTip) {
        LaunchedEffect(Unit) { onSignerTipSeen() }
    }
}

/** design/screens/SignerStop.dc.html: the install stopped because the key changed. No override, only the user's choice to uninstall. */
@Composable
private fun SignerStop(n: Notice.SignerChanged, tip: Boolean, onKeep: () -> Unit, onCheck: (() -> Unit)?, onUninstall: () -> Unit, onDismiss: () -> Unit) {
    val c = Tokens.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.signer_title), color = c.bad) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.signer_headline, n.app, n.version), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(stringResource(R.string.signer_body), style = MaterialTheme.typography.bodyMedium)
                if (tip) Text(stringResource(R.string.tip_signer_stop), style = MaterialTheme.typography.bodySmall, color = c.muted)
                KeyBlock(stringResource(R.string.signer_installed, n.installedVersion.orEmpty()), n.pinned, known = true)
                KeyBlock(stringResource(R.string.signer_this_release, n.version), n.found, known = false)
                Text(stringResource(R.string.signer_uninstall_note, n.app), style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth()) {
                TextButton(onClick = onKeep, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.signer_keep, n.installedVersion.orEmpty()), color = c.ember)
                }
                if (onCheck != null) {
                    TextButton(onClick = onCheck, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.signer_check))
                    }
                }
                TextButton(onClick = onUninstall, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.signer_uninstall), color = c.bad)
                }
            }
        },
    )
}

@Composable
private fun KeyBlock(title: String, signers: List<Signer>, known: Boolean) {
    val s = signers.firstOrNull()
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = Tokens.colors.muted)
        Text(
            when {
                known && s?.commonName != null -> stringResource(R.string.signer_key_of, s.commonName!!)
                known -> stringResource(R.string.add_signed_by_unknown)
                else -> stringResource(R.string.signer_unseen)
            },
            style = MaterialTheme.typography.titleSmall,
        )
        if (s != null) Text(s.digest.shortFingerprint(), style = MaterialTheme.typography.bodySmall)
    }
}
