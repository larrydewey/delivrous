package dev.delivrous.app.ui.scan

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.delivrous.app.R
import dev.delivrous.app.data.SourcesRepository.AddToken
import dev.delivrous.auth.GrantLink
import dev.delivrous.app.ui.icons.LineIcons
import dev.delivrous.app.ui.theme.Tokens
import java.util.concurrent.Executors

@Composable
fun ScanScreen(viewModel: ScanViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val c = Tokens.colors
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val host = state.forge.removePrefix("https://")
    val paste = rememberTextFieldState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(LineIcons.Back, contentDescription = stringResource(R.string.back)) }
            Column {
                Text(stringResource(R.string.scan_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.scan_for_forge, host), style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        }
        Text(
            stringResource(R.string.scan_hint),
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = c.muted,
        )
        val viewfinder = Modifier
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.large)
            .background(c.hero)
        if (granted && state.result !is ScanResult.Stored) {
            val label = stringResource(R.string.scan_viewfinder)
            CameraPreview(viewfinder.semantics { contentDescription = label }, onText = viewModel::onScanned)
        } else if (!granted) {
            Box(viewfinder.padding(20.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.scan_camera_needed), color = c.onHero, style = MaterialTheme.typography.bodyMedium)
                    Button(
                        onClick = { ask.launch(Manifest.permission.CAMERA) },
                        colors = ButtonDefaults.buttonColors(containerColor = c.spark, contentColor = if (c.isDark) c.paper else c.ink),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.scan_allow_camera)) }
                }
            }
        }

        Column(Modifier.padding(horizontal = 20.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            if (state.busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.heightIn(max = 20.dp), strokeWidth = 2.dp, color = c.ember)
                    Text(stringResource(R.string.scan_checking), style = MaterialTheme.typography.bodyMedium)
                }
            }
            state.result?.let { r ->
                val ok = r is ScanResult.Stored
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(if (ok) LineIcons.Check else LineIcons.Warning, contentDescription = null, tint = if (ok) c.good else c.bad)
                    Text(resultText(r, host), style = MaterialTheme.typography.bodyMedium)
                }
                if (ok) {
                    Button(
                        onClick = onBack,
                        colors = ButtonDefaults.buttonColors(containerColor = c.ember, contentColor = c.onEmber),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.close)) }
                }
            }
        }

        if (state.result !is ScanResult.Stored) {
            Text(
                stringResource(R.string.scan_paste_title),
                Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp),
                style = MaterialTheme.typography.titleSmall,
            )
            // The link carries a secret: a secure field keeps it off the screen and out of the keyboard's memory.
            OutlinedSecureTextField(
                state = paste,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                label = { Text(stringResource(R.string.scan_paste_field)) },
                supportingText = { Text(stringResource(R.string.scan_paste_example)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                enabled = !state.busy,
            )
            Button(
                onClick = {
                    viewModel.usePaste(paste.text.toString())
                    paste.clearText()
                },
                enabled = !state.busy && paste.text.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = c.ember, contentColor = c.onEmber),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.scan_use)) }
        }
    }
}

@Composable
private fun resultText(r: ScanResult, host: String): String = when (r) {
    ScanResult.Stored -> stringResource(R.string.scan_stored, host)
    is ScanResult.NotAGrant -> stringResource(
        when (r.problem) {
            GrantLink.Problem.NOT_A_GRANT -> R.string.scan_not_grant
            GrantLink.Problem.BAD_FORGE -> R.string.scan_bad_forge
            GrantLink.Problem.BAD_TOKEN -> R.string.scan_bad_token
        },
    )
    is ScanResult.Failed -> when (val f = r.reason) {
        AddToken.Refused -> stringResource(R.string.scan_refused)
        is AddToken.WrongForge -> stringResource(R.string.scan_wrong_forge, f.named.removePrefix("https://"), host)
        is AddToken.NeedsNewerGneist -> stringResource(R.string.scan_needs_newer)
        AddToken.NotAForge -> stringResource(R.string.scan_not_forge)
        AddToken.NotAToken -> stringResource(R.string.scan_bad_token)
        AddToken.Offline -> stringResource(R.string.scan_offline)
        AddToken.Stored -> stringResource(R.string.scan_stored, host)
    }
}

/** The camera preview with the QR analyzer bound to this screen's lifecycle. */
@Composable
private fun CameraPreview(modifier: Modifier, onText: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val main = remember { ContextCompat.getMainExecutor(context) }
    val providerFuture = remember { ProcessCameraProvider.getInstance(context) }
    DisposableEffect(Unit) {
        onDispose {
            if (providerFuture.isDone) providerFuture.get().unbindAll()
            executor.shutdown()
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PreviewView(ctx).also { view ->
                view.scaleType = PreviewView.ScaleType.FILL_CENTER
                providerFuture.addListener({
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { it.setAnalyzer(executor, QrAnalyzer { text -> main.execute { onText(text) } }) }
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }, main)
            }
        },
    )
}
