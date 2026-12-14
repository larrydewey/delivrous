package dev.delivrous.app.ui.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The mockup's library, with updates that walk through the real steps so
 * the screen's states and motion can be seen before sources exist.
 */
class FakeLibraryRepository(
    private val scope: CoroutineScope,
    now: Long = System.currentTimeMillis(),
    private val stepDelayMs: Long = 450,
) : LibraryRepository {
    private val state = MutableStateFlow(
        listOf(
            LibraryApp("org.example.cella", "Cella", "your Gneist forge", "0.7.4", "0.8.0", AppStatus.Updating(0.78f, Step.CHECKING_SIGNER)),
            LibraryApp("org.example.wren", "Wren", "your Gneist forge", "0.4.0", "0.5.0", AppStatus.UpdateReady),
            LibraryApp("org.example.starjack", "Starjack", "your Gneist forge", "1.1.0", "1.2.0", AppStatus.UpdateReady),
            LibraryApp("dev.gneist.app", "Gneist", "your Gneist forge", "0.3.1", "0.3.1", AppStatus.UpToDate),
            LibraryApp("org.example.ironfrontier", "Iron Frontier", "your Gneist forge", "0.6.2", "0.6.2", AppStatus.UpToDate),
            LibraryApp("com.beemdevelopment.aegis", "Aegis Authenticator", "GitHub", "3.4.1", "3.4.1", AppStatus.UpToDate),
        ),
    )
    override val apps: StateFlow<List<LibraryApp>> = state
    override val lastCheckedAtMs: StateFlow<Long?> = MutableStateFlow(now - 4 * 60_000)

    init {
        // Finish the update that is already running.
        scope.launch { run("org.example.cella", from = 0.78f) }
    }

    override fun update(packageName: String) {
        val app = state.value.firstOrNull { it.packageName == packageName } ?: return
        if (app.status != AppStatus.UpdateReady) return
        set(packageName, AppStatus.Updating(0f, Step.DOWNLOADING))
        scope.launch { run(packageName, from = 0f) }
    }

    override fun updateAll() {
        state.value.filter { it.status == AppStatus.UpdateReady }.forEach { update(it.packageName) }
    }

    private suspend fun run(packageName: String, from: Float) {
        var p = from
        while (p < 1f) {
            delay(stepDelayMs)
            p = (p + 0.1f).coerceAtMost(1f)
            val step = when {
                p < 0.6f -> Step.DOWNLOADING
                p < 0.7f -> Step.CHECKING_SHA256
                p < 0.9f -> Step.CHECKING_SIGNER
                else -> Step.INSTALLING
            }
            set(packageName, AppStatus.Updating(p, step))
        }
        delay(stepDelayMs)
        state.update { list ->
            list.map { if (it.packageName == packageName) it.copy(installedVersion = it.latestVersion, status = AppStatus.UpToDate) else it }
        }
    }

    private fun set(packageName: String, status: AppStatus) {
        state.update { list -> list.map { if (it.packageName == packageName) it.copy(status = status) else it } }
    }
}
