package com.hubowey.tibetandict.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ImportContacts
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.data.DictionaryManager
import com.hubowey.tibetandict.ui.theme.TibetanDictTheme
import com.hubowey.tibetandict.util.LogExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Launcher screen built with Material 3 Expressive components. A spring-driven
 * typewriter splash introduces the app; the user then picks an .mdx or .db via
 * the system file picker. Import and index loading run on a background thread.
 * No storage permission is required (SAF).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            TibetanDictTheme {
                Root()
            }
        }
    }

    @Composable
    private fun Root() {
        var showSplash by remember { mutableStateOf(true) }
        AnimatedContent(
            targetState = showSplash,
            transitionSpec = {
                fadeIn(animationSpec = tween(400)) togetherWith fadeOut(animationSpec = tween(400))
            },
            label = "splash-transition"
        ) { splash ->
            if (splash) {
                SplashScreen(onFinished = { showSplash = false })
            } else {
                MainScreen()
            }
        }
    }

    /**
     * Expressive typewriter splash: the Tibetan title is typed out one glyph
     * at a time with a blinking caret, then the whole block springs in. Tapping
     * anywhere skips it.
     */
    @Composable
    private fun SplashScreen(onFinished: () -> Unit) {
        val title = stringResource(R.string.splash_title)
        val subtitle = stringResource(R.string.splash_subtitle)
        val tagline = stringResource(R.string.splash_tagline)

        var typedCount by remember { mutableIntStateOf(0) }
        var entered by remember { mutableStateOf(false) }

        val enterScale by animateFloatAsState(
            targetValue = if (entered) 1f else 0.86f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow
            ),
            label = "splash-scale"
        )
        val enterAlpha by animateFloatAsState(
            targetValue = if (entered) 1f else 0f,
            animationSpec = tween(500),
            label = "splash-alpha"
        )

        val caretAlpha by rememberInfiniteTransition(label = "caret").animateFloat(
            initialValue = 1f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(tween(480), RepeatMode.Reverse),
            label = "caret-alpha"
        )

        LaunchedEffect(Unit) {
            entered = true
            for (i in 1..title.length) {
                delay(90L)
                typedCount = i
            }
            delay(900L)
            onFinished()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable { onFinished() },
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.graphicsLayer {
                    scaleX = enterScale
                    scaleY = enterScale
                    alpha = enterAlpha
                }
            ) {
                Text(
                    text = title.take(typedCount),
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center
                )
                // Caret sits on the same baseline row as the typed glyphs.
                Box(
                    modifier = Modifier
                        .height(4.dp)
                        .padding(top = 8.dp)
                        .alpha(caretAlpha)
                        .fillMaxWidth(0.12f)
                ) {
                    Surface(color = MaterialTheme.colorScheme.primary) {
                        Spacer(Modifier.height(4.dp))
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = tagline,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun MainScreen() {
        val context = this@MainActivity
        val snackbarHostState = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()

        var importing by remember { mutableStateOf(false) }
        var exporting by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf(readStatus()) }

        val exportLogs: () -> Unit = {
            exporting = true
            scope.launch {
                val uri = withContext(Dispatchers.IO) { LogExport.export(context) }
                exporting = false
                if (uri == null) {
                    snackbarHostState.showSnackbar(context.getString(R.string.export_logs_empty))
                } else {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(
                        Intent.createChooser(send, context.getString(R.string.export_logs_done))
                    )
                }
            }
        }

        val importLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            importing = true
            DictionaryManager.importAsync(context, uri) { source, error ->
                importing = false
                status = readStatus()
                scope.launch {
                    val msg = if (source != null) {
                        context.getString(R.string.import_success, source.displayName)
                    } else {
                        val detail = error?.message ?: context.getString(R.string.import_failed)
                        android.util.Log.e(
                            "DictImport",
                            "Import failed: ${error?.javaClass?.name}: $detail",
                            error
                        )
                        context.getString(R.string.import_failed_detail, detail)
                    }
                    snackbarHostState.showSnackbar(msg)
                }
            }
        }

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(title = { Text(stringResource(R.string.app_name)) })
            }
        ) { padding ->
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = stringResource(R.string.app_tagline),
                        style = MaterialTheme.typography.displaySmall,
                        textAlign = TextAlign.Center
                    )

                    Spacer(Modifier.height(28.dp))

                    StatusCard(status = status, importing = importing)

                    Spacer(Modifier.height(36.dp))

                    AnimatedContent(
                        targetState = importing,
                        transitionSpec = {
                            fadeIn(animationSpec = tween(300)) togetherWith fadeOut(animationSpec = tween(300))
                        },
                        label = "import-button"
                    ) { busy ->
                        if (busy) {
                            Button(
                                onClick = {},
                                enabled = false,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(64.dp)
                            ) {
                                LoadingIndicator(modifier = Modifier.size(28.dp))
                                Spacer(Modifier.size(16.dp))
                                Text(stringResource(R.string.importing))
                            }
                        } else {
                            FilledTonalButton(
                                onClick = { importLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(64.dp)
                            ) {
                                Icon(Icons.Filled.ImportContacts, contentDescription = null)
                                Spacer(Modifier.size(14.dp))
                                Text(stringResource(R.string.import_dict))
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    OutlinedButton(
                        onClick = exportLogs,
                        enabled = !exporting && !importing,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                    ) {
                        Text(stringResource(R.string.export_logs))
                    }

                    Spacer(Modifier.height(20.dp))

                    Text(
                        text = stringResource(R.string.import_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    @Composable
    private fun StatusCard(status: String, importing: Boolean) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
        ) {
            Column(Modifier.padding(24.dp)) {
                Text(
                    text = stringResource(R.string.status_heading),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(Modifier.height(10.dp))
                AnimatedContent(
                    targetState = if (importing) stringResource(R.string.importing) else status,
                    transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(250)) },
                    label = "status-text"
                ) { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }

    private fun readStatus(): String {
        val file = DictionaryManager.importedFile(this)
        return if (file != null) {
            getString(R.string.import_current, file.name, file.length() / 1024 / 1024)
        } else {
            getString(R.string.import_none)
        }
    }
}
