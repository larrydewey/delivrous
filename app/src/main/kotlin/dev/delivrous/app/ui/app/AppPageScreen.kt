package dev.delivrous.app.ui.app

import android.content.ActivityNotFoundException
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.delivrous.app.R
import dev.delivrous.app.ui.components.AppTile
import dev.delivrous.app.ui.components.LinkButton
import dev.delivrous.app.ui.components.PrimaryButton
import dev.delivrous.app.ui.components.SecondaryButton
import dev.delivrous.app.ui.components.SectionHeader
import dev.delivrous.app.ui.components.SwitchRow
import dev.delivrous.app.ui.components.TipCard
import dev.delivrous.app.ui.icons.LineIcons
import dev.delivrous.app.ui.problemText
import dev.delivrous.app.ui.theme.Tokens
import dev.delivrous.core.data.db.AppEntity
import dev.delivrous.core.model.CertDigest
import dev.delivrous.core.model.Release
import dev.delivrous.core.model.SourceKind
import dev.delivrous.engine.work.UpdateChecker
import java.text.DateFormat
import java.util.Date

/** design/screens/AppPage.dc.html: status, actions, the trust panel and the version list. */
@Composable
fun AppPageScreen(viewModel: AppPageViewModel, sourceLabel: String, onBack: () -> Unit, now: () -> Long = System::currentTimeMillis) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val app = state.app
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val launch = app?.let { context.packageManager.getLaunchIntentForPackage(it.packageName) }
    val installedText = state.result.let { r -> if (r is PageResult.Installed && app != null) stringResource(R.string.app_page_installed, app.name) else null }
    val stoppedText = (state.result as? PageResult.Stopped)?.let { problemText(it.problem) }
    val openLabel = stringResource(R.string.app_page_open)
    LaunchedEffect(state.result) {
        val text = installedText ?: stoppedText ?: return@LaunchedEffect
        val action = if (installedText != null && launch != null) openLabel else null
        val r = snackbar.showSnackbar(text, actionLabel = action, withDismissAction = action == null)
        if (r == androidx.compose.material3.SnackbarResult.ActionPerformed && launch != null) {
            try {
                context.startActivity(launch)
            } catch (_: ActivityNotFoundException) {
            }
        }
        viewModel.resultShown()
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(LineIcons.Back, contentDescription = stringResource(R.string.back)) }
                Box(Modifier.weight(1f))
                if (app != null) MoreMenu(app, state, viewModel, onUnfollowed = onBack)
            }
            if (app == null) return@Column
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                AppTile(app.name, app.packageName)
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(app.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    StatusLine(app, state)
                }
            }
            state.progress?.let { p ->
                LinearProgressIndicator(
                    progress = { p.fraction },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    color = Tokens.colors.ember,
                    trackColor = Tokens.colors.bone,
                    strokeCap = StrokeCap.Round,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (launch != null) {
                    PrimaryButton(openLabel, onClick = {
                        try {
                            context.startActivity(launch)
                        } catch (_: ActivityNotFoundException) {
                        }
                    })
                }
                val busy = state.checking || state.progress != null
                val checkText = when {
                    !state.installed -> stringResource(R.string.app_page_install)
                    state.hasUpdate -> stringResource(R.string.app_page_update, app.latestVersionName.orEmpty())
                    state.checking -> stringResource(R.string.app_page_checking)
                    else -> stringResource(R.string.app_page_check_now)
                }
                if (launch == null && (state.hasUpdate || !state.installed)) {
                    PrimaryButton(checkText, viewModel::checkNow, enabled = !busy)
                } else {
                    SecondaryButton(checkText, viewModel::checkNow, enabled = !busy)
                }
                if (state.installed) {
                    val held = app.heldAtVersion != null
                    SecondaryButton(stringResource(if (held) R.string.app_page_release_hold else R.string.app_page_hold), { viewModel.setHeld(!held) })
                }
            }
            if (state.showTrustTip) TipCard(stringResource(R.string.tip_trust_panel), viewModel::dismissTrustTip)
            Trust(app, state, sourceLabel)
            VersionList(app, state, now(), onReinstall = viewModel::reinstall)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
    state.confirmOlder?.let { r ->
        AlertDialog(
            onDismissRequest = viewModel::cancelOlder,
            title = { Text(stringResource(R.string.app_page_older_title, r.versionName)) },
            text = { Text(stringResource(R.string.app_page_older_body, app?.name.orEmpty())) },
            confirmButton = { TextButton(onClick = { viewModel.reinstall(r, older = true) }) { Text(stringResource(R.string.app_page_older_confirm), color = Tokens.colors.ember) } },
            dismissButton = { TextButton(onClick = viewModel::cancelOlder) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun StatusLine(app: AppEntity, state: AppPageState) {
    val c = Tokens.colors
    val (icon, color, text) = when {
        !state.installed -> Triple(LineIcons.Info, c.muted, stringResource(R.string.app_page_not_installed))
        app.heldAtVersion != null -> Triple(LineIcons.Pause, c.warn, stringResource(R.string.app_page_held, app.installedVersionName.orEmpty()))
        state.hasUpdate -> Triple(LineIcons.Updates, c.ember, stringResource(R.string.app_page_update_ready, app.installedVersionName.orEmpty(), app.latestVersionName.orEmpty()))
        app.trackOnly -> Triple(LineIcons.Info, c.muted, stringResource(R.string.app_page_track_only, app.installedVersionName.orEmpty()))
        else -> Triple(LineIcons.Check, c.good, stringResource(R.string.app_page_up_to_date, app.installedVersionName.orEmpty()))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (color == c.good) c.good else c.muted)
    }
}

@Composable
private fun MoreMenu(app: AppEntity, state: AppPageState, viewModel: AppPageViewModel, onUnfollowed: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var unfollow by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(LineIcons.More, contentDescription = stringResource(R.string.app_page_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.app_page_rules)) }, onClick = {
                open = false
                settings = true
            })
            if (state.hasUpdate) {
                DropdownMenuItem(text = { Text(stringResource(R.string.app_page_skip, app.latestVersionName.orEmpty())) }, onClick = {
                    open = false
                    viewModel.skipLatest()
                })
            }
            if (app.skippedVersion != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.app_page_unskip, app.skippedVersion.orEmpty())) }, onClick = {
                    open = false
                    viewModel.unskip()
                })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.app_page_unfollow), color = Tokens.colors.bad) }, onClick = {
                open = false
                unfollow = true
            })
        }
    }
    if (settings) {
        AlertDialog(
            onDismissRequest = { settings = false },
            title = { Text(stringResource(R.string.app_page_rules)) },
            text = {
                Column {
                    SwitchRow(stringResource(R.string.rule_beta), stringResource(R.string.rule_beta_help), app.betaBuilds, viewModel::setBeta)
                    SwitchRow(stringResource(R.string.rule_alerts), stringResource(R.string.rule_alerts_help), app.alerts, viewModel::setAlerts)
                    SwitchRow(stringResource(R.string.rule_auto), stringResource(R.string.rule_auto_help), app.autoUpdate && !app.trackOnly, viewModel::setAutoUpdate, enabled = !app.trackOnly)
                    SwitchRow(stringResource(R.string.rule_track_only), stringResource(R.string.rule_track_only_help), app.trackOnly, viewModel::setTrackOnly)
                }
            },
            confirmButton = { TextButton(onClick = { settings = false }) { Text(stringResource(R.string.done)) } },
        )
    }
    if (unfollow) {
        AlertDialog(
            onDismissRequest = { unfollow = false },
            title = { Text(stringResource(R.string.app_page_unfollow_title, app.name)) },
            text = { Text(stringResource(R.string.app_page_unfollow_body)) },
            confirmButton = {
                TextButton(onClick = {
                    unfollow = false
                    viewModel.unfollow(onUnfollowed)
                }) { Text(stringResource(R.string.app_page_unfollow), color = Tokens.colors.bad) }
            },
            dismissButton = { TextButton(onClick = { unfollow = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Trust(app: AppEntity, state: AppPageState, sourceLabel: String) {
    val c = Tokens.colors
    SectionHeader(stringResource(R.string.app_page_trust))
    var fingerprint by rememberSaveable { mutableStateOf(false) }
    val pin = state.pins.firstOrNull()
    val cn = pin?.commonName
    val pinnedOn = pin?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it.pinnedAt)) }
    val shown = stringResource(R.string.app_page_fingerprint_shown)
    val hidden = stringResource(R.string.app_page_fingerprint_hidden)
    TrustRow(
        LineIcons.Shield,
        if (pin != null) c.good else c.muted,
        if (cn != null) stringResource(R.string.app_page_signed_by, cn) else stringResource(R.string.app_page_signed_unnamed),
        buildString {
            if (pinnedOn != null) append(stringResource(R.string.app_page_pinned, pinnedOn))
            if (fingerprint) state.pins.forEach { p -> append("\n").append(CertDigest.parse(p.certSha256)?.fingerprint().orEmpty()) }
        },
        Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.app_page_show_fingerprint)) { fingerprint = !fingerprint }
            .semantics { stateDescription = if (fingerprint) shown else hidden },
    )
    val sha = app.lastVerifiedSha256
    TrustRow(
        LineIcons.Digest,
        if (sha != null) c.good else c.muted,
        stringResource(if (sha != null) R.string.app_page_sha_matched else R.string.app_page_sha_none),
        if (sha != null) sha.take(8) + "…" + sha.takeLast(4) + " · " + app.lastVerifiedVersion.orEmpty() else stringResource(R.string.app_page_sha_none_detail),
    )
    val track = stringResource(if (app.betaBuilds) R.string.app_page_beta_too else R.string.app_page_stable_only)
    val path = when (state.source?.kind) {
        SourceKind.FDROID, null -> null
        else -> state.source.baseUrl.removePrefix("https://") + "/" + (if (state.source.kind == SourceKind.GNEIST) "r/" else "") + app.refPath
    }
    TrustRow(
        LineIcons.Source,
        c.muted,
        sourceLabel,
        listOfNotNull(path, app.buildChoice?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.app_page_build, it) }, track).joinToString(" · "),
    )
}

@Composable
private fun TrustRow(icon: ImageVector, tint: Color, title: String, detail: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 10.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = Tokens.colors.muted)
        }
    }
}

@Composable
private fun VersionList(app: AppEntity, state: AppPageState, now: Long, onReinstall: (Release, Boolean) -> Unit) {
    val c = Tokens.colors
    SectionHeader(stringResource(R.string.app_page_versions))
    when (val v = state.versions) {
        Versions.Loading -> Text(stringResource(R.string.app_page_versions_loading), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = c.muted)
        Versions.Failed -> Text(stringResource(R.string.app_page_versions_failed), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = c.muted)
        is Versions.Loaded -> Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            val installed = app.installedVersionName?.let(UpdateChecker::normalise)
            for ((i, r) in v.releases.take(15).withIndex()) {
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = c.bone)
                val current = installed != null && UpdateChecker.normalise(r.versionName) == installed
                val order = installed?.let { VersionOrder.compare(r.versionName, it) } ?: 1
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                        Text(r.versionName, style = MaterialTheme.typography.titleSmall)
                        val ago = DateUtils.getRelativeTimeSpanString(r.publishedAtEpochMs, now, DateUtils.DAY_IN_MILLIS).toString()
                        val parts = listOfNotNull(ago, stringResource(R.string.app_page_beta).takeIf { r.isBeta }, stringResource(R.string.app_page_installed_tag).takeIf { current })
                        Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = c.muted)
                    }
                    when {
                        current -> Text(stringResource(R.string.app_page_current), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge, color = c.good)
                        state.progress != null -> Unit
                        order < 0 -> LinkButton(stringResource(R.string.app_page_reinstall), { onReinstall(r, true) })
                        else -> LinkButton(stringResource(if (state.installed) R.string.app_page_install_this else R.string.app_page_install), { onReinstall(r, false) })
                    }
                }
            }
        }
    }
}

/** Orders versions by their numbers, so the page can tell an older release from a newer one. */
object VersionOrder {
    fun compare(a: String, b: String): Int {
        val x = numbers(a)
        val y = numbers(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    private fun numbers(v: String) = Regex("""\d+""").findAll(UpdateChecker.normalise(v).substringBefore('-').substringBefore('+')).map { it.value.toLongOrNull() ?: 0L }.toList()
}
