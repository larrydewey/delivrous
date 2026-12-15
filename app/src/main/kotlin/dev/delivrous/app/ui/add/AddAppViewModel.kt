package dev.delivrous.app.ui.add

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.delivrous.app.data.Delivery
import dev.delivrous.app.data.KnownSource
import dev.delivrous.app.data.Outcome
import dev.delivrous.app.data.Problem
import dev.delivrous.app.data.Progress
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.core.model.Asset
import dev.delivrous.core.model.Release
import dev.delivrous.engine.select.AssetChoice
import dev.delivrous.engine.select.BuildOption
import dev.delivrous.engine.work.Prepare
import dev.delivrous.engine.work.PreparedPackage
import dev.delivrous.sources.api.AppRef
import dev.delivrous.sources.api.AppSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The app being added, once its source answered. */
data class Found(val ref: AppRef, val summary: AppSummary, val release: Release)

sealed interface AddPhase {
    data object Idle : AddPhase

    data object LookingUp : AddPhase

    /** No added source knows the link. [suggest] is a well-known source it is from, which the user can add in one tap. */
    data class NotRecognised(val suggest: KnownSource? = null, val adding: Boolean = false, val failed: Boolean = false) : AddPhase

    data class Failed(val problem: Problem, val found: Found? = null) : AddPhase

    data class Choose(val found: Found, val options: List<BuildOption>, val recommended: String) : AddPhase

    data class Downloading(val found: Found, val asset: Asset, val fraction: Float) : AddPhase

    /** Downloaded and checked: the trust panel can show who signed it. */
    data class Ready(
        val found: Found,
        val asset: Asset,
        val buildKey: String?,
        val pkg: PreparedPackage,
        /** True when Delivrous already follows this app and keeps its pin. */
        val alreadyPinned: Boolean,
    ) : AddPhase

    data class Installing(val ready: Ready, val progress: Progress) : AddPhase

    data class Installed(val name: String, val version: String) : AddPhase

    data class SignerChanged(val ready: Ready) : AddPhase
}

data class AddUiState(val link: String = "", val phase: AddPhase = AddPhase.Idle)

class AddAppViewModel(
    private val delivery: Delivery,
    private val sources: SourcesRepository,
    initialLink: String?,
) : ViewModel() {
    private val _state = MutableStateFlow(AddUiState(link = initialLink.orEmpty()))
    val state: StateFlow<AddUiState> = _state

    init {
        if (!initialLink.isNullOrBlank()) lookUp()
    }

    /** Adds the source the link is from, then looks the link up again. */
    fun addSuggestedSource() {
        val p = _state.value.phase as? AddPhase.NotRecognised ?: return
        val known = p.suggest ?: return
        phase(p.copy(adding = true, failed = false))
        viewModelScope.launch {
            when (sources.addKnown(known)) {
                is SourcesRepository.AddSource.Added, is SourcesRepository.AddSource.AlreadyAdded -> lookUp()
                else -> phase(p.copy(adding = false, failed = true))
            }
        }
    }

    fun setLink(text: String) {
        discardPrepared()
        _state.value = AddUiState(link = text)
    }

    fun lookUp() {
        val link = _state.value.link.trim()
        if (link.isEmpty()) return
        discardPrepared()
        phase(AddPhase.LookingUp)
        viewModelScope.launch {
            val resolved = delivery.resolve(link)
            if (resolved !is Delivery.Resolve.Found) {
                val known = KnownSource.forLink(link)?.takeIf { !sources.has(it) }
                return@launch phase(AddPhase.NotRecognised(known))
            }
            when (val l = delivery.lookup(resolved.adapter, resolved.ref)) {
                is Delivery.Lookup.Failed -> phase(AddPhase.Failed(l.problem))
                is Delivery.Lookup.Found -> {
                    val found = Found(resolved.ref, l.summary, l.release)
                    when (val c = l.choice) {
                        is AssetChoice.Picked -> prepare(found, c.asset, c.buildKey)
                        is AssetChoice.NeedsChoice -> phase(AddPhase.Choose(found, c.options, c.recommended))
                        is AssetChoice.None -> phase(AddPhase.Failed(Delivery.problemOf(c.reason), found))
                    }
                }
            }
        }
    }

    fun choose(option: BuildOption) {
        val p = _state.value.phase as? AddPhase.Choose ?: return
        prepare(p.found, option.asset, option.key)
    }

    private fun prepare(found: Found, asset: Asset, buildKey: String?) {
        phase(AddPhase.Downloading(found, asset, 0f))
        viewModelScope.launch {
            val result = delivery.prepare(asset) { f ->
                _state.update { s -> if (s.phase is AddPhase.Downloading) s.copy(phase = s.phase.copy(fraction = f)) else s }
            }
            when (result) {
                is Prepare.Stopped -> phase(AddPhase.Failed(Delivery.problemOf(result.stop), found))
                is Prepare.Ready -> {
                    val pinned = delivery.pinFor(result.pkg.packageName) != null
                    phase(AddPhase.Ready(found, asset, buildKey, result.pkg, pinned))
                }
            }
        }
    }

    fun install() {
        val ready = _state.value.phase as? AddPhase.Ready ?: return
        phase(AddPhase.Installing(ready, Progress(0.7f, dev.delivrous.app.ui.library.Step.CHECKING_SIGNER)))
        viewModelScope.launch {
            val outcome = delivery.installNew(ready.found.ref, ready.found.summary, ready.found.release, ready.buildKey, ready.pkg) { p ->
                _state.update { s -> if (s.phase is AddPhase.Installing) s.copy(phase = AddPhase.Installing(ready, p)) else s }
            }
            phase(
                when (outcome) {
                    is Outcome.Installed -> AddPhase.Installed(ready.found.summary.name, ready.found.release.versionName)
                    is Outcome.Stopped -> AddPhase.Failed(outcome.problem, ready.found)
                    is Outcome.SignerChanged -> AddPhase.SignerChanged(ready)
                    // Only background updates leave Android's prompt for later; adding is never in the background.
                    Outcome.WaitingForYou -> AddPhase.Failed(dev.delivrous.app.data.Problem.ANDROID_CANCELLED, ready.found)
                },
            )
        }
    }

    private fun phase(p: AddPhase) = _state.update { it.copy(phase = p) }

    private fun discardPrepared() {
        (_state.value.phase as? AddPhase.Ready)?.let { delivery.discard(it.pkg) }
    }

    override fun onCleared() {
        discardPrepared()
    }
}
