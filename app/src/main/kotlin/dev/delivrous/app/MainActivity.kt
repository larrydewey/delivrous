package dev.delivrous.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.delivrous.app.ui.library.LibraryViewModel
import dev.delivrous.app.ui.nav.DelivrousNav
import dev.delivrous.app.ui.theme.DelivrousTheme
import dev.delivrous.core.data.Settings

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as DelivrousApp
        setContent {
            val settings by app.settings.settings.collectAsStateWithLifecycle(Settings())
            DelivrousTheme(settings.theme) {
                val library: LibraryViewModel = viewModel(factory = factory { LibraryViewModel(app.library) })
                DelivrousNav(library)
            }
        }
    }
}

private inline fun <reified T : ViewModel> factory(crossinline create: () -> T) = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <V : ViewModel> create(modelClass: Class<V>): V = create() as V
}
