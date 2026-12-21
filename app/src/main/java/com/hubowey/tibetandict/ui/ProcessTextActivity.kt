package com.hubowey.tibetandict.ui

import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.data.DictionaryManager
import com.hubowey.tibetandict.data.DictionaryDb
import com.hubowey.tibetandict.match.SegmentationSettings
import com.hubowey.tibetandict.match.TibetanMatcher
import com.hubowey.tibetandict.match.TibetanSegmenter
import com.hubowey.tibetandict.ui.theme.TibetanDictTheme

/**
 * Entry point for the system text-selection menu and share sheet, rendered
 * with Material 3 Expressive. Loading and matching run off the main thread.
 */
class ProcessTextActivity : ComponentActivity() {

    private var resultState by mutableStateOf<UiState>(UiState.Loading)

    private sealed interface UiState {
        data object Loading : UiState
        data class Error(val message: String) : UiState
        data class Result(val status: String, val body: String, val senses: List<DictionaryDb.Sense>) : UiState
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val text = when (intent.action) {
            Intent.ACTION_PROCESS_TEXT ->
                intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_SEND ->
                intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }

        setContent {
            TibetanDictTheme {
                ResultScreen(state = resultState)
            }
        }

        if (text.isNullOrBlank()) {
            resultState = UiState.Error(getString(R.string.no_text))
            return
        }

        DictionaryManager.ensureLoaded(this) { source, error ->
            if (isFinishing || isDestroyed) return@ensureLoaded
            if (source == null) {
                resultState = UiState.Error(
                    if (error != null) getString(R.string.load_failed_detail, error.message ?: "")
                    else getString(R.string.db_missing_hint)
                )
                return@ensureLoaded
            }
            val matcher = TibetanMatcher(source)
            val params = SegmentationSettings.params(this)
            Thread({
                try {
                    val r = render(matcher, text, params)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) resultState = r
                    }
                } catch (t: Throwable) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            resultState = UiState.Error(t.message ?: text)
                        }
                    }
                }
            }, "dict-match").start()
        }
    }

    private fun render(
        matcher: TibetanMatcher,
        text: String,
        params: TibetanSegmenter.Params
    ): UiState {
        val trimmed = text.trim()
        val isLong = TibetanSegmenter.isLongSentence(trimmed)
        if (isLong) {
            val pairs = matcher.matchSentence(trimmed, params)
            val sb = StringBuilder()
            for ((token, res) in pairs) {
                sb.append(token).append("\n")
                val meaning = if (res.tier == "particle") {
                    getString(R.string.segment_particle)
                } else {
                    res.entry?.senses?.firstOrNull()?.plain?.take(80)
                }
                sb.append("  → ").append(meaning ?: "—").append("\n\n")
            }
            return UiState.Result(getString(R.string.segmented_count, pairs.size), sb.toString(), emptyList())
        }

        val res = matcher.match(trimmed)
        val entry = res.entry ?: return UiState.Result(getString(R.string.no_match), trimmed, emptyList())
        val tierLabel = when (res.tier) {
            "A" -> getString(R.string.tier_exact)
            "B" -> getString(R.string.tier_stem)
            "C" -> getString(R.string.tier_guess)
            "D" -> getString(R.string.tier_similar)
            "Chinese" -> getString(R.string.tier_reverse)
            else -> ""
        }
        val status = getString(R.string.match_header, tierLabel, entry.headword)
        return UiState.Result(status, "", entry.senses)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ResultScreen(state: UiState) {
        Scaffold(
            topBar = {
                TopAppBar(title = { Text(stringResource(R.string.process_text_label)) })
            }
        ) { padding ->
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                when (state) {
                    is UiState.Loading -> LoadingView()
                    is UiState.Error -> MessageView(state.message)
                    is UiState.Result -> ResultView(state)
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun LoadingView() {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LoadingIndicator(modifier = Modifier.size(64.dp))
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.loading),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    @Composable
    private fun MessageView(message: String) {
        Column(Modifier.padding(24.dp)) {
            Text(message, style = MaterialTheme.typography.bodyLarge)
        }
    }

    @Composable
    private fun ResultView(state: UiState.Result) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            AssistChip(onClick = {}, label = { Text(state.status) })
            Spacer(Modifier.height(16.dp))

            when {
                state.senses.size == 1 -> DefinitionHtml(state.senses.first().html)
                state.senses.size > 1 -> Senselist(state.senses)
                else -> Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Text(
                        state.body,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
        }
    }

    @Composable
    private fun DefinitionHtml(html: String) {
        Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface
                )
            ) {
                AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                        settings.apply {
                            builtInZoomControls = true
                            displayZoomControls = false
                            defaultFontSize = 16
                        }
                        loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                    }
                },
                // WebView measures to zero under an unconstrained wrap_content
                // inside a scrolling Column; give it a guaranteed minimum.
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp)
            )
        }
    }

    @Composable
    private fun Senselist(senses: List<DictionaryDb.Sense>) {
        Column {
            senses.forEach { sense ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Text(
                        sense.plain,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Keep the cached dictionary alive across activity restarts.
    }
}
