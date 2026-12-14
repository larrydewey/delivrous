package dev.delivrous.app.ui.sources

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.delivrous.app.data.SourcesRepository
import dev.delivrous.app.data.SourcesRepository.AddForge
import dev.delivrous.app.data.SourcesRepository.Remove
import dev.delivrous.app.data.toModel
import dev.delivrous.auth.StoredToken
import dev.delivrous.core.data.db.AppDao
import dev.delivrous.core.data.db.SourceEntity
import dev.delivrous.core.model.SourceKind
import dev.delivrous.sources.api.AppSummary
import dev.delivrous.sources.api.SourceException
import dev.delivrous.sources.gneist.GneistAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/** What the forge card's status line says. */
sealed interface ForgeStatus {
    data object Checking : ForgeStatus

    data class Ok(val publicCount: Int, val privateCount: Int) : ForgeStatus

    data class NeedsNewerGneist(val version: String) : ForgeStatus

    data object Unreachable : ForgeStatus

    /** The stored token was refused: it expired or was ended on the forge. */
    data object TokenRefused : ForgeStatus
}

data class RepoRow(val summary: AppSummary, val following: Boolean)

data class ForgeCard(
    val source: SourceEntity,
    val status: ForgeStatus,
    val token: StoredToken?,
    val repos: List<RepoRow>,
)

data class SourcesUiState(
    val forges: List<ForgeCard> = emptyList(),
    val others: List<SourceEntity> = emptyList(),
    val loaded: Boolean = false,
    val adding: AddingState? = null,
    /** A plain message to show once, as a string resource id with an optional count. */
    val message: Message? = null,
)

data class Message(val id: Int, val count: Int? = null)

/** The add-forge dialog. */
data class AddingState(val input: String = "", val busy: Boolean = false, val error: AddForge? = null)

class SourcesViewModel(
    private val repo: SourcesRepository,
    private val apps: AppDao,
    private val gneist: GneistAdapter,
) : ViewModel() {
    private val live = MutableStateFlow<Map<Long, Pair<ForgeStatus, List<AppSummary>>>>(emptyMap())
    private val adding = MutableStateFlow<AddingState?>(null)
    private val message = MutableStateFlow<Message?>(null)

    val state: StateFlow<SourcesUiState> = combine(repo.all, repo.tokens, apps.observeAll(), live, combine(adding, message, ::Pair)) { sources, tokens, followed, l, (a, m) ->
        val following = followed.map { it.sourceId to it.refPath }.toSet()
        SourcesUiState(
            forges = sources.filter { it.kind == SourceKind.GNEIST }.map { s ->
                val (status, repos) = l[s.id] ?: (ForgeStatus.Checking to emptyList())
                ForgeCard(
                    source = s,
                    status = status,
                    token = tokens.firstOrNull { it.forge == s.baseUrl },
                    repos = repos.map { RepoRow(it, (s.id to it.ref.path) in following) },
                )
            },
            others = sources.filter { it.kind != SourceKind.GNEIST },
            loaded = true,
            adding = a,
            message = m,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SourcesUiState())

    init {
        viewModelScope.launch { repo.all.collect { list -> list.filter { it.kind == SourceKind.GNEIST && it.id !in live.value }.forEach(::refresh) } }
        // A token added or removed changes what a forge lists: read it again.
        viewModelScope.launch { repo.tokens.drop(1).collect { repo.all.first().filter { it.kind == SourceKind.GNEIST }.forEach(::refresh) } }
    }

    fun refresh(source: SourceEntity) {
        viewModelScope.launch {
            val result: Pair<ForgeStatus, List<AppSummary>> = try {
                val forge = repo.probe(source)
                if (!forge.publicReleases) {
                    ForgeStatus.NeedsNewerGneist(forge.version) to emptyList()
                } else {
                    val repos = gneist.browse(source.toModel())
                    ForgeStatus.Ok(repos.count { !it.isPrivate }, repos.count { it.isPrivate }) to repos
                }
            } catch (_: SourceException.Unauthorized) {
                ForgeStatus.TokenRefused to emptyList()
            } catch (_: SourceException.Unsupported) {
                ForgeStatus.NeedsNewerGneist("") to emptyList()
            } catch (_: SourceException) {
                ForgeStatus.Unreachable to emptyList()
            } catch (_: IOException) {
                ForgeStatus.Unreachable to emptyList()
            }
            live.update { it + (source.id to result) }
        }
    }

    fun startAdding() {
        adding.value = AddingState()
    }

    fun setInput(text: String) = adding.update { it?.copy(input = text, error = null) }

    fun cancelAdding() {
        adding.value = null
    }

    fun confirmAdding() {
        val input = adding.value?.input ?: return
        adding.update { it?.copy(busy = true, error = null) }
        viewModelScope.launch {
            when (val r = repo.addGneist(input)) {
                is AddForge.Added -> adding.value = null
                else -> adding.update { it?.copy(busy = false, error = r) }
            }
        }
    }

    fun removeToken(card: ForgeCard) {
        viewModelScope.launch { repo.removeToken(card.source.baseUrl) }
    }

    fun removeForge(card: ForgeCard) {
        viewModelScope.launch {
            when (val r = repo.remove(card.source)) {
                Remove.Removed -> live.update { it - card.source.id }
                is Remove.InUse -> message.value = Message(dev.delivrous.app.R.plurals.sources_in_use, r.apps)
            }
        }
    }

    fun messageShown() {
        message.value = null
    }
}
