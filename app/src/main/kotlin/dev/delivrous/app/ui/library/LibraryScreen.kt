package dev.delivrous.app.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.delivrous.app.R
import dev.delivrous.app.ui.components.AppTile
import dev.delivrous.app.ui.components.SectionHeader
import dev.delivrous.app.ui.components.TipCard
import dev.delivrous.app.ui.icons.LineIcons
import dev.delivrous.app.ui.theme.Tokens

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenSettings: () -> Unit,
    onAddApp: () -> Unit,
    onOpenApp: (String) -> Unit,
    showAddTip: Boolean = false,
    onDismissAddTip: () -> Unit = {},
    now: () -> Long = System::currentTimeMillis,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item(key = "header") {
                Header(state, viewModel::setSearching, viewModel::setQuery, onOpenSettings)
            }
            if (state.ready.isNotEmpty() || state.updating.isNotEmpty()) {
                item(key = "hero") {
                    Hero(state.ready.size, state.lastCheckedAtMs, now(), onUpdateAll = viewModel::updateAll)
                }
            }
            if (showAddTip) {
                item(key = "tip") { TipCard(stringResource(R.string.tip_library_add), onDismissAddTip) }
            }
            section(R.string.library_updating, "updating", state.updating) { UpdatingRow(it, onOpenApp) }
            section(R.string.library_ready, "ready", state.ready) { ReadyRow(it, onOpenApp, onUpdate = { viewModel.update(it.packageName) }) }
            section(R.string.library_not_installed, "notinstalled", state.notInstalled) {
                ReadyRow(it, onOpenApp, onUpdate = { viewModel.update(it.packageName) }, install = true)
            }
            section(R.string.library_up_to_date, "uptodate", state.upToDate) { UpToDateRow(it, onOpenApp) }
            if (state.isEmpty && state.query.isBlank()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.library_empty),
                        Modifier.padding(20.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Tokens.colors.muted,
                    )
                }
            }
            if (state.isEmpty && state.query.isNotBlank()) {
                item(key = "nomatch") {
                    Text(
                        stringResource(R.string.library_no_match, state.query.trim()),
                        Modifier.padding(20.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Tokens.colors.muted,
                    )
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = onAddApp,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            shape = RoundedCornerShape(18.dp),
            containerColor = Tokens.colors.ember,
            contentColor = Tokens.colors.onEmber,
            icon = { Icon(LineIcons.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.library_add_app), style = MaterialTheme.typography.labelLarge) },
        )
    }
}

private fun LazyListScope.section(title: Int, key: String, apps: List<LibraryApp>, row: @Composable (LibraryApp) -> Unit) {
    if (apps.isEmpty()) return
    item(key = "h-$key") { SectionHeader(stringResource(title), Modifier.animateItem()) }
    items(apps, key = { it.packageName }) { app ->
        // One key per app across sections, so a finished update visibly moves to "Up to date".
        Box(Modifier.animateItem()) { row(app) }
    }
}

@Composable
private fun Header(state: LibraryUiState, setSearching: (Boolean) -> Unit, setQuery: (String) -> Unit, onOpenSettings: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.app_name),
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineMedium,
            )
            IconButton(onClick = { setSearching(!state.searching) }) {
                Icon(
                    if (state.searching) LineIcons.Close else LineIcons.Search,
                    contentDescription = stringResource(if (state.searching) R.string.library_search_close else R.string.library_search),
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(LineIcons.Settings, contentDescription = stringResource(R.string.settings))
            }
        }
        if (state.searching) {
            OutlinedTextField(
                value = state.query,
                onValueChange = setQuery,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                singleLine = true,
                label = { Text(stringResource(R.string.library_search_label)) },
                shape = RoundedCornerShape(18.dp),
            )
        }
    }
}

@Composable
private fun Hero(readyCount: Int, lastCheckedAtMs: Long?, now: Long, onUpdateAll: () -> Unit) {
    val c = Tokens.colors
    // Side by side as in the mockup; stacked once large fonts would squeeze the text.
    val stacked = LocalDensity.current.fontScale > 1.3f
    val text: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (readyCount > 0) pluralStringResource(R.plurals.library_updates_ready, readyCount, readyCount) else stringResource(R.string.library_updating_now),
                style = MaterialTheme.typography.titleMedium,
                color = c.onHero,
            )
            Text(
                checkedText(lastCheckedAtMs, now) + " · " + stringResource(R.string.library_installs_quietly),
                style = MaterialTheme.typography.bodySmall,
                color = c.onHeroMuted,
            )
        }
    }
    val button: @Composable (Modifier) -> Unit = { m ->
        if (readyCount > 0) {
            Button(
                onClick = onUpdateAll,
                colors = ButtonDefaults.buttonColors(containerColor = c.spark, contentColor = if (c.isDark) c.paper else c.ink),
                modifier = m.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.library_update_all), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    val card = Modifier
        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)
        .fillMaxWidth()
        .clip(MaterialTheme.shapes.large)
        .background(c.hero)
        .padding(16.dp)
    if (stacked) {
        Column(card, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            text(Modifier)
            button(Modifier.fillMaxWidth())
        }
    } else {
        Row(card, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            text(Modifier.weight(1f))
            button(Modifier)
        }
    }
}

@Composable
private fun checkedText(lastCheckedAtMs: Long?, now: Long): String {
    if (lastCheckedAtMs == null) return stringResource(R.string.library_never_checked)
    val minutes = ((now - lastCheckedAtMs) / 60_000).toInt()
    return when {
        minutes < 1 -> stringResource(R.string.library_checked_now)
        minutes < 60 -> pluralStringResource(R.plurals.library_checked_minutes, minutes, minutes)
        else -> pluralStringResource(R.plurals.library_checked_hours, minutes / 60, minutes / 60)
    }
}

@Composable
private fun AppRow(app: LibraryApp, onOpen: (String) -> Unit, trailing: @Composable (() -> Unit)? = null, body: @Composable () -> Unit) {
    val openLabel = stringResource(R.string.library_open_page)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClickLabel = openLabel) { onOpen(app.packageName) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppTile(app.name, app.packageName)
        Box(Modifier.weight(1f).semantics(mergeDescendants = true) {}) { body() }
        trailing?.invoke()
    }
}

@Composable
private fun UpdatingRow(app: LibraryApp, onOpen: (String) -> Unit) {
    val status = app.status as AppStatus.Updating
    val c = Tokens.colors
    AppRow(app, onOpen) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row {
                Text(app.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(app.latestVersion, style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
            LinearProgressIndicator(
                progress = { status.progress },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = c.ember,
                trackColor = c.bone,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Text(stepText(status.step), style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}

@Composable
private fun stepText(step: Step): String = stringResource(
    when (step) {
        Step.DOWNLOADING -> R.string.step_downloading
        Step.CHECKING_SHA256 -> R.string.step_checking_sha256
        Step.CHECKING_SIGNER -> R.string.step_checking_signer
        Step.INSTALLING -> R.string.step_installing
    },
)

@Composable
private fun ReadyRow(app: LibraryApp, onOpen: (String) -> Unit, onUpdate: () -> Unit, install: Boolean = false) {
    val c = Tokens.colors
    val label = stringResource(if (install) R.string.library_install_app else R.string.library_update_app, app.name)
    AppRow(
        app,
        onOpen,
        trailing = {
            OutlinedButton(
                onClick = onUpdate,
                modifier = Modifier.semantics { contentDescription = label },
                border = BorderStroke(1.dp, c.ember),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = c.ember),
                contentPadding = PaddingValues(horizontal = 14.dp),
            ) {
                Text(stringResource(if (install) R.string.app_page_install else R.string.library_update), style = MaterialTheme.typography.labelLarge)
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(app.name, style = MaterialTheme.typography.titleSmall)
            val spoken = if (install) stringResource(R.string.library_not_installed_line, app.sourceLabel)
            else stringResource(R.string.library_version_change_spoken, app.installedVersion, app.latestVersion, app.sourceLabel)
            Text(
                if (install) spoken else stringResource(R.string.library_version_change, app.installedVersion, app.latestVersion, app.sourceLabel),
                modifier = Modifier.semantics { contentDescription = spoken },
                style = MaterialTheme.typography.bodySmall,
                color = c.muted,
            )
        }
    }
}

@Composable
private fun UpToDateRow(app: LibraryApp, onOpen: (String) -> Unit) {
    AppRow(app, onOpen) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(app.name, style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.library_version_source, app.installedVersion, app.sourceLabel),
                style = MaterialTheme.typography.bodySmall,
                color = Tokens.colors.muted,
            )
        }
    }
}
