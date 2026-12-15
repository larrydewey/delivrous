package dev.delivrous.app.ui.onboarding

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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.delivrous.app.R
import dev.delivrous.app.data.Adoption
import dev.delivrous.app.data.Candidate
import dev.delivrous.app.data.CandidateMatch
import dev.delivrous.app.data.Delivery
import dev.delivrous.app.data.KnownSource
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.ui.components.LinkButton
import dev.delivrous.app.ui.components.PrimaryButton
import dev.delivrous.app.ui.components.SectionHeader
import dev.delivrous.app.ui.theme.Tokens
import dev.delivrous.core.data.db.AppDao
import dev.delivrous.core.model.AppRules
import dev.delivrous.core.model.InstalledPackage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WelcomeState(
    val scanning: Boolean = true,
    val total: Int = 0,
    val looked: Int = 0,
    val candidates: List<Candidate> = emptyList(),
    val ticked: Set<String> = emptySet(),
    /** No F-Droid-style repository is added: offer to look in the two well-known ones. */
    val offerRepos: Boolean = false,
    val following: Boolean = false,
) {
    val matched get() = candidates.filter { it.match is CandidateMatch.Matched }
    val needLook get() = candidates.filter { it.match !is CandidateMatch.Matched }
}

class WelcomeViewModel(
    private val adoption: Adoption,
    private val delivery: Delivery,
    private val sources: SourcesRepository,
    private val apps: AppDao,
    private val userApps: () -> List<Pair<InstalledPackage, String>>,
    private val betaByDefault: suspend () -> Boolean,
) : ViewModel() {
    private val _state = MutableStateFlow(WelcomeState())
    val state: StateFlow<WelcomeState> = _state

    init {
        scan()
    }

    private fun scan() = viewModelScope.launch {
        val followed = apps.all().map { it.packageName }.toSet()
        val list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { userApps() }.filter { it.first.packageName !in followed }
        val offer = !sources.has(KnownSource.FDROID) && !sources.has(KnownSource.IZZY)
        _state.value = WelcomeState(scanning = true, total = list.size, offerRepos = offer)
        adoption.find(list) { c ->
            _state.update { s ->
                s.copy(
                    looked = s.looked + 1,
                    candidates = s.candidates + c,
                    ticked = if (c.match is CandidateMatch.Matched) s.ticked + c.packageName else s.ticked,
                )
            }
        }
        _state.update { it.copy(scanning = false) }
    }

    fun toggle(packageName: String) = _state.update { s -> s.copy(ticked = if (packageName in s.ticked) s.ticked - packageName else s.ticked + packageName) }

    /** Adds F-Droid and IzzyOnDroid, with their keys built in, and looks again. Only when the user taps it. */
    fun addRepos() = viewModelScope.launch {
        _state.update { it.copy(offerRepos = false, scanning = true) }
        sources.addKnown(KnownSource.FDROID)
        sources.addKnown(KnownSource.IZZY)
        scan()
    }

    fun follow(then: () -> Unit) = viewModelScope.launch {
        _state.update { it.copy(following = true) }
        val rules = AppRules(betaBuilds = betaByDefault())
        for (c in _state.value.matched.filter { it.packageName in _state.value.ticked }) {
            val m = c.match as CandidateMatch.Matched
            delivery.adopt(m.ref, c.label, c.installed, m.check, rules)
        }
        then()
    }
}

/** design/screens/Adopt.dc.html: apps already on the phone, the Obtainium import, and what needs a look. */
@Composable
fun WelcomeScreen(viewModel: WelcomeViewModel, onObtainium: () -> Unit, onAddSource: () -> Unit, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val c = Tokens.colors
    var why by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "head") {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.welcome_eyebrow), style = MaterialTheme.typography.labelLarge, color = c.ember)
                    Text(
                        if (state.scanning && state.candidates.isEmpty()) stringResource(R.string.welcome_looking)
                        else pluralStringResource(R.plurals.welcome_title, state.total, state.total),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    if (!state.scanning) {
                        Text(
                            if (state.matched.isEmpty()) stringResource(R.string.welcome_matched_none) else pluralStringResource(R.plurals.welcome_matched, state.matched.size, state.matched.size),
                            style = MaterialTheme.typography.bodyMedium, color = c.muted)
                    } else if (state.total > 0) {
                        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.welcome_progress, state.looked, state.total), style = MaterialTheme.typography.bodySmall, color = c.muted)
                            LinearProgressIndicator(progress = { state.looked / state.total.coerceAtLeast(1).toFloat() }, Modifier.fillMaxWidth(), color = c.ember, trackColor = c.bone, gapSize = 0.dp, drawStopIndicator = {})
                        }
                    }
                }
            }
            item(key = "obtainium") {
                dev.delivrous.app.ui.components.Card(Modifier.clickable(role = Role.Button, onClick = onObtainium)) {
                    Text(stringResource(R.string.welcome_obtainium), style = MaterialTheme.typography.titleSmall, color = c.ember)
                }
            }
            if (state.offerRepos) {
                item(key = "repos") {
                    dev.delivrous.app.ui.components.Card {
                        Text(stringResource(R.string.welcome_repos), style = MaterialTheme.typography.bodyMedium)
                        PrimaryButton(stringResource(R.string.welcome_repos_add), viewModel::addRepos)
                    }
                }
            }
            if (state.matched.isNotEmpty()) {
                item(key = "h-matched") { SectionHeader(stringResource(R.string.welcome_matched_header)) }
                items(state.matched, key = { "m-" + it.packageName }) { cand ->
                    val m = cand.match as CandidateMatch.Matched
                    val on = cand.packageName in state.ticked
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = on, role = Role.Checkbox) { viewModel.toggle(cand.packageName) }.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = c.ember, checkmarkColor = c.onEmber), modifier = Modifier.padding(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(cand.label, style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.welcome_signer_matches, m.sourceName), style = MaterialTheme.typography.bodySmall, color = c.muted)
                        }
                    }
                }
            }
            if (state.needLook.isNotEmpty()) {
                item(key = "h-look") { SectionHeader(stringResource(R.string.welcome_need_look)) }
                items(state.needLook, key = { "l-" + it.packageName }) { cand ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                            Text(cand.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                when (val m = cand.match) {
                                    is CandidateMatch.OtherSigner -> stringResource(R.string.welcome_other_signer, m.sourceName)
                                    else -> stringResource(if (cand.installed.installerPackage in dev.delivrous.app.data.Takeover.OBTAINIUM) R.string.welcome_from_obtainium else R.string.welcome_no_source)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted,
                            )
                        }
                        when (cand.match) {
                            is CandidateMatch.OtherSigner -> LinkButton(stringResource(R.string.updates_why), { why = cand.label })
                            else -> LinkButton(stringResource(R.string.welcome_add_source), onAddSource)
                        }
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val n = state.matched.count { it.packageName in state.ticked }
            PrimaryButton(
                if (n == 0) stringResource(R.string.tutorial_continue) else pluralStringResource(R.plurals.welcome_follow, n, n),
                { if (n == 0) onDone() else viewModel.follow(onDone) },
                Modifier.fillMaxWidth(),
                enabled = !state.following,
            )
            LinkButton(stringResource(R.string.welcome_skip), onDone, Modifier.fillMaxWidth(), color = c.ink)
        }
    }
    why?.let { name ->
        AlertDialog(
            onDismissRequest = { why = null },
            title = { Text(stringResource(R.string.welcome_why_title, name)) },
            text = { Text(stringResource(R.string.welcome_why_body)) },
            confirmButton = { TextButton(onClick = { why = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
}
