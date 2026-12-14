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
import dev.delivrous.app.ui.factory
import dev.delivrous.app.ui.library.LibraryViewModel
import dev.delivrous.app.ui.nav.DelivrousNav
import dev.delivrous.app.ui.theme.DelivrousTheme
import dev.delivrous.core.data.Settings

class MainActivity : ComponentActivity() {
    /** A link shared from another app, waiting for the add screen. */
    private val sharedLink = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) takeShared(intent)
        val app = application as DelivrousApp
        setContent {
            val settings by app.settings.settings.collectAsStateWithLifecycle(Settings())
            val link by sharedLink
            DelivrousTheme(settings.theme) {
                val library: LibraryViewModel = viewModel(factory = factory { LibraryViewModel(app.library) })
                DelivrousNav(app, library, link, onSharedLinkUsed = { sharedLink.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    /** Takes the first web link from shared text, as a browser's "Share" sends it. */
    private fun takeShared(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        sharedLink.value = Regex("""https://\S+""").find(text)?.value
    }
}
