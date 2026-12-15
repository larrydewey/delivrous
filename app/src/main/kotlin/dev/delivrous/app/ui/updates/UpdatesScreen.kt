package dev.delivrous.app.ui.updates

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.delivrous.app.R
import dev.delivrous.app.data.Attention
import dev.delivrous.app.data.Delivery
import dev.delivrous.app.data.Progress
import dev.delivrous.app.data.QueueState
import dev.delivrous.app.data.Waiting
import dev.delivrous.app.ui.components.AppTile
import dev.delivrous.app.ui.components.LinkButton
import dev.delivrous.app.ui.components.PrimaryButton
import dev.delivrous.app.ui.components.SectionHeader
import dev.delivrous.app.ui.icons.LineIcons
import dev.delivrous.app.ui.library.Step
import dev.delivrous.app.ui.problemText
import dev.delivrous.app.ui.theme.Tokens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class UpdatesState(val queue: QueueState = QueueState(), val progress: Map<String, Progress> = emptyMap(), val checking: Boolean = false)

class UpdatesViewModel(private val delivery: Delivery, private val checkAll: suspend () -> Unit) : ViewModel() {
    private val checking = MutableStateFlow(false)

    val state: StateFlow<UpdatesState> = combine(delivery.queue, delivery.progress, checking, ::UpdatesState)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UpdatesState())

    fun retry(packageName: String) = delivery.update(packageName)

    fun dismiss(packageName: String) = delivery.dismiss(packageName)

    fun remove(packageName: String) = delivery.removeFromQueue(packageName)

    fun move(packageName: String, by: Int) = delivery.move(packageName, by)

    fun setPaused(paused: Boolean) = delivery.setPaused(paused)

    fun why(a: Attention.SignerChanged) = delivery.show(a.notice)

    fun checkNow() {
        if (checking.value) return
        viewModelScope.launch {
            checking.value = true
            try {
                checkAll()
            } finally {
                checking.value = false
            }
        }
    }
}

/** design/screens/Updates.dc.html: needs you, in progress, waiting. */
@Composable
fun UpdatesScreen(viewModel: UpdatesViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val q = state.queue
    val c = Tokens.colors
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "header") {
            dev.delivrous.app.ui.components.ScreenHeader(stringResource(R.string.tab_updates), onBack = null) {
                if (q.running != null || q.waiting.isNotEmpty() || q.paused) {
                    LinkButton(stringResource(if (q.paused) R.string.updates_resume else R.string.updates_pause_all), { viewModel.setPaused(!q.paused) })
                }
            }
        }
        if (q.needsYou.isEmpty() && q.running == null && q.waiting.isEmpty()) {
            item(key = "empty") {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(R.string.updates_empty), style = MaterialTheme.typography.bodyMedium, color = c.muted)
                    PrimaryButton(
                        stringResource(if (state.checking) R.string.app_page_checking else R.string.app_page_check_now),
                        viewModel::checkNow,
                        enabled = !state.checking,
                    )
                }
            }
        }
        if (q.needsYou.isNotEmpty()) {
            item(key = "h-needs") { SectionHeader(stringResource(R.string.updates_needs_you)) }
            for (a in q.needsYou) {
                item(key = "n-${a.packageName}") {
                    NeedsYouRow(
                        a,
                        onReview = {
                            when (a) {
                                is Attention.Confirm -> {
                                    viewModel.dismiss(a.packageName)
                                    try {
                                        context.startActivity(a.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    } catch (_: ActivityNotFoundException) {
                                        viewModel.retry(a.packageName)
                                    }
                                }
                                is Attention.Stopped -> viewModel.retry(a.packageName)
                                is Attention.SignerChanged -> viewModel.why(a)
                            }
                        },
                        onDismiss = { viewModel.dismiss(a.packageName) },
                    )
                }
            }
        }
        q.running?.let { r ->
            item(key = "h-running") { SectionHeader(stringResource(R.string.updates_in_progress)) }
            item(key = "r-${r.packageName}") { RunningRow(r, state.progress[r.packageName]) }
        }
        if (q.waiting.isNotEmpty()) {
            item(key = "h-waiting") { SectionHeader(stringResource(if (q.paused) R.string.updates_paused else R.string.updates_waiting)) }
            itemsIndexed(q.waiting, key = { _, w -> "w-${w.packageName}" }) { i, w ->
                WaitingRow(w, first = i == 0, last = i == q.waiting.lastIndex, onMove = { viewModel.move(w.packageName, it) }, onRemove = { viewModel.remove(w.packageName) })
            }
        }
    }
}

@Composable
private fun NeedsYouRow(a: Attention, onReview: () -> Unit, onDismiss: () -> Unit) {
    val c = Tokens.colors
    val title = listOfNotNull(a.app, a.version).joinToString(" ")
    val (headline, detail, action) = when (a) {
        is Attention.Confirm -> Triple(title, stringResource(R.string.updates_confirm_detail), stringResource(R.string.updates_review))
        is Attention.Stopped -> Triple(stringResource(R.string.updates_not_installed, title), problemText(a.problem), stringResource(R.string.updates_retry))
        is Attention.SignerChanged -> Triple(stringResource(R.string.updates_not_installed, title), stringResource(R.string.updates_signer_detail), stringResource(R.string.updates_why))
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppTile(a.app, a.packageName)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(headline, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = if (a is Attention.Confirm) c.muted else c.bad)
        }
        LinkButton(action, onReview)
        if (a !is Attention.Confirm) {
            IconButton(onClick = onDismiss) { Icon(LineIcons.Close, contentDescription = stringResource(R.string.updates_dismiss, a.app)) }
        }
    }
}

@Composable
private fun RunningRow(w: Waiting, p: Progress?) {
    val c = Tokens.colors
    val step = p?.step ?: Step.DOWNLOADING
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppTile(w.app, w.packageName)
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text(listOfNotNull(w.app, w.version).joinToString(" "), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.updates_step_percent, stringResource(stepRes(step)), ((p?.fraction ?: 0f) * 100).toInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                )
            }
        }
        LinearProgressIndicator(
            progress = { p?.fraction ?: 0f },
            modifier = Modifier.fillMaxWidth(),
            color = c.ember,
            trackColor = c.bone,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
        // The four checks every install passes, the current one in the accent colour.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (s in Step.entries) {
                val done = s.ordinal < step.ordinal
                Text(
                    stringResource(stepShort(s)),
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        s == step -> c.ember
                        done -> c.good
                        else -> c.muted
                    },
                )
            }
        }
    }
}

private fun stepRes(s: Step) = when (s) {
    Step.DOWNLOADING -> R.string.step_downloading
    Step.CHECKING_SHA256 -> R.string.step_checking_sha256
    Step.CHECKING_SIGNER -> R.string.step_checking_signer
    Step.INSTALLING -> R.string.step_installing
}

private fun stepShort(s: Step) = when (s) {
    Step.DOWNLOADING -> R.string.updates_step_download
    Step.CHECKING_SHA256 -> R.string.updates_step_sha256
    Step.CHECKING_SIGNER -> R.string.updates_step_signer
    Step.INSTALLING -> R.string.updates_step_install
}

@Composable
private fun WaitingRow(w: Waiting, first: Boolean, last: Boolean, onMove: (Int) -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AppTile(w.app, w.packageName, Modifier.size(36.dp))
        Text(listOfNotNull(w.app, w.version).joinToString(" "), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        IconButton(onClick = { onMove(-1) }, enabled = !first) { Icon(LineIcons.Up, contentDescription = stringResource(R.string.updates_move_up, w.app)) }
        IconButton(onClick = { onMove(1) }, enabled = !last) { Icon(LineIcons.Down, contentDescription = stringResource(R.string.updates_move_down, w.app)) }
        IconButton(onClick = onRemove) { Icon(LineIcons.Close, contentDescription = stringResource(R.string.updates_remove, w.app)) }
    }
}
