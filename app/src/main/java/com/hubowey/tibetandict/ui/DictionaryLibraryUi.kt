package com.hubowey.tibetandict.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.data.CatalogItem
import com.hubowey.tibetandict.data.DictionaryCatalogData
import com.hubowey.tibetandict.data.DictionaryDownloader
import com.hubowey.tibetandict.data.DictionaryManager
import com.hubowey.tibetandict.ui.theme.expressiveMorphShape
import com.hubowey.tibetandict.util.AppLocale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Section that lists every installed dictionary with its enable switch inside
 * the settings grouped card. Several dictionaries can be on at once; the query
 * layer receives them as one CompositeDictionarySource, so no rebuild is needed
 * when a switch changes.
 */
@Composable
fun DictionaryLibrarySection(
    library: List<DictionaryManager.InstalledDict>,
    onToggle: (String, Boolean) -> Unit,
    onRemove: (String) -> Unit,
    onDownloadMore: () -> Unit,
    catalog: DictionaryCatalogData? = null
) {
    val enabled = library.count { it.enabled }
    val localeTag = AppLocale.resolved(LocalContext.current)
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SegmentIcon(
                icon = Icons.Filled.Book,
                shape = expressiveMorphShape(enabled > 0),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                container = MaterialTheme.colorScheme.secondaryContainer
            )
            Spacer(Modifier.width(14.dp))
            Text(
                stringResource(R.string.library_title),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f)
            )
            AssistChip(
                onClick = {},
                label = { Text(stringResource(R.string.library_enabled_count, enabled)) }
            )
        }
        if (library.isEmpty()) {
            Text(
                stringResource(R.string.library_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 62.dp, end = 16.dp, bottom = 8.dp)
            )
        } else {
            library.forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 62.dp, end = 16.dp)
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        // Prefer the catalog's localized title so switching
                        // the app language also updates already-installed rows.
                        val label = catalog?.items
                            ?.firstOrNull { it.id == item.id }
                            ?.displayName(localeTag) ?: item.label
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (item.id == DictionaryManager.LOCAL_ID) {
                                stringResource(R.string.library_local)
                            } else {
                                "%.1f MB".format(java.io.File(item.path).length() / 1048576.0)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = item.enabled,
                        onCheckedChange = { onToggle(item.id, it) }
                    )
                    if (item.id != DictionaryManager.LOCAL_ID) {
                        IconButton(onClick = { onRemove(item.id) }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.library_remove),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
        TextButton(
            onClick = onDownloadMore,
            modifier = Modifier.padding(start = 50.dp)
        ) {
            Text(stringResource(R.string.library_download_more))
        }
    }
}

/** First-run download window, also reachable from the library card. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DictionaryDownloadDialog(
    catalog: DictionaryCatalogData,
    installedIds: Set<String>,
    onDismiss: () -> Unit,
    onInstalled: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    // Read from the process-scope holder: dismissing the dialog must not cancel
    // the transfer, and reopening it must show the transfer still running.
    val activeId = DictionaryDownloads.inFlightId
    val progress = DictionaryDownloads.progress

    Dialog(onDismissRequest = { if (activeId == null) onDismiss() }) {
        Card(
            shape = expressiveMorphShape(true),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            )
        ) {
            // Nine dictionaries do not fit on one screen: the card is capped to
            // a fraction of the screen and only the list scrolls, so the title
            // and the "Later" button stay reachable instead of being pushed off
            // the bottom edge.
            val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.78f).dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .padding(20.dp)
            ) {
                Text(
                    stringResource(R.string.library_dialog_title),
                    style = MaterialTheme.typography.headlineSmall
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.library_dialog_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(catalog.items, key = { it.id }) { item ->
                        val installed = item.id in installedIds ||
                            DictionaryDownloader.isInstalled(context, item)
                        val busy = activeId == item.id
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.displayName(AppLocale.resolved(context)),
                                    style = MaterialTheme.typography.titleMedium,
                                    // A long English name used to break mid-word
                                    // ("Tibetan-Chine / se Great") and wrap the row
                                    // past the card edge.
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    stringResource(
                                        R.string.library_size,
                                        item.size / 1048576.0, item.entries
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (installed) {
                                AssistChip(
                                    onClick = {},
                                    label = { Text(stringResource(R.string.library_downloaded)) }
                                )
                            } else {
                                Button(
                                    onClick = {
                                        DictionaryDownloads.start(
                                            context = context,
                                            item = item,
                                            baseUrl = catalog.baseUrl,
                                            onInstalled = {
                                                onInstalled()
                                                onDismiss()
                                            },
                                            onFail = { msg -> onMessage(msg) }
                                        )
                                    },
                                    enabled = activeId == null,
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Text(stringResource(R.string.library_download))
                                }
                            }
                        }
                            if (busy && progress != null) {
                                DownloadProgress(progress!!)
                            }
                    }
                }

                if (activeId == null) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.library_later))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DownloadProgress(state: DictionaryDownloader.State) {
    val fraction = if (state.total > 0) (state.downloaded.toFloat() / state.total) else 0f
    val label = when (state.phase) {
        DictionaryDownloader.Phase.CONNECTING -> stringResource(R.string.library_phase_connecting)
        DictionaryDownloader.Phase.VERIFYING -> stringResource(R.string.library_phase_verifying)
        else -> stringResource(
            R.string.library_phase_downloading, (fraction * 100).toInt()
        )
    }
    Column(Modifier.fillMaxWidth()) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Holds the running download at process scope. Previously the transfer ran on
 * the dialog's remembered scope, so dismissing the dialog cancelled it and left
 * a stale .part file plus an activeId that never cleared.
 */
internal object DictionaryDownloads {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var inFlightId by mutableStateOf<String?>(null)
        private set
    var progress by mutableStateOf<DictionaryDownloader.State?>(null)
        private set

    fun start(
        context: android.content.Context,
        item: CatalogItem,
        baseUrl: String,
        onInstalled: () -> Unit,
        onFail: (String) -> Unit
    ) {
        val app: android.content.Context = context.applicationContext ?: context
        inFlightId = item.id
        progress = DictionaryDownloader.State(0L, item.size, DictionaryDownloader.Phase.CONNECTING)
        scope.launch {
            try {
                val file = DictionaryDownloader.download(app, item, baseUrl) { progress = it }
                DictionaryManager.registerDownload(app, item, file)
                // Make the composite pick up the new dictionary without waiting
                // for the next process start.
                DictionaryManager.ensureLoaded(app) { _, _ -> }
                onInstalled()
            } catch (t: Throwable) {
                onFail(
                    app.getString(
                        R.string.library_failed,
                        t.message ?: t.javaClass.simpleName
                    )
                )
            } finally {
                inFlightId = null
                progress = null
            }
        }
    }
}
