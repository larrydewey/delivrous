package dev.delivrous.app.ui.onboarding

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.delivrous.app.R
import dev.delivrous.app.data.Delivery
import dev.delivrous.app.data.MoveState
import dev.delivrous.app.data.ObtainiumApp
import dev.delivrous.app.data.ObtainiumImport
import dev.delivrous.app.data.ObtainiumMapping
import dev.delivrous.app.data.Outcome
import dev.delivrous.app.data.SourceNeed
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.data.Takeover
import dev.delivrous.app.ui.components.Card
import dev.delivrous.app.ui.components.LinkButton
import dev.delivrous.app.ui.components.PrimaryButton
import dev.delivrous.app.ui.components.ScreenHeader
import dev.delivrous.app.ui.components.SecondaryButton
import dev.delivrous.app.ui.problemText
import dev.delivrous.app.ui.theme.Tokens
import dev.delivrous.core.model.InstalledPackage
import dev.delivrous.sources.api.Origins
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MoveRow(val packageName: String, val name: String, val source: String?, val state: MoveState)

sealed interface MigratePhase {
    data object Pick : MigratePhase

    data object NotAnExport : MigratePhase

    data class Confirm(val plan: List<ObtainiumMapping>, val adds: List<String>) : MigratePhase

    data class Moving(val rows: List<MoveRow>, val checked: Boolean) : MigratePhase
}

class MigrateViewModel(
    private val takeover: Takeover,
    private val delivery: Delivery,
    private val readText: suspend (Uri) -> String?,
    /** Apps on the phone whose installer of record is Obtainium, to catch any an old export misses. */
    private val fromObtainium: () -> List<Pair<InstalledPackage, String>>,
    initial: List<ObtainiumApp>?,
) : ViewModel() {
    private val _phase = MutableStateFlow<MigratePhase>(MigratePhase.Pick)
    val phase: StateFlow<MigratePhase> = _phase

    init {
        if (initial != null) viewModelScope.launch { plan(initial) }
    }

    fun open(uri: Uri) = viewModelScope.launch {
        val text = readText(uri)
        val apps = text?.let { runCatching { ObtainiumImport.parse(it) }.getOrNull() }
        if (apps.isNullOrEmpty()) _phase.value = MigratePhase.NotAnExport else plan(apps)
    }

    private suspend fun plan(apps: List<ObtainiumApp>) {
        val known = apps.map { it.packageName }.toSet()
        val missed = fromObtainium().filter { it.first.packageName !in known }.map { (p, label) ->
            ObtainiumApp(p.packageName, "", label, p.versionName, null, false, false, null, false, false, false)
        }
        val plan = takeover.plan(apps) + missed.map { ObtainiumMapping.NeedsSource(it, ObtainiumMapping.Reason.NOT_IN_EXPORT) }
        val adds = takeover.missingSources(plan).map(::needName).distinct()
        _phase.value = MigratePhase.Confirm(plan, adds)
    }

    fun start() {
        val confirm = _phase.value as? MigratePhase.Confirm ?: return
        val rows = confirm.plan.map { MoveRow(it.app.packageName, it.app.name, (it as? ObtainiumMapping.Mapped)?.need?.let(::needName), MoveState.Checking) }
        _phase.value = MigratePhase.Moving(rows, checked = false)
        viewModelScope.launch {
            for (m in confirm.plan) set(m.app.packageName, takeover.take(m))
            _phase.update { (it as? MigratePhase.Moving)?.copy(checked = true) ?: it }
        }
    }

    /** Hands over the next app: Android asks once; the version on the phone is reinstalled, so nothing is lost. */
    fun handOverNext() {
        val moving = _phase.value as? MigratePhase.Moving ?: return
        if (moving.rows.any { it.state == MoveState.HandingOver }) return
        val next = moving.rows.firstOrNull { it.state == MoveState.Ready } ?: return
        set(next.packageName, MoveState.HandingOver)
        viewModelScope.launch {
            val s = when (val r = delivery.handOver(next.packageName)) {
                is Delivery.Attempt.Failed -> MoveState.Failed(r.problem)
                is Delivery.Attempt.Done -> when (val o = r.outcome) {
                    is Outcome.Installed -> MoveState.HandedOver
                    is Outcome.Stopped -> MoveState.Failed(o.problem)
                    is Outcome.SignerChanged -> MoveState.DifferentSigner(o.found.map { it.digest })
                    Outcome.WaitingForYou -> MoveState.Ready
                }
            }
            set(next.packageName, s)
        }
    }

    /** Puts a failed hand-over back in line. */
    fun retry(packageName: String) = set(packageName, MoveState.Ready)

    private fun set(packageName: String, state: MoveState) = _phase.update { p ->
        if (p !is MigratePhase.Moving) p else p.copy(rows = p.rows.map { if (it.packageName == packageName) it.copy(state = state) else it })
    }

    companion object {
        fun needName(n: SourceNeed): String = when (n) {
            SourceNeed.GitHub -> "GitHub"
            is SourceNeed.Forgejo -> if (n.origin == SourcesRepository.CODEBERG) "Codeberg" else n.origin.removePrefix("https://")
            is SourceNeed.GitLab -> if (n.origin == SourcesRepository.GITLAB) "GitLab" else n.origin.removePrefix("https://")
            is SourceNeed.Fdroid -> n.known?.title ?: Origins.hostOf(n.address).orEmpty()
        }
    }
}

/** design/screens/Migrate.dc.html: move over from Obtainium, then hand each app's updates over. */
@Composable
fun MigrateScreen(viewModel: MigrateViewModel, obtainiumPackage: String?, onBack: () -> Unit, onFindSource: () -> Unit, onAddLink: (String) -> Unit) {
    val phase by viewModel.phase.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::open) }
    val c = Tokens.colors
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.migrate_title), onBack)
        when (val p = phase) {
            MigratePhase.Pick, MigratePhase.NotAnExport -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.migrate_intro), style = MaterialTheme.typography.bodyLarge)
                if (p == MigratePhase.NotAnExport) Text(stringResource(R.string.migrate_not_export), color = c.bad, style = MaterialTheme.typography.bodyMedium)
                PrimaryButton(stringResource(R.string.migrate_pick), { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, Modifier.fillMaxWidth())
            }
            is MigratePhase.Confirm -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val n = p.plan.size
                Text(pluralStringResource(R.plurals.migrate_found, n, n), style = MaterialTheme.typography.titleMedium)
                if (p.adds.isNotEmpty()) Text(stringResource(R.string.migrate_adds, p.adds.joinToString()), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.migrate_nothing_installed), style = MaterialTheme.typography.bodyMedium, color = c.muted)
                PrimaryButton(stringResource(R.string.migrate_import), viewModel::start, Modifier.fillMaxWidth())
            }
            is MigratePhase.Moving -> Moving(p, viewModel, obtainiumPackage, onFindSource, onAddLink)
        }
    }
}

@Composable
private fun Moving(p: MigratePhase.Moving, viewModel: MigrateViewModel, obtainiumPackage: String?, onFindSource: () -> Unit, onAddLink: (String) -> Unit) {
    val c = Tokens.colors
    val context = LocalContext.current
    var why by rememberSaveable { mutableStateOf(false) }
    val takeable = p.rows.filter { it.state == MoveState.Ready || it.state == MoveState.HandingOver || it.state == MoveState.HandedOver || it.state is MoveState.Failed }
    val handed = p.rows.count { it.state == MoveState.HandedOver }
    val needSource = p.rows.filter { it.state is MoveState.NeedsSource }
    val otherSigner = p.rows.filter { it.state is MoveState.DifferentSigner }
    val notHere = p.rows.filter { it.state is MoveState.NotInstalled }
    val next = p.rows.firstOrNull { it.state == MoveState.Ready }
    val handingOver = p.rows.any { it.state == MoveState.HandingOver }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "steps") { Steps(imported = true, checked = p.checked, takenOver = p.checked && next == null && !handingOver) }
        item(key = "card") {
            Card(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                when {
                    !p.checked -> {
                        val done = p.rows.count { it.state != MoveState.Checking }
                        Text(stringResource(R.string.migrate_checking, done, p.rows.size), style = MaterialTheme.typography.titleSmall)
                        LinearProgressIndicator(progress = { done / p.rows.size.coerceAtLeast(1).toFloat() }, Modifier.fillMaxWidth(), color = c.ember, trackColor = c.bone, gapSize = 0.dp, drawStopIndicator = {})
                    }
                    next != null || handingOver -> {
                        Text(pluralStringResource(R.plurals.migrate_handed_over, takeable.size, handed, takeable.size), style = MaterialTheme.typography.titleSmall)
                        Box(Modifier.fillMaxWidth().height(8.dp).background(c.bone, RoundedCornerShape(4.dp))) {
                            Box(Modifier.fillMaxWidth(handed / takeable.size.coerceAtLeast(1).toFloat()).height(8.dp).background(c.spark, RoundedCornerShape(4.dp)))
                        }
                        Text(stringResource(R.string.migrate_handover_body), style = MaterialTheme.typography.bodySmall, color = c.muted)
                        PrimaryButton(
                            if (handingOver) stringResource(R.string.migrate_handing_over) else stringResource(R.string.migrate_confirm_next, next?.name.orEmpty()),
                            viewModel::handOverNext,
                            Modifier.fillMaxWidth(),
                            enabled = !handingOver,
                        )
                    }
                    takeable.isNotEmpty() && takeable.all { it.state == MoveState.HandedOver } -> {
                        Text(pluralStringResource(R.plurals.migrate_all_done, handed, handed), style = MaterialTheme.typography.titleSmall, color = c.good)
                        Text(stringResource(R.string.migrate_retire), style = MaterialTheme.typography.bodySmall, color = c.muted)
                        if (obtainiumPackage != null) {
                            SecondaryButton(stringResource(R.string.migrate_uninstall_obtainium), {
                                try {
                                    context.startActivity(Intent(Intent.ACTION_DELETE, "package:$obtainiumPackage".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                } catch (_: ActivityNotFoundException) {
                                }
                            }, Modifier.fillMaxWidth())
                        }
                    }
                    else -> Text(stringResource(R.string.migrate_none_to_take), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        items(takeable, key = { "t-" + it.packageName }) { row ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(row.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        (row.state as? MoveState.Failed)?.let { problemText(it.problem) } ?: stringResource(R.string.migrate_same_signer, row.source.orEmpty()),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (row.state is MoveState.Failed) c.bad else c.muted,
                    )
                }
                when (row.state) {
                    is MoveState.Failed -> LinkButton(stringResource(R.string.updates_retry), { viewModel.retry(row.packageName) })
                    else -> Badge(row.state == MoveState.HandedOver, stringResource(if (row.state == MoveState.HandedOver) R.string.migrate_badge_done else R.string.migrate_badge_waiting))
                }
            }
        }
        if (needSource.isNotEmpty()) {
            item(key = "need") {
                Group(pluralStringResource(R.plurals.migrate_need_source, needSource.size, needSource.size), needSource.joinToString { it.name }, stringResource(R.string.migrate_find), onFindSource)
            }
        }
        if (otherSigner.isNotEmpty()) {
            item(key = "signer") {
                Group(pluralStringResource(R.plurals.migrate_other_signer, otherSigner.size, otherSigner.size), otherSigner.joinToString { it.name } + " · " + stringResource(R.string.migrate_held_back), stringResource(R.string.updates_why)) { why = true }
            }
        }
        if (notHere.isNotEmpty()) {
            item(key = "h-nothere") {
                Text(
                    pluralStringResource(R.plurals.migrate_not_here, notHere.size, notHere.size),
                    Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            items(notHere, key = { "x-" + it.packageName }) { row ->
                val link = (row.state as MoveState.NotInstalled).link
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(row.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    if (link != null) LinkButton(stringResource(R.string.migrate_add), { onAddLink(link) })
                }
            }
        }
    }
    if (why) {
        AlertDialog(
            onDismissRequest = { why = false },
            title = { Text(pluralStringResource(R.plurals.migrate_other_signer, otherSigner.size, otherSigner.size)) },
            text = { Text(stringResource(R.string.migrate_why_body)) },
            confirmButton = { TextButton(onClick = { why = false }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun Steps(imported: Boolean, checked: Boolean, takenOver: Boolean) {
    val c = Tokens.colors
    val done = stringResource(R.string.migrate_step_done)
    val notDone = stringResource(R.string.migrate_step_not_done)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, on) in listOf(R.string.migrate_step_imported to imported, R.string.migrate_step_checked to checked, R.string.migrate_step_take_over to takenOver)) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { stateDescription = if (on) done else notDone }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(if (on) c.good else c.bone, RoundedCornerShape(2.dp)))
                Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = if (on) c.ink else c.muted)
            }
        }
    }
}

@Composable
private fun Badge(done: Boolean, text: String) {
    val c = Tokens.colors
    Text(
        text,
        Modifier.background(if (done) c.good.copy(alpha = 0.14f) else c.bone, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = if (done) c.good else c.muted,
    )
}

@Composable
private fun Group(title: String, detail: String, action: String, onAction: () -> Unit) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = Tokens.colors.muted)
            }
            LinkButton(action, onAction)
        }
    }
}
