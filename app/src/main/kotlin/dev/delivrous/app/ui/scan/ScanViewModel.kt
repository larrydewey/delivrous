package dev.delivrous.app.ui.scan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.data.SourcesRepository.AddToken
import dev.delivrous.auth.GrantLink
import dev.delivrous.core.data.db.SourceDao
import dev.delivrous.core.model.SourceKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the scanner says after a code was read. */
sealed interface ScanResult {
    data object Stored : ScanResult

    data class NotAGrant(val problem: GrantLink.Problem) : ScanResult

    data class Failed(val reason: AddToken) : ScanResult
}

data class ScanUiState(
    val forge: String,
    val busy: Boolean = false,
    val result: ScanResult? = null,
)

/** Reads a scanned or pasted grant and stores its token for the forge it was opened from. */
class ScanViewModel(
    private val repo: SourcesRepository,
    private val sources: SourceDao,
    forgeOrigin: String,
) : ViewModel() {
    private val _state = MutableStateFlow(ScanUiState(forgeOrigin))
    val state: StateFlow<ScanUiState> = _state

    /** Uses a pasted grant link. */
    fun usePaste(text: String) = handle(text)

    /** Called for every code the camera reads; ignored while one is being checked or after success. */
    fun onScanned(text: String) {
        val s = _state.value
        if (s.busy || s.result is ScanResult.Stored) return
        handle(text)
    }

    private fun handle(text: String) {
        if (_state.value.busy) return
        when (val parsed = GrantLink.parse(text)) {
            is GrantLink.Parse.Invalid -> _state.update { it.copy(result = ScanResult.NotAGrant(parsed.problem)) }
            is GrantLink.Parse.Ok -> {
                _state.update { it.copy(busy = true, result = null) }
                viewModelScope.launch {
                    val source = sources.find(SourceKind.GNEIST, _state.value.forge)
                    val result = if (source == null) {
                        ScanResult.Failed(AddToken.NotAForge)
                    } else {
                        when (val r = repo.addToken(source, parsed.grant)) {
                            AddToken.Stored -> ScanResult.Stored
                            else -> ScanResult.Failed(r)
                        }
                    }
                    _state.update { it.copy(busy = false, result = result) }
                }
            }
        }
    }
}
