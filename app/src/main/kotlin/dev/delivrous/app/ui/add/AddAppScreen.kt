package dev.delivrous.app.ui.add

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.delivrous.app.R
import dev.delivrous.core.model.SourceKind
import dev.delivrous.app.ui.components.AppTile
import dev.delivrous.app.ui.icons.LineIcons
import dev.delivrous.app.ui.library.Step
import dev.delivrous.app.ui.problemText
import dev.delivrous.app.ui.theme.Tokens

@Composable
fun AddAppScreen(viewModel: AddAppViewModel, onBack: () -> Unit, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val c = Tokens.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(LineIcons.Back, contentDescription = stringResource(R.string.back)) }
            Text(stringResource(R.string.add_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        }
        val busy = state.phase is AddPhase.LookingUp || state.phase is AddPhase.Downloading || state.phase is AddPhase.Installing
        OutlinedTextField(
            value = state.link,
            onValueChange = viewModel::setLink,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            label = { Text(stringResource(R.string.add_link_field)) },
            supportingText = { Text(sourceLine(state.phase) ?: stringResource(R.string.add_link_example)) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { viewModel.lookUp() }),
        )
        // With a source to add, that is the one next step: no second button.
        val phase = state.phase
        if (phase is AddPhase.Idle || (phase is AddPhase.NotRecognised && phase.suggest == null)) {
            Button(
                onClick = viewModel::lookUp,
                enabled = state.link.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = c.ember, contentColor = c.onEmber),
                modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.add_look_up)) }
        }
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            when (val p = state.phase) {
                AddPhase.Idle -> Unit
                AddPhase.LookingUp -> Busy(stringResource(R.string.add_looking_up))
                is AddPhase.NotRecognised -> NotRecognised(p, viewModel)
                is AddPhase.Failed -> {
                    p.found?.let { Header(it, null) }
                    Message(LineIcons.Warning, c.bad, problemText(p.problem))
                }
                is AddPhase.Choose -> {
                    Header(p.found, null)
                    Chooser(p, viewModel)
                }
                is AddPhase.Downloading -> {
                    Header(p.found, null)
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.add_downloading), style = MaterialTheme.typography.bodyMedium)
                        Progress(p.fraction)
                    }
                }
                is AddPhase.Ready -> Preview(p, installing = null, onInstall = viewModel::install)
                is AddPhase.Installing -> Preview(p.ready, installing = p.progress.fraction to p.progress.step, onInstall = {})
                is AddPhase.Installed -> {
                    Message(LineIcons.Check, c.good, stringResource(R.string.add_installed, p.name, p.version))
                    Button(
                        onClick = onDone,
                        colors = ButtonDefaults.buttonColors(containerColor = c.ember, contentColor = c.onEmber),
                        modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.add_open_library)) }
                }
                is AddPhase.SignerChanged -> {
                    Header(p.ready.found, p.ready)
                    Message(LineIcons.Warning, c.bad, stringResource(R.string.signer_headline, p.ready.found.summary.name, p.ready.found.release.versionName))
                    Text(
                        stringResource(R.string.signer_body),
                        Modifier.padding(horizontal = 20.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.muted,
                    )
                }
            }
        }
    }
}

@Composable
private fun sourceLine(phase: AddPhase): String? {
    val found = when (phase) {
        is AddPhase.Ready -> phase.found
        is AddPhase.Installing -> phase.ready.found
        is AddPhase.Downloading -> phase.found
        is AddPhase.Choose -> phase.found
        else -> null
    } ?: return null
    val source = found.ref.source
    return when (source.kind) {
        SourceKind.GNEIST -> stringResource(if (found.summary.isPrivate) R.string.add_source_line_private else R.string.add_source_line_public)
        SourceKind.FDROID -> stringResource(R.string.add_source_line_repo, source.name)
        else -> stringResource(if (found.summary.isPrivate) R.string.add_source_line_forge_private else R.string.add_source_line_forge, source.name)
    }
}

@Composable
private fun Busy(text: String) {
    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Tokens.colors.ember)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Message(icon: ImageVector, tint: androidx.compose.ui.graphics.Color, text: String) {
    Row(Modifier.padding(20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, contentDescription = null, tint = tint)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NotRecognised(p: AddPhase.NotRecognised, viewModel: AddAppViewModel) {
    val c = Tokens.colors
    val known = p.suggest
    if (known == null) {
        Message(LineIcons.Warning, c.bad, stringResource(R.string.add_not_recognised))
        return
    }
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.add_suggest_source, known.title), style = MaterialTheme.typography.bodyMedium)
        if (p.failed) Text(stringResource(R.string.add_suggest_failed, known.title), style = MaterialTheme.typography.bodySmall, color = c.bad)
        if (p.adding) {
            Busy(stringResource(R.string.add_source_checking))
        } else {
            Button(
                onClick = viewModel::addSuggestedSource,
                colors = ButtonDefaults.buttonColors(containerColor = c.ember, contentColor = c.onEmber),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.add_suggest_action, known.title)) }
        }
    }
}

@Composable
private fun Progress(fraction: Float) {
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier.fillMaxWidth(),
        color = Tokens.colors.ember,
        trackColor = Tokens.colors.bone,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

/** Android release names for the "Android 12+" line. */
private fun androidVersion(sdk: Int): String = when (sdk) {
    31 -> "12"
    32 -> "12L"
    33 -> "13"
    34 -> "14"
    35 -> "15"
    36 -> "16"
    37 -> "17"
    else -> if (sdk > 37) "${sdk - 20}" else "12"
}

@Composable
private fun Header(found: Found, ready: AddPhase.Ready?) {
    val context = LocalContext.current
    val c = Tokens.colors
    val r = found.release
    Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        AppTile(found.summary.name, found.ref.path)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(found.summary.name, style = MaterialTheme.typography.titleLarge)
            val size = ready?.pkg?.sizeBytes ?: ready?.asset?.sizeBytes
            Text(
                if (ready != null && size != null) {
                    stringResource(R.string.add_version_line, r.versionName, Formatter.formatShortFileSize(context, size), androidVersion(ready.pkg.minSdk))
                } else {
                    if (r.tag.removePrefix("v").removePrefix("V") == r.versionName) {
                        stringResource(R.string.add_version_only, r.versionName)
                    } else {
                        stringResource(R.string.add_version_line_short, r.versionName, r.tag)
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = c.muted,
            )
            if (r.publishedAtEpochMs > 0) {
                val ago = DateUtils.getRelativeTimeSpanString(r.publishedAtEpochMs, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()
                Text(stringResource(R.string.add_released, ago.replaceFirstChar { it.lowercase() }), style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        }
    }
}

@Composable
private fun Preview(p: AddPhase.Ready, installing: Pair<Float, Step>?, onInstall: () -> Unit) {
    val c = Tokens.colors
    Header(p.found, p)
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(c.surface)
            .border(1.dp, c.bone, MaterialTheme.shapes.large)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val signer = p.pkg.signers.firstOrNull()
        TrustRow(
            LineIcons.Shield,
            signer?.commonName?.let { stringResource(R.string.add_signed_by, it) } ?: stringResource(R.string.add_signed_by_unknown),
            signer?.let {
                stringResource(if (p.alreadyPinned) R.string.add_pinned_already else R.string.add_pinned_on_install, it.digest.shortFingerprint())
            },
        )
        when (p.found.ref.source.kind) {
            SourceKind.FDROID -> TrustRow(LineIcons.Check, stringResource(R.string.add_digest_checked_index), stringResource(R.string.add_digest_checked_index_detail))
            SourceKind.GNEIST -> TrustRow(LineIcons.Check, stringResource(R.string.add_digest_checked), stringResource(R.string.add_digest_checked_detail))
            else -> TrustRow(LineIcons.Check, stringResource(R.string.add_digest_checked), stringResource(R.string.add_digest_checked_release))
        }
        TrustRow(LineIcons.Apps, stringResource(R.string.add_build_picked), p.asset.name)
    }
    if (p.found.release.notes.isNotBlank()) {
        Text(
            stringResource(R.string.add_whats_new),
            Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
        )
        Text(p.found.release.notes, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = c.muted)
    }
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (installing != null) {
            Progress(installing.first)
            Text(
                stringResource(if (installing.second == Step.INSTALLING) R.string.step_installing else R.string.step_checking_signer),
                style = MaterialTheme.typography.bodySmall,
                color = c.muted,
            )
        } else {
            Button(
                onClick = onInstall,
                colors = ButtonDefaults.buttonColors(containerColor = c.ember, contentColor = c.onEmber),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text(stringResource(R.string.add_install, p.found.summary.name), style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
private fun TrustRow(icon: ImageVector, title: String, detail: String?) {
    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, contentDescription = null, tint = Tokens.colors.good)
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Tokens.colors.muted)
        }
    }
}

@Composable
private fun Chooser(p: AddPhase.Choose, viewModel: AddAppViewModel) {
    val c = Tokens.colors
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.add_pick_build), Modifier.padding(horizontal = 4.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
        for (option in p.options) {
            val recommended = option.key == p.recommended
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .border(BorderStroke(1.dp, if (recommended) c.ember else c.bone), MaterialTheme.shapes.medium)
                    .selectable(selected = false, role = Role.RadioButton, onClick = { viewModel.choose(option) })
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = false, onClick = null, colors = RadioButtonDefaults.colors(unselectedColor = c.outlineStrong))
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(option.key, style = MaterialTheme.typography.titleSmall)
                    Text(option.asset.name, style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
                if (recommended) Text(stringResource(R.string.add_recommended), style = MaterialTheme.typography.labelMedium, color = c.ember)
            }
        }
    }
}
