package dev.delivrous.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.delivrous.app.data.ObtainiumImport
import dev.delivrous.app.ui.factory
import dev.delivrous.app.ui.library.LibraryViewModel
import dev.delivrous.app.ui.nav.DelivrousNav
import dev.delivrous.app.ui.nav.Opening
import dev.delivrous.app.ui.theme.DelivrousTheme
import dev.delivrous.core.data.ThemeChoice
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Where an intent asks to go: a shared link, an Obtainium link, or the updates queue. */
    private val opening = mutableStateOf<Opening?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) take(intent)
        val app = application as DelivrousApp
        setContent {
            // Null until DataStore has answered, so the first frame never shows the wrong start screen.
            val settings by app.settings.settings.collectAsStateWithLifecycle(null)
            val open by opening
            DelivrousTheme(settings?.theme ?: ThemeChoice.SYSTEM) {
                val s = settings ?: return@DelivrousTheme
                val library: LibraryViewModel = viewModel(factory = factory { LibraryViewModel(app.library) })
                DelivrousNav(app, library, s, open, onOpened = { opening.value = null })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // An app may have been updated or removed elsewhere meanwhile.
        val app = application as DelivrousApp
        app.scope.launch { app.delivery.refreshInstalled() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        intent ?: return
        if (intent.getStringExtra(EXTRA_OPEN) == OPEN_UPDATES) {
            opening.value = Opening.Updates
            return
        }
        when (intent.action) {
            // A browser's "Share" sends the page's address as text: take the first web link.
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                ?.let { Regex("""https://\S+""").find(it)?.value }
                ?.let { opening.value = Opening.Link(it) }
            // Obtainium's one-tap links open here too and are mapped the same way.
            Intent.ACTION_VIEW -> {
                val link = intent.dataString ?: return
                ObtainiumImport.addLink(link)?.let {
                    opening.value = Opening.Link(it)
                    return
                }
                ObtainiumImport.parseLink(link)?.takeIf { it.isNotEmpty() }?.let {
                    (application as DelivrousApp).pendingImport = it
                    opening.value = Opening.Import
                }
            }
        }
    }

    companion object {
        const val EXTRA_OPEN = "dev.delivrous.app.OPEN"
        const val OPEN_UPDATES = "updates"
    }
}
