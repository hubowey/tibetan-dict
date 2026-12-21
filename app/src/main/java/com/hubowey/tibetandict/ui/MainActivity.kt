package com.hubowey.tibetandict.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ImportContacts
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.data.DictionaryManager
import com.hubowey.tibetandict.data.DictionaryQuery
import com.hubowey.tibetandict.match.SegmentationSettings
import com.hubowey.tibetandict.match.TibetanSegmenter
import com.hubowey.tibetandict.tap.TakeWordAccessibilityService
import com.hubowey.tibetandict.ui.theme.TibetanDictTheme
import com.hubowey.tibetandict.util.LogExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Launcher screen built with Material 3 Expressive components. A spring-driven
 * typewriter splash introduces the app; the user can then import an .mdx, a
 * converted .db or a plain-text glossary, export logs, and query the active
 * dictionary directly from the search box (both Tibetan->Chinese and
 * Chinese->Tibetan). Import, index loading and queries never run on the main
 * thread. No storage permission is required (SAF).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class MainActivity : ComponentActivity() {

    private var tapConnected by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            TibetanDictTheme {
                Root()
            }
        }
    }

    /** Refresh the switch state after returning from system settings. */
    override fun onResume() {
        super.onResume()
        tapConnected = TakeWordAccessibilityService.isEnabled(this)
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

        // Reveal one whole syllable at a time: stepping through UTF-16 code
        // units would split Tibetan combining marks into broken glyphs.
        val steps = remember(title) {
            val out = mutableListOf<String>()
            val sb = StringBuilder()
            for (c in title) {
                sb.append(c)
                if (c == '\u0f0b' || c == '\u0f0d') {
                    out.add(sb.toString())
                    sb.setLength(0)
                }
            }
            if (sb.isNotEmpty()) out.add(sb.toString())
            out
        }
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
            for (i in 1..steps.size) {
                delay(140L)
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
                    text = steps.take(typedCount).joinToString(""),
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
        var indexProgress by remember { mutableIntStateOf(0) }
        var exporting by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf(readStatus()) }
        var dictVersion by remember { mutableIntStateOf(0) }
        var queryText by remember { mutableStateOf("") }
        var outcome by remember { mutableStateOf(DictionaryQuery.Outcome()) }
        var querying by remember { mutableStateOf(false) }
        var params by remember { mutableStateOf(SegmentationSettings.params(context)) }
        var cursorMode by remember { mutableStateOf(SegmentationSettings.cursorMode(context)) }
        var showSettings by remember { mutableStateOf(false) }

        // Debounce typing, and re-run the query whenever the active dictionary
        // or a segmentation parameter changes. Any failure must reset the
        // loading flag, otherwise the search box stays on a spinner forever.
        LaunchedEffect(queryText, dictVersion, params) {
            if (queryText.isBlank()) {
                outcome = DictionaryQuery.Outcome()
                querying = false
                return@LaunchedEffect
            }
            delay(280L)
            querying = true
            try {
                outcome = DictionaryQuery.query(context, queryText, params)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                outcome = DictionaryQuery.Outcome(
                    error = context.getString(R.string.search_query_failed)
                )
            } finally {
                querying = false
            }
        }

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
                    // The grant must also be on the chooser: some targets only
                    // receive the URI permission from the intent they are given.
                    val chooser = Intent.createChooser(
                        send, context.getString(R.string.export_logs_done)
                    ).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(chooser)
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
            indexProgress = 0
            DictionaryManager.importAsync(
                context,
                uri,
                onProgress = { indexProgress = it }
            ) { source, error ->
                importing = false
                indexProgress = 0
                status = readStatus()
                dictVersion++
                scope.launch {
                    val msg = if (source != null) {
                        val stats = DictionaryManager.lastImportStats
                        if (stats != null) {
                            context.getString(
                                R.string.import_glossary_done, stats.headwords, stats.senses
                            )
                        } else {
                            context.getString(R.string.import_success, source.displayName)
                        }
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
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.app_tagline),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center
                    )

                    Spacer(Modifier.height(12.dp))

                    StatusCard(status = status, importing = importing, indexProgress = indexProgress)

                    Spacer(Modifier.height(12.dp))

                    TapServiceCard(
                        enabled = tapConnected,
                        onOpenSettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    )

                    Spacer(Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        AnimatedContent(
                            targetState = importing,
                            transitionSpec = {
                                fadeIn(animationSpec = tween(300)) togetherWith fadeOut(animationSpec = tween(300))
                            },
                            label = "import-button",
                            modifier = Modifier.weight(1f)
                        ) { busy ->
                            if (busy) {
                                Button(
                                    onClick = {},
                                    enabled = false,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(56.dp)
                                ) {
                                    LoadingIndicator(modifier = Modifier.size(24.dp))
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(56.dp)
                                ) {
                                    Icon(Icons.Filled.ImportContacts, contentDescription = null)
                                    Spacer(Modifier.size(8.dp))
                                    Text(stringResource(R.string.import_dict))
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = exportLogs,
                            enabled = !exporting && !importing,
                            modifier = Modifier
                                .weight(1f)
                                .height(56.dp)
                        ) {
                            Text(stringResource(R.string.export_logs))
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    SearchField(
                        text = queryText,
                        onText = { queryText = it },
                        direction = outcome.direction,
                        settingsOpen = showSettings,
                        onToggleSettings = { showSettings = !showSettings }
                    )

                    if (showSettings) {
                        SegmentationPanel(
                            params = params,
                            cursorMode = cursorMode,
                            onParams = { next ->
                                params = next
                                SegmentationSettings.save(context, next)
                            },
                            onCursorMode = { on ->
                                cursorMode = on
                                SegmentationSettings.setCursorMode(context, on)
                            }
                        )
                    }

                    Spacer(Modifier.height(6.dp))

                    SearchResults(
                        outcome = outcome,
                        querying = querying,
                        queryText = queryText,
                        segmentKinds = outcome.segmentKinds,
                        hasDictionary = DictionaryManager.importedFile(context) != null,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )

                    Text(
                        text = stringResource(R.string.import_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    )
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SearchField(
        text: String,
        onText: (String) -> Unit,
        direction: DictionaryQuery.Direction,
        settingsOpen: Boolean,
        onToggleSettings: () -> Unit
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = onText,
            singleLine = true,
            placeholder = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (text.isNotEmpty()) {
                    IconButton(onClick = { onText("") }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.search_clear)
                        )
                    }
                }
            },
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (direction != DictionaryQuery.Direction.NONE) {
                val label = if (direction == DictionaryQuery.Direction.CHINESE) {
                    stringResource(R.string.search_direction_chinese)
                } else {
                    stringResource(R.string.search_direction_tibetan)
                }
                AssistChip(onClick = {}, label = { Text(label) })
            }
            AssistChip(
                onClick = onToggleSettings,
                label = {
                    Text(
                        if (settingsOpen) {
                            stringResource(R.string.settings_hide)
                        } else {
                            stringResource(R.string.settings_title)
                        }
                    )
                }
            )
        }
    }

    /**
     * Persistent controls for the syllable DAG. The same parameters are read by
     * the PROCESS_TEXT entry and the accessibility word picker, so changing
     * them here changes every way of consulting the dictionary.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SegmentationPanel(
        params: TibetanSegmenter.Params,
        cursorMode: Boolean,
        onParams: (TibetanSegmenter.Params) -> Unit,
        onCursorMode: (Boolean) -> Unit
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    stringResource(R.string.settings_granularity),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TibetanSegmenter.Granularity.entries.forEach { mode ->
                        FilterChip(
                            selected = params.granularity == mode,
                            onClick = { onParams(params.copy(granularity = mode)) },
                            label = {
                                Text(
                                    when (mode) {
                                        TibetanSegmenter.Granularity.COARSE ->
                                            stringResource(R.string.granularity_coarse)
                                        TibetanSegmenter.Granularity.PRECISE ->
                                            stringResource(R.string.granularity_precise)
                                        TibetanSegmenter.Granularity.FINE ->
                                            stringResource(R.string.granularity_fine)
                                    }
                                )
                            }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(
                        R.string.settings_long_word,
                        "%.1f".format(params.longWordBias)
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = params.longWordBias.toFloat(),
                    onValueChange = { onParams(params.copy(longWordBias = it.toDouble())) },
                    valueRange = SegmentationSettings.MIN_BIAS..SegmentationSettings.MAX_BIAS
                )
                Text(
                    stringResource(R.string.settings_max_syllables, params.maxSyllables),
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = params.maxSyllables.toFloat(),
                    onValueChange = { onParams(params.copy(maxSyllables = it.toInt())) },
                    valueRange = SegmentationSettings.MIN_SYLLABLES.toFloat()..
                        SegmentationSettings.MAX_SYLLABLES.toFloat(),
                    steps = SegmentationSettings.MAX_SYLLABLES -
                        SegmentationSettings.MIN_SYLLABLES - 1
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.settings_cursor_mode),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            stringResource(R.string.settings_cursor_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = cursorMode, onCheckedChange = onCursorMode)
                }
            }
        }
    }

    @Composable
    private fun SearchResults(
        outcome: DictionaryQuery.Outcome,
        querying: Boolean,
        queryText: String,
        segmentKinds: List<String>,
        hasDictionary: Boolean,
        modifier: Modifier = Modifier
    ) {
        when {
            querying -> Box(modifier, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LoadingIndicator(modifier = Modifier.size(48.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.search_searching),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            !hasDictionary -> InfoText(stringResource(R.string.search_no_dict), modifier)
            outcome.error != null -> InfoText(outcome.error!!, modifier)
            outcome.direction == DictionaryQuery.Direction.NONE ->
                InfoText(stringResource(R.string.search_empty), modifier)
            outcome.hits.isEmpty() && outcome.segments.isEmpty() ->
                InfoText(stringResource(R.string.search_no_result), modifier)
            else -> LazyColumn(
                modifier = modifier,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (outcome.segments.isNotEmpty()) {
                    item { SectionLabel(stringResource(R.string.search_tokenized, outcome.segments.size)) }
                    items(outcome.segments.size) { index ->
                        val (token, hit) = outcome.segments[index]
                        SegmentCard(token, hit, segmentKinds.getOrElse(index) { "WORD" })
                    }
                } else {
                    item { SectionLabel(stringResource(R.string.search_results, outcome.hits.size)) }
                    items(outcome.hits.size) { index -> HitCard(outcome.hits[index], queryText) }
                }
            }
        }
    }

    @Composable
    private fun InfoText(text: String, modifier: Modifier = Modifier) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
        }
    }

    @Composable
    private fun SectionLabel(text: String) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(vertical = 4.dp)
        )
    }

    @Composable
    private fun HitCard(hit: DictionaryQuery.Hit, queryText: String) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        ) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    hit.headword,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(8.dp))
                if (hit.snippet != null) {
                    // Reverse lookup is one-to-many; show the matching excerpt
                    // with the query highlighted so the user can tell why a
                    // headword was returned.
                    Text(
                        stringResource(R.string.search_hit_context),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    HighlightedText(hit.snippet, queryText)
                    Spacer(Modifier.height(10.dp))
                }
                val senses = hit.senses.take(if (hit.snippet != null) 1 else 3)
                if (senses.isEmpty()) {
                    Text("—", style = MaterialTheme.typography.bodyMedium)
                } else {
                    senses.forEachIndexed { index, sense ->
                        if (index > 0) Spacer(Modifier.height(6.dp))
                        Text(
                            sense.plain.take(400),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun HighlightedText(text: String, query: String) {
        val background = MaterialTheme.colorScheme.tertiaryContainer
        val foreground = MaterialTheme.colorScheme.onTertiaryContainer
        val annotated = remember(text, query, background, foreground) {
            buildAnnotatedString {
                append(text)
                val needle = query.trim()
                if (needle.isNotEmpty()) {
                    var at = text.indexOf(needle, ignoreCase = true)
                    while (at >= 0) {
                        addStyle(
                            SpanStyle(
                                background = background,
                                color = foreground,
                                fontWeight = FontWeight.Bold
                            ),
                            at, at + needle.length
                        )
                        at = text.indexOf(needle, at + needle.length, ignoreCase = true)
                    }
                }
            }
        }
        Text(
            annotated,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }

    @Composable
    private fun SegmentCard(token: String, hit: DictionaryQuery.Hit?, kind: String) {
        val isParticle = kind == "PARTICLE"
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    token.trim(),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isParticle) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        isParticle -> stringResource(R.string.segment_particle)
                        else -> hit?.senses?.firstOrNull()?.plain?.take(160)
                            ?: stringResource(R.string.segment_oov)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    @Composable
    private fun StatusCard(status: String, importing: Boolean, indexProgress: Int) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.status_heading),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(Modifier.height(8.dp))
                AnimatedContent(
                    targetState = when {
                        indexProgress > 0 -> stringResource(R.string.indexing, indexProgress)
                        importing -> stringResource(R.string.importing)
                        else -> status
                    },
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
