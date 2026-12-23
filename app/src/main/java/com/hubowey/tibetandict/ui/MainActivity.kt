package com.hubowey.tibetandict.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.ImportContacts
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.data.DictionaryCatalog
import com.hubowey.tibetandict.data.DictionaryCatalogData
import com.hubowey.tibetandict.data.DictionaryDb
import com.hubowey.tibetandict.data.DictionaryManager
import com.hubowey.tibetandict.data.DictionaryQuery
import com.hubowey.tibetandict.data.Flashcard
import com.hubowey.tibetandict.data.FlashcardStore
import com.hubowey.tibetandict.match.SegmentationSettings
import com.hubowey.tibetandict.match.TibetanSegmenter
import com.hubowey.tibetandict.tap.TakeWordAccessibilityService
import com.hubowey.tibetandict.ui.theme.FrostedPrefs
import com.hubowey.tibetandict.ui.theme.TibetanDictTheme
import com.hubowey.tibetandict.ui.theme.expressiveContentTransform
import com.hubowey.tibetandict.ui.theme.expressiveFade
import com.hubowey.tibetandict.ui.theme.expressiveMorphShape
import com.hubowey.tibetandict.util.AppLocale
import com.hubowey.tibetandict.util.LogExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Launcher screen built with Material 3 Expressive components. A typewriter
 * splash introduces the app; users can manage dictionaries and query in-app.
 * Import, index loading and queries never run on the main thread.
 */
class MainActivity : ComponentActivity() {

    companion object {
        private const val REPOSITORY_URL = "https://github.com/hubowey/tibetan-dict"
    }

    private var tapConnected by mutableStateOf(false)
    private var frosted by mutableStateOf(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        frosted = FrostedPrefs.enabled(this)

        setContent {
            TibetanDictTheme(frosted = frosted) {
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
        val motion = MaterialTheme.motionScheme
        var showSplash by remember { mutableStateOf(true) }
        AnimatedContent(
            targetState = showSplash,
            transitionSpec = { expressiveContentTransform(motion) },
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
     * Typewriter splash: the Tibetan title is revealed syllable by syllable
     * with a blinking caret. Tapping anywhere skips it.
     */
    @Composable
    private fun SplashScreen(onFinished: () -> Unit) {
        val title = stringResource(R.string.splash_title)
        val subtitle = stringResource(R.string.splash_subtitle)
        val tagline = stringResource(R.string.splash_tagline)

        // Reveal the title one grapheme cluster at a time so the splash really
        // looks like someone typing it. Two earlier versions were wrong:
        // stepping UTF-16 code units split Tibetan stacking marks into broken
        // glyphs, and stepping whole syllables (with a tsheg/shad only every
        // few frames) finished the line in under half a second, which reads as
        // "no typing animation at all".
        val steps = remember(title) {
            val clusters = mutableListOf<String>()
            try {
                val iterator = java.text.BreakIterator.getCharacterInstance()
                iterator.setText(title)
                var start = iterator.first()
                var end = iterator.next()
                while (end != java.text.BreakIterator.DONE) {
                    clusters.add(title.substring(start, end))
                    start = end
                    end = iterator.next()
                }
            } catch (_: Throwable) {
                clusters.clear()
            }
            if (clusters.size > 1) clusters else title.map { it.toString() }
        }
        var typedCount by remember { mutableIntStateOf(0) }
        var entered by remember { mutableStateOf(false) }

        val enterScale by animateFloatAsState(
            targetValue = if (entered) 1f else 0.86f,
            animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
            label = "splash-scale"
        )
        val enterAlpha by animateFloatAsState(
            targetValue = if (entered) 1f else 0f,
            animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
            label = "splash-alpha"
        )

        val caretAlpha by rememberInfiniteTransition(label = "caret").animateFloat(
            initialValue = 1f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse),
            label = "caret-alpha"
        )

        LaunchedEffect(Unit) {
            entered = true
            // A short beat before the first keystroke, then one glyph per beat.
            // Syllable boundaries (tsheg / shad) get a longer beat, the way a
            // person typing Tibetan pauses between syllables. The pace sits
            // between the two earlier attempts: 115ms per syllable read as "no
            // animation at all", 165ms per glyph felt sluggish, so this is
            // ~70ms per glyph with the title fully typed in under two seconds.
            delay(120L)
            for (i in 1..steps.size) {
                typedCount = i
                val last = steps[i - 1].lastOrNull()
                delay(if (last == '\u0f0b' || last == '\u0f0d') 115L else 70L)
            }
            delay(450L)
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = steps.take(typedCount).joinToString(""),
                        style = MaterialTheme.typography.displayMedium,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center
                    )
                    if (typedCount < steps.size) {
                        Surface(
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(width = 2.dp, height = 38.dp)
                                .alpha(caretAlpha),
                            color = MaterialTheme.colorScheme.primary
                        ) {}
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

    // LoadingIndicator is one of the few APIs still marked experimental in
    // Material 3 1.5.0; everything else in this screen is stable.
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun MainScreen() {
        val context = this@MainActivity
        val motion = MaterialTheme.motionScheme
        val snackbarHostState = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()

        var importing by remember { mutableStateOf(false) }
        var indexProgress by remember { mutableIntStateOf(0) }
        var exporting by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("") }
        var dictVersion by remember { mutableIntStateOf(0) }
        var queryText by remember { mutableStateOf("") }
        var outcome by remember { mutableStateOf(DictionaryQuery.Outcome()) }
        var querying by remember { mutableStateOf(false) }
        var params by remember { mutableStateOf(SegmentationSettings.params(context)) }
        var cursorMode by remember { mutableStateOf(SegmentationSettings.cursorMode(context)) }
        var popupSeconds by remember { mutableStateOf(SegmentationSettings.popupSeconds(context)) }
        var selectedTab by remember { mutableIntStateOf(0) }
        var flashcards by remember { mutableStateOf<List<Flashcard>>(emptyList()) }
        var autoRecord by remember { mutableStateOf(FlashcardStore.autoRecordEnabled(context)) }
        var revealedFlashcardId by remember { mutableStateOf<String?>(null) }
        var library by remember { mutableStateOf<List<DictionaryManager.InstalledDict>>(emptyList()) }
        var catalog by remember { mutableStateOf<DictionaryCatalogData?>(null) }
        var showDownload by remember { mutableStateOf(!DictionaryManager.hasAny(context)) }
        var showLanguageDialog by remember { mutableStateOf(false) }
        var showAbout by remember { mutableStateOf(false) }

        // The catalog is a tiny JSON file in the repository; a bundled fallback
        // keeps the download window usable when the raw host is unreachable.
        // Status, library and deck are all prefs/file reads. Doing them inside
        // remember() ran that IO on the main thread of the first frame; load
        // them off the main thread and publish once they are ready.
        LaunchedEffect(Unit) {
            val initial = withContext(Dispatchers.IO) {
                InitialState(
                    status = readStatus(),
                    library = DictionaryManager.installed(context),
                    flashcards = FlashcardStore.load(context)
                )
            }
            status = initial.status
            library = initial.library
            flashcards = initial.flashcards
        }

        LaunchedEffect(Unit) { catalog = DictionaryCatalog.load() }

        // Shadow-index builds report their progress from a background loader;
        // clear the observer when this screen leaves the composition.
        DisposableEffect(Unit) {
            DictionaryManager.setIndexProgressListener { progress ->
                if (progress == DictionaryManager.INDEX_READY) {
                    dictVersion++
                } else {
                    indexProgress = progress.coerceAtLeast(0)
                }
            }
            onDispose { DictionaryManager.setIndexProgressListener(null) }
        }
        DisposableEffect(context) {
            val stopObserving = FlashcardStore.observe(context) { flashcards = it }
            onDispose { stopObserving() }
        }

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
            val result = try {
                DictionaryQuery.query(context, queryText, params).also { outcome = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                DictionaryQuery.Outcome(
                    error = context.getString(R.string.search_query_failed)
                ).also { outcome = it }
            } finally {
                querying = false
            }
            val answer = FlashcardStore.answerFor(result, context)
            if (answer != null) {
                delay(700L)
                // delay() is cancellable, so a newer keystroke has already
                // replaced this effect and the stale answer is never stored.
                flashcards = withContext(Dispatchers.IO) {
                    FlashcardStore.recordSearchIfEnabled(context, queryText, answer)
                }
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
            DictionaryManager.importAsync(context, uri) { source, error ->
                importing = false
                indexProgress = 0
                status = readStatus()
                library = DictionaryManager.installed(context)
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
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = {
                        IconButton(onClick = { showLanguageDialog = true }) {
                            Icon(
                                Icons.Filled.Language,
                                contentDescription = stringResource(R.string.language_switch)
                            )
                        }
                        IconButton(onClick = { showAbout = true }) {
                            Icon(
                                Icons.Filled.Info,
                                contentDescription = stringResource(R.string.about_title)
                            )
                        }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_search)) }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Filled.Book, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_flashcards)) }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Filled.Tune, contentDescription = null) },
                        label = { Text(stringResource(R.string.nav_settings)) }
                    )
                }
            }
        ) { padding ->
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (selectedTab == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        SearchField(
                            text = queryText,
                            onText = { queryText = it }
                        )
                        Spacer(Modifier.height(8.dp))
                        SearchResults(
                            outcome = outcome,
                            querying = querying,
                            queryText = queryText,
                            segmentKinds = outcome.segmentKinds,
                            hasDictionary = library.any { it.enabled },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                } else if (selectedTab == 1) {
                    FlashcardsScreen(
                        cards = flashcards,
                        autoRecord = autoRecord,
                        onAutoRecord = { on ->
                            autoRecord = on
                            FlashcardStore.setAutoRecordEnabled(context, on)
                        },
                        revealedCardId = revealedFlashcardId,
                        onReveal = { revealedFlashcardId = it },
                        onReview = { id, remembered ->
                            flashcards = FlashcardStore.review(context, id, remembered)
                            revealedFlashcardId = null
                        },
                        onRemove = { id ->
                            flashcards = FlashcardStore.remove(context, id)
                            revealedFlashcardId = null
                        }
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SegmentedCard {
                            SegmentHeader(stringResource(R.string.settings_group_dictionary))
                            StatusSection(
                                status = status,
                                importing = importing,
                                indexProgress = indexProgress
                            )
                            SegmentDivider()
                            DictionaryLibrarySection(
                                library = library,
                                onToggle = { id, on ->
                                    if (!on && library.count { it.enabled } == 1) {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                context.getString(R.string.library_all_off)
                                            )
                                        }
                                    } else {
                                        library = DictionaryManager.setEnabled(context, id, on)
                                        dictVersion++
                                    }
                                },
                                onRemove = { id ->
                                    library = DictionaryManager.remove(context, id)
                                    status = readStatus()
                                    dictVersion++
                                },
                                onDownloadMore = { showDownload = true },
                                catalog = catalog
                            )
                        }
                        SegmentedCard {
                            SegmentHeader(stringResource(R.string.settings_group_lookup))
                            TapServiceSection(
                                enabled = tapConnected,
                                onOpenSettings = {
                                    // Guarded: some OEM builds ship without the
                                    // accessibility settings activity, and an
                                    // unguarded startActivity there took the app
                                    // down from the settings tab.
                                    try {
                                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    } catch (_: Throwable) {
                                        // The row keeps showing its own state.
                                    }
                                }
                            )
                            SegmentDivider()
                            SegmentationSection(
                                params = params,
                                cursorMode = cursorMode,
                                popupSeconds = popupSeconds,
                                onParams = { next ->
                                    params = next
                                    SegmentationSettings.save(context, next)
                                },
                                onCursorMode = { on ->
                                    cursorMode = on
                                    SegmentationSettings.setCursorMode(context, on)
                                },
                                onPopupSeconds = { seconds ->
                                    popupSeconds = seconds
                                    SegmentationSettings.setPopupSeconds(context, seconds)
                                }
                            )
                        }
                        SegmentedCard {
                            SegmentHeader(stringResource(R.string.settings_group_appearance))
                            SegmentRow(
                                icon = Icons.Filled.BlurOn,
                                title = stringResource(R.string.settings_frosted),
                                subtitle = stringResource(R.string.settings_frosted_hint),
                                trailing = {
                                    Switch(
                                        checked = frosted,
                                        onCheckedChange = { on ->
                                            frosted = on
                                            FrostedPrefs.set(context, on)
                                        }
                                    )
                                }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            AnimatedContent(
                                targetState = importing,
                                transitionSpec = { expressiveFade(motion) },
                                label = "import-button",
                                modifier = Modifier.weight(1f)
                            ) { busy ->
                                if (busy) {
                                    Button(
                                        onClick = {},
                                        enabled = false,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(56.dp)
                                    ) {
                                        LoadingIndicator(modifier = Modifier.size(24.dp))
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                                        shapes = ButtonDefaults.shapes(),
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
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(56.dp)
                            ) {
                                Text(stringResource(R.string.export_logs))
                            }
                        }
                        Text(
                            text = stringResource(R.string.import_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Start,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                        )
                    }
                }
                if (showLanguageDialog) {
                    LanguageDialog(
                        current = AppLocale.current(context),
                        onSelect = { tag ->
                            showLanguageDialog = false
                            if (tag != AppLocale.current(context)) {
                                AppLocale.set(context, tag)
                                context.recreate()
                            }
                        },
                        onDismiss = { showLanguageDialog = false }
                    )
                }
                if (showAbout) {
                    AboutDialog(
                        onDismiss = { showAbout = false },
                        onOpenRepository = {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPOSITORY_URL)))
                            } catch (_: Exception) {
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        context.getString(R.string.about_open_failed)
                                    )
                                }
                            }
                        }
                    )
                }
                if (showDownload) {
                    catalog?.let { cat ->
                        DictionaryDownloadDialog(
                            catalog = cat,
                            installedIds = library.map { it.id }.toSet(),
                            onDismiss = { showDownload = false },
                            onInstalled = {
                                library = DictionaryManager.installed(context)
                                status = readStatus()
                                dictVersion++
                            },
                            onMessage = { msg ->
                                scope.launch { snackbarHostState.showSnackbar(msg) }
                            }
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun SearchField(
        text: String,
        onText: (String) -> Unit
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
    }

    /**
     * Persistent controls for the segmenter. The same parameters are read by
     * the PROCESS_TEXT entry and live cursor lookup, so changing
     * them here changes every way of consulting the dictionary.
     */
    @Composable
    private fun SegmentationSection(
        params: TibetanSegmenter.Params,
        cursorMode: Boolean,
        popupSeconds: Int,
        onParams: (TibetanSegmenter.Params) -> Unit,
        onCursorMode: (Boolean) -> Unit,
        onPopupSeconds: (Int) -> Unit
    ) {
        val options = remember {
            (SegmentationSettings.MIN_POPUP_SECONDS..SegmentationSettings.MAX_POPUP_SECONDS)
                .toList() + SegmentationSettings.POPUP_STICKY
        }
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SegmentIcon(
                    icon = Icons.Filled.Tune,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    container = MaterialTheme.colorScheme.secondaryContainer
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.bodyLarge
                )
            }
            Column(Modifier.padding(start = 62.dp, end = 16.dp)) {
                Text(
                    stringResource(R.string.settings_max_syllables, params.maxSyllables),
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = params.maxSyllables.toFloat().coerceIn(
                        SegmentationSettings.MIN_SYLLABLES.toFloat(),
                        SegmentationSettings.MAX_SYLLABLES.toFloat()
                    ),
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
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.settings_popup_timeout),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    stringResource(R.string.settings_popup_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                // Five labels do not fit one screen width on every phone, and a
                // squeezed row of chips is worse than a scrollable one.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    options.forEach { seconds ->
                        FilterChip(
                            selected = popupSeconds == seconds,
                            onClick = { onPopupSeconds(seconds) },
                            label = {
                                Text(
                                    if (seconds == SegmentationSettings.POPUP_STICKY) {
                                        stringResource(R.string.settings_popup_sticky)
                                    } else {
                                        stringResource(
                                            R.string.settings_popup_seconds,
                                            seconds
                                        )
                                    }
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun SearchResults(
        outcome: DictionaryQuery.Outcome,
        querying: Boolean,
        queryText: String,
        segmentKinds: List<String>,
        hasDictionary: Boolean,
        modifier: Modifier = Modifier
    ) {
        val motion = MaterialTheme.motionScheme
        val stateKey = when {
            querying -> "querying"
            !hasDictionary -> "no_dict"
            outcome.error != null -> "error"
            outcome.direction == DictionaryQuery.Direction.NONE -> "empty"
            outcome.hits.isEmpty() && outcome.segments.isEmpty() -> "no_result"
            outcome.segments.isNotEmpty() -> "segments"
            else -> "hits"
        }
        AnimatedContent(
            targetState = stateKey,
            transitionSpec = { expressiveFade(motion) },
            label = "search-results",
            modifier = modifier
        ) {
            when {
                querying -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ContainedLoadingIndicator()
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.search_searching),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                !hasDictionary -> InfoText(stringResource(R.string.search_no_dict), Modifier.fillMaxSize())
                outcome.error != null -> InfoText(outcome.error, Modifier.fillMaxSize())
                outcome.direction == DictionaryQuery.Direction.NONE ->
                    InfoText(stringResource(R.string.search_empty), Modifier.fillMaxSize())
                outcome.hits.isEmpty() && outcome.segments.isEmpty() ->
                    InfoText(stringResource(R.string.search_no_result), Modifier.fillMaxSize())
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (outcome.segments.isNotEmpty()) {
                        item {
                            SegmentedTokenCard(
                                segments = outcome.segments,
                                segmentKinds = segmentKinds,
                                modifier = Modifier.animateItem(
                                    MaterialTheme.motionScheme.defaultEffectsSpec(),
                                    spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                        visibilityThreshold = IntOffset.VisibilityThreshold
                                    ),
                                    MaterialTheme.motionScheme.fastEffectsSpec()
                                )
                            )
                        }
                    } else {
                        val notice = outcome.notice
                        if (notice != null) {
                            item { InfoText(notice, Modifier.fillMaxWidth()) }
                        }
                        item { SectionLabel(stringResource(R.string.search_results, outcome.hits.size)) }
                        items(outcome.hits.size) { index ->
                            HitCard(
                                outcome.hits[index],
                                queryText,
                                Modifier.animateItem(
                                    MaterialTheme.motionScheme.defaultEffectsSpec(),
                                    spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                        visibilityThreshold = IntOffset.VisibilityThreshold
                                    ),
                                    MaterialTheme.motionScheme.fastEffectsSpec()
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun FlashcardsScreen(
        cards: List<Flashcard>,
        autoRecord: Boolean,
        onAutoRecord: (Boolean) -> Unit,
        revealedCardId: String?,
        onReveal: (String) -> Unit,
        onReview: (String, Boolean) -> Unit,
        onRemove: (String) -> Unit
    ) {
        val now = System.currentTimeMillis()
        val dueCards = cards.filter { it.dueAt <= now }.sortedBy { it.createdAt }
        val current = dueCards.firstOrNull()
        val revealed = current?.id == revealedCardId

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                stringResource(R.string.flashcards_title),
                style = MaterialTheme.typography.headlineMedium
            )
            Text(
                stringResource(R.string.flashcards_progress, dueCards.size, cards.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stringResource(R.string.flashcards_auto_record),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = autoRecord, onCheckedChange = onAutoRecord)
            }

            if (current == null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Column(Modifier.padding(20.dp)) {
                        Text(
                            stringResource(
                                if (cards.isEmpty()) {
                                    R.string.flashcards_empty
                                } else {
                                    R.string.flashcards_none_due
                                }
                            ),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.flashcards_auto_add_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(22.dp)
                    ) {
                        Text(
                            stringResource(
                                if (revealed) {
                                    R.string.flashcard_back_label
                                } else {
                                    R.string.flashcard_front_label
                                }
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            if (revealed) current.back else current.front,
                            style = if (revealed) {
                                MaterialTheme.typography.bodyLarge
                            } else {
                                MaterialTheme.typography.headlineMedium
                            }
                        )
                        Spacer(Modifier.height(20.dp))
                        if (revealed) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onReview(current.id, false) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.flashcard_again))
                                }
                                FilledTonalButton(
                                    onClick = { onReview(current.id, true) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.flashcard_remembered))
                                }
                            }
                            TextButton(
                                onClick = { onRemove(current.id) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.flashcard_remove))
                            }
                        } else {
                            FilledTonalButton(
                                onClick = { onReveal(current.id) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.flashcard_show_answer))
                            }
                        }
                    }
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
    private fun HitCard(
        hit: DictionaryQuery.Hit,
        queryText: String,
        modifier: Modifier = Modifier
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val identity = remember(hit.headword, hit.snippet, hit.dictionaryId) {
            "${hit.headword}\n${hit.snippet ?: ""}\n${hit.dictionaryId ?: ""}"
        }
        var expanded by remember(identity) { mutableStateOf(false) }
        var fullSenses by remember(identity) { mutableStateOf<List<DictionaryDb.Sense>>(emptyList()) }
        var loadingFull by remember(identity) { mutableStateOf(false) }

        // Reverse hits carry only the matched gloss unit in the index; the full
        // article is fetched from the owning dictionary when the user expands.
        val senses = if (fullSenses.isNotEmpty()) fullSenses else hit.senses
        val canExpand = senses.size > 1 || senses.any { it.plain.length > 160 } ||
            hit.dictionaryId != null

        fun toggleExpanded() {
            if (expanded) {
                expanded = false
            } else {
                expanded = true
                if (hit.dictionaryId != null && hit.snippet != null && fullSenses.isEmpty()) {
                    loadingFull = true
                    scope.launch {
                        fullSenses = DictionaryQuery.fullSenses(context, hit)
                        loadingFull = false
                    }
                }
            }
        }

        Card(
            modifier = modifier
                .fillMaxWidth()
                .then(if (canExpand) Modifier.clickable { toggleExpanded() } else Modifier),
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
                val shown = when {
                    hit.snippet != null -> if (expanded) senses else emptyList()
                    expanded -> senses
                    else -> senses.take(1)
                }
                if (shown.isEmpty() && hit.snippet == null && !loadingFull) {
                    Text("—", style = MaterialTheme.typography.bodyMedium)
                } else {
                    shown.forEachIndexed { index, sense ->
                        if (index > 0) Spacer(Modifier.height(8.dp))
                        Text(
                            sense.plain,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = if (expanded) Int.MAX_VALUE else 6,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (loadingFull) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.search_loading_full),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (canExpand) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(
                            if (expanded) R.string.search_show_less else R.string.search_show_full
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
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

    /**
     * One grouped card for a segmented sentence: a colour-coded ribbon of the
     * original sentence on top, followed by inset-divided rows explaining each
     * part. Replaces the stack of loose per-token cards.
     */
    @Composable
    private fun SegmentedTokenCard(
        segments: List<Pair<String, DictionaryQuery.Hit?>>,
        segmentKinds: List<String>,
        modifier: Modifier = Modifier
    ) {
        var expandedIndex by remember { mutableIntStateOf(-1) }
        val wordBg = MaterialTheme.colorScheme.tertiaryContainer
        val wordFg = MaterialTheme.colorScheme.onTertiaryContainer
        val particleBg = MaterialTheme.colorScheme.surfaceContainerHigh
        val particleFg = MaterialTheme.colorScheme.onSurfaceVariant
        val oovBg = MaterialTheme.colorScheme.surfaceContainerHighest
        val oovFg = MaterialTheme.colorScheme.onSurfaceVariant
        val ribbon = remember(segments, segmentKinds, wordBg, wordFg, particleBg, particleFg, oovBg, oovFg) {
            buildAnnotatedString {
                segments.forEachIndexed { index, (token, hit) ->
                    val isParticle = segmentKinds.getOrElse(index) { "WORD" } == "PARTICLE"
                    val bg = when {
                        isParticle -> particleBg
                        hit == null -> oovBg
                        else -> wordBg
                    }
                    val fg = when {
                        isParticle -> particleFg
                        hit == null -> oovFg
                        else -> wordFg
                    }
                    withStyle(SpanStyle(background = bg, color = fg, fontWeight = FontWeight.Bold)) {
                        append(token.trim())
                    }
                }
            }
        }
        SegmentedCard(modifier) {
            SegmentHeader(stringResource(R.string.search_tokenized, segments.size))
            Text(
                ribbon,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            )
            SegmentDivider()
            segments.forEachIndexed { index, (token, hit) ->
                if (index > 0) SegmentDivider()
                val isParticle = segmentKinds.getOrElse(index) { "WORD" } == "PARTICLE"
                val meaning = when {
                    isParticle -> stringResource(R.string.segment_particle)
                    else -> hit?.senses?.joinToString("\n") { it.plain.trim() }
                        ?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.segment_oov)
                }
                val canExpand = meaning.length > 80 || (hit?.senses?.size ?: 0) > 1
                val expanded = expandedIndex == index
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (canExpand) Modifier.clickable {
                            expandedIndex = if (expanded) -1 else index
                        } else Modifier)
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            modifier = Modifier.size(32.dp),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    "${index + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Text(
                            token.trim(),
                            style = MaterialTheme.typography.titleMedium,
                            color = if (isParticle) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        meaning,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (canExpand) {
                        Text(
                            stringResource(
                                if (expanded) R.string.search_show_less else R.string.search_show_full
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    @Composable
    private fun StatusSection(status: String, importing: Boolean, indexProgress: Int) {
        val motion = MaterialTheme.motionScheme
        val busy = importing || indexProgress > 0
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(
                    targetState = busy,
                    transitionSpec = { expressiveFade(motion) },
                    label = "status-icon"
                ) { active ->
                    SegmentIcon(
                        icon = if (active) Icons.Filled.Sync else Icons.Filled.CheckCircle,
                        shape = expressiveMorphShape(active, "status-icon-shape"),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        container = MaterialTheme.colorScheme.primaryContainer
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.status_heading),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    AnimatedContent(
                        targetState = when {
                            indexProgress > 0 -> stringResource(R.string.indexing, indexProgress)
                            importing -> stringResource(R.string.importing)
                            else -> status
                        },
                        transitionSpec = { expressiveFade(motion) },
                        label = "status-text"
                    ) { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = busy,
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                        visibilityThreshold = IntSize.VisibilityThreshold
                    )
                ) + fadeIn(animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                        visibilityThreshold = IntSize.VisibilityThreshold
                    )
                ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec())
            ) {
                // Stable progress bar. The Expressive wavy variant keeps a
                // constantly changing amplitude/wavelength alive inside a
                // container whose height animates in from zero, which is
                // where the settings tab used to die while the Chinese
                // reverse index was being built.
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                )
            }
        }
    }

    private data class InitialState(
        val status: String,
        val library: List<DictionaryManager.InstalledDict>,
        val flashcards: List<Flashcard>
    )

    private fun readStatus(): String {
        val enabled = DictionaryManager.installed(this).filter { it.enabled }
        return if (enabled.isEmpty()) {
            getString(R.string.import_none)
        } else {
            getString(R.string.status_active, enabled.joinToString(" + ") { it.label })
        }
    }

}
