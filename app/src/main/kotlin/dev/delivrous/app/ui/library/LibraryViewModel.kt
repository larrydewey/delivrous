package dev.delivrous.app.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class LibraryUiState(
    val updating: List<LibraryApp> = emptyList(),
    val ready: List<LibraryApp> = emptyList(),
    val notInstalled: List<LibraryApp> = emptyList(),
    val upToDate: List<LibraryApp> = emptyList(),
    val lastCheckedAtMs: Long? = null,
    val query: String = "",
    val searching: Boolean = false,
) {
    val isEmpty: Boolean get() = updating.isEmpty() && ready.isEmpty() && notInstalled.isEmpty() && upToDate.isEmpty()
}

class LibraryViewModel(private val repo: LibraryRepository) : ViewModel() {
    private val query = MutableStateFlow("")
    private val searching = MutableStateFlow(false)

    val state: StateFlow<LibraryUiState> = combine(repo.apps, repo.lastCheckedAtMs, query, searching) { apps, checked, q, s ->
        val shown = if (q.isBlank()) apps else apps.filter { it.name.contains(q.trim(), ignoreCase = true) }
        LibraryUiState(
            updating = shown.filter { it.status is AppStatus.Updating },
            ready = shown.filter { it.status == AppStatus.UpdateReady },
            notInstalled = shown.filter { it.status == AppStatus.NotInstalled },
            upToDate = shown.filter { it.status == AppStatus.UpToDate },
            lastCheckedAtMs = checked,
            query = q,
            searching = s,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    fun update(packageName: String) = repo.update(packageName)

    fun updateAll() = repo.updateAll()

    fun setQuery(q: String) {
        query.value = q
    }

    fun setSearching(on: Boolean) {
        searching.value = on
        if (!on) query.value = ""
    }
}
