package dev.delivrous.app.ui.sources

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.delivrous.app.R
import dev.delivrous.app.data.SourcesRepository.AddForge
import dev.delivrous.app.ui.components.AppTile
import dev.delivrous.app.ui.components.SectionHeader
import dev.delivrous.app.ui.icons.LineIcons
import dev.delivrous.app.ui.theme.Tokens
import java.text.DateFormat
import java.util.Date

@Composable
fun SourcesScreen(
    viewModel: SourcesViewModel,
    onScanToken: (forgeOrigin: String) -> Unit,
    onAddRepo: (link: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message = state.message?.let { m ->
        if (m.count != null) pluralStringResource(m.id, m.count, m.count) else stringResource(m.id)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "header") {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.sources_title), Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                TextButton(onClick = viewModel::startAdding, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(LineIcons.Add, contentDescription = null, tint = Tokens.colors.ember)
                    Text(stringResource(R.string.sources_add), color = Tokens.colors.ember, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        if (state.loaded && state.forges.isEmpty() && state.others.isEmpty()) {
            item(key = "empty") {
                Text(
                    stringResource(R.string.sources_empty),
                    Modifier.padding(20.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Tokens.colors.muted,
                )
            }
        }
        for (card in state.forges) {
            item(key = "forge-${card.source.id}") {
                ForgeCardView(
                    card,
                    onScan = { onScanToken(card.source.baseUrl) },
                    onRemoveToken = { viewModel.removeToken(card) },
                    onRemoveForge = { viewModel.removeForge(card) },
                    tokenDate = card.token?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it.addedAtMs)) },
                )
            }
            if (card.repos.isNotEmpty()) {
                item(key = "repos-h-${card.source.id}") { SectionHeader(stringResource(R.string.sources_apps_on_forge)) }
                items(card.repos, key = { "repo-${card.source.id}-${it.summary.ref.path}" }) { row ->
                    RepoRowView(row, onAdd = { onAddRepo("${card.source.baseUrl}/r/${row.summary.ref.path}") })
                }
            }
        }
        if (state.others.isNotEmpty()) {
            item(key = "others-h") { SectionHeader(stringResource(R.string.sources_other)) }
            items(state.others, key = { "other-${it.id}" }) { s ->
                Text(s.name, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
    state.adding?.let { AddForgeDialog(it, viewModel) }
    if (message != null) {
        AlertDialog(
            onDismissRequest = viewModel::messageShown,
            confirmButton = { TextButton(onClick = viewModel::messageShown) { Text(stringResource(R.string.ok)) } },
            text = { Text(message) },
        )
    }
}

@Composable
private fun ForgeCardView(
    card: ForgeCard,
    onScan: () -> Unit,
    onRemoveToken: () -> Unit,
    onRemoveForge: () -> Unit,
    tokenDate: String?,
) {
    val c = Tokens.colors
    val host = card.source.baseUrl.removePrefix("https://")
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(c.surface)
            .border(1.dp, c.bone, MaterialTheme.shapes.large)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(stringResource(R.string.sources_your_forge), style = MaterialTheme.typography.titleMedium)
            Text("$host · ${statusText(card.status)}", style = MaterialTheme.typography.bodySmall, color = statusColor(card.status))
        }
        when (val s = card.status) {
            is ForgeStatus.NeedsNewerGneist -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(LineIcons.Warning, contentDescription = null, tint = c.warn)
                    Column {
                        Text(stringResource(R.string.sources_needs_newer), style = MaterialTheme.typography.titleSmall)
                        if (s.version.isNotBlank()) {
                            Text(stringResource(R.string.sources_needs_newer_detail, s.version), style = MaterialTheme.typography.bodySmall, color = c.muted)
                        }
                    }
                }
            }
            ForgeStatus.TokenRefused -> Text(stringResource(R.string.sources_token_refused), style = MaterialTheme.typography.bodySmall, color = c.bad)
            else -> Unit
        }
        if (card.token == null) {
            Text(stringResource(R.string.sources_forge_hint), style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(role = Role.Button, onClick = onScan)
                .background(c.selected)
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(LineIcons.Qr, contentDescription = null, tint = c.ember)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.sources_scan_token), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.sources_scan_token_detail), style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        }
        if (card.token != null && tokenDate != null) {
            val spoken = stringResource(R.string.sources_token_remove_spoken, host)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(LineIcons.Lock, contentDescription = null, tint = c.good)
                Text(
                    stringResource(R.string.sources_token_row, tokenDate),
                    Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onRemoveToken, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken }) {
                    Text(stringResource(R.string.sources_token_remove), color = c.bad)
                }
            }
        }
        val removeSpoken = stringResource(R.string.sources_remove_forge_spoken, host)
        TextButton(onClick = onRemoveForge, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = removeSpoken }) {
            Text(stringResource(R.string.sources_remove_forge), color = c.muted)
        }
    }
}

@Composable
private fun statusText(s: ForgeStatus): String = when (s) {
    ForgeStatus.Checking -> stringResource(R.string.sources_checking)
    is ForgeStatus.Ok -> if (s.privateCount > 0) {
        pluralStringResource(R.plurals.sources_public_part, s.publicCount, s.publicCount) + ", " +
            pluralStringResource(R.plurals.sources_private_part, s.privateCount, s.privateCount)
    } else {
        pluralStringResource(R.plurals.sources_public_count, s.publicCount, s.publicCount)
    }
    is ForgeStatus.NeedsNewerGneist -> stringResource(R.string.sources_needs_newer)
    ForgeStatus.Unreachable -> stringResource(R.string.sources_unreachable)
    ForgeStatus.TokenRefused -> stringResource(R.string.sources_token_needed)
}

@Composable
private fun statusColor(s: ForgeStatus) = when (s) {
    is ForgeStatus.Ok, ForgeStatus.Checking -> Tokens.colors.muted
    is ForgeStatus.NeedsNewerGneist -> Tokens.colors.warn
    ForgeStatus.Unreachable, ForgeStatus.TokenRefused -> Tokens.colors.bad
}

@Composable
private fun RepoRowView(row: RepoRow, onAdd: () -> Unit) {
    val c = Tokens.colors
    val s = row.summary
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppTile(s.name, s.ref.path)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(s.name, style = MaterialTheme.typography.titleSmall)
            val visibility = stringResource(if (s.isPrivate) R.string.sources_private else R.string.sources_public)
            Text(
                if (s.description.isBlank()) visibility else "$visibility · ${s.description}",
                style = MaterialTheme.typography.bodySmall,
                color = c.muted,
                maxLines = 2,
            )
        }
        if (row.following) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(LineIcons.Check, contentDescription = null, tint = c.good)
                Text(stringResource(R.string.sources_following), style = MaterialTheme.typography.labelLarge, color = c.good)
            }
        } else {
            val spoken = stringResource(R.string.sources_add_repo_spoken, s.name)
            OutlinedButton(
                onClick = onAdd,
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken },
                border = BorderStroke(1.dp, c.ember),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = c.ember),
                contentPadding = PaddingValues(horizontal = 14.dp),
            ) {
                Text(stringResource(R.string.sources_add_repo), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun AddForgeDialog(state: AddingState, viewModel: SourcesViewModel) {
    val error = when (val e = state.error) {
        null, is AddForge.Added -> null
        AddForge.NotAnAddress -> stringResource(R.string.add_source_not_address)
        AddForge.NotAForge -> stringResource(R.string.add_source_not_forge)
        is AddForge.AlreadyAdded -> stringResource(R.string.add_source_already)
        AddForge.Offline -> stringResource(R.string.add_source_offline)
        is AddForge.NeedsNewerGneist -> stringResource(R.string.sources_needs_newer) + ". " + stringResource(R.string.sources_needs_newer_detail, e.version)
    }
    AlertDialog(
        onDismissRequest = viewModel::cancelAdding,
        title = { Text(stringResource(R.string.add_source_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.input,
                    onValueChange = viewModel::setInput,
                    label = { Text(stringResource(R.string.add_source_field)) },
                    supportingText = { Text(error ?: stringResource(R.string.add_source_example)) },
                    isError = error != null,
                    singleLine = true,
                    enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                )
                if (state.busy) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.heightIn(max = 20.dp), strokeWidth = 2.dp, color = Tokens.colors.ember)
                        Text(stringResource(R.string.add_source_checking), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = viewModel::confirmAdding, enabled = !state.busy && state.input.isNotBlank()) {
                Text(stringResource(R.string.add_source_action), color = Tokens.colors.ember)
            }
        },
        dismissButton = { TextButton(onClick = viewModel::cancelAdding) { Text(stringResource(R.string.cancel)) } },
    )
}
