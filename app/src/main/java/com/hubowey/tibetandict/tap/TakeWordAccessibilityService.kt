package com.hubowey.tibetandict.tap

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.data.DictionaryManager
import com.hubowey.tibetandict.data.DictionaryQuery
import com.hubowey.tibetandict.data.FlashcardStore
import com.hubowey.tibetandict.match.SegmentationSettings
import com.hubowey.tibetandict.util.AppLocale
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

/**
 * Reads caret text-selection events to show live Tibetan word definitions.
 * Lookups use the existing offline DictionaryQuery pipeline.
 */
class TakeWordAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "TapWord"
        private const val CARET_DEBOUNCE_MS = 160L

        @Volatile
        var isConnected = false
            private set

        fun isEnabled(context: Context): Boolean {
            if (isConnected) return true
            val name = ComponentName(context, TakeWordAccessibilityService::class.java)
            val enabled = try {
                Settings.Secure.getString(
                    context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            } catch (_: Throwable) {
                null
            } ?: return false
            val short = name.flattenToShortString()
            val full = name.flattenToString()
            return enabled.split(':').any { it.equals(short, true) || it.equals(full, true) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private val palette by lazy { tapPalette(this) }
    private var popup: TapPopupCard? = null
    private var caretSeq = 0
    private var lastWord: String? = null
    private var pendingText = ""
    private var pendingCaret = 0
    private val caretTask = Runnable { processCaret(pendingText, pendingCaret) }
    // One worker for every caret lookup. Starting a thread per caret move let
    // fast cursor movement queue up lookups that all rendered afterwards.
    private val queryExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tap-caret-query")
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isConnected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !SegmentationSettings.cursorMode(this)) return
        if (isCaretEvent(event.eventType)) onCaretEvent(event)
    }

    private fun isCaretEvent(type: Int): Boolean = when (type) {
        AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
        AccessibilityEvent.TYPE_VIEW_FOCUSED,
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
        AccessibilityEvent.TYPE_VIEW_CLICKED,
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> true
        else -> false
    }

    private data class TextSnapshot(val text: String, val caret: Int, val via: String)

    // Full text cache per field, used to reconstruct the string from incremental
    // TYPE_VIEW_TEXT_CHANGED events when node.text is null or truncated.
    private val fieldTextCache = HashMap<String, String>()
    private var lastDiagAt = 0L
    private var lastWindowWalkAt = 0L

    @Suppress("DEPRECATION")
    private fun onCaretEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString()
        if (pkg == packageName) return
        val source = try { event.source } catch (_: Throwable) { null }
        val cls = try { source?.className?.toString() } catch (_: Throwable) { null }
        val viewId = try { source?.viewIdResourceName } catch (_: Throwable) { null }
        try {
            val snapshot = resolveSnapshot(event, pkg, source, cls, viewId)
            diagnose(event, pkg, cls, snapshot)
            if (snapshot == null || snapshot.text.isBlank() || snapshot.caret < 0) return
            pendingText = snapshot.text
            pendingCaret = snapshot.caret.coerceAtMost(snapshot.text.length)
            caretSeq++
            handler.removeCallbacks(caretTask)
            handler.postDelayed(caretTask, CARET_DEBOUNCE_MS)
        } finally {
            if (source != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                try { source.recycle() } catch (_: Throwable) {}
            }
        }
    }

    /**
     * Resolves the full text and caret offset from several sources in order of
     * reliability. Standard TextView/EditText works on step 1; incremental
     * reconstruction and the active-window walk cover editors that emit partial
     * or unusual accessibility events.
     */
    @Suppress("DEPRECATION")
    private fun resolveSnapshot(
        event: AccessibilityEvent,
        pkg: String?,
        source: AccessibilityNodeInfo?,
        cls: String?,
        viewId: String?
    ): TextSnapshot? {
        val cacheKey = listOf(pkg, cls, viewId).joinToString("|")
        if (fieldTextCache.size > 64 && !fieldTextCache.containsKey(cacheKey)) {
            fieldTextCache.clear()
        }

        // 1. Direct node text + selection (standard EditText / TextView).
        val nodeText = try { source?.text?.toString() } catch (_: Throwable) { null }
        var nodeCaret = try {
            source?.textSelectionStart?.takeIf { it >= 0 } ?: source?.textSelectionEnd ?: -1
        } catch (_: Throwable) { -1 }
        if (!nodeText.isNullOrBlank()) {
            fieldTextCache[cacheKey] = nodeText
            if (nodeCaret < 0 && event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
                nodeCaret = event.fromIndex + (try { event.text.joinToString("").length } catch (_: Throwable) { 0 })
            }
            if (nodeCaret >= 0) return TextSnapshot(nodeText, nodeCaret, "source")
        }

        // 2. Incremental text-change reconstruction from beforeText / cache.
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            val added = try { event.text.joinToString("") } catch (_: Throwable) { "" }
            val from = try { event.fromIndex } catch (_: Throwable) { -1 }
            val removed = try { event.removedCount } catch (_: Throwable) { 0 }
            val base = try { event.beforeText?.toString() } catch (_: Throwable) { null }
                ?: fieldTextCache[cacheKey]
            if (base != null && from >= 0) {
                val start = from.coerceIn(0, base.length)
                val end = (from + removed).coerceIn(start, base.length)
                val full = base.substring(0, start) + added + base.substring(end)
                val caret = start + added.length
                fieldTextCache[cacheKey] = full
                return TextSnapshot(full, caret, "diff")
            }
        }

        // 3. Some editors populate event.text / fromIndex without node.text.
        val evText = try { event.text.joinToString("") } catch (_: Throwable) { null }
        val evCaret = try { event.fromIndex.takeIf { it >= 0 } ?: event.toIndex } catch (_: Throwable) { -1 }
        if (!evText.isNullOrBlank() && evCaret >= 0) {
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
                fieldTextCache[cacheKey] = evText
            }
            return TextSnapshot(evText, evCaret, "event")
        }

        // 4. Walk the active window for a focused editable field exposing text.
        val now = System.currentTimeMillis()
        if (now - lastWindowWalkAt < 250L) return null
        lastWindowWalkAt = now
        val found = focusedEditableSnapshot() ?: return null
        fieldTextCache[cacheKey] = found.text
        return found.copy(via = "window")
    }

    @Suppress("DEPRECATION")
    private fun focusedEditableSnapshot(): TextSnapshot? {
        val root = try { rootInActiveWindow } catch (_: Throwable) { null } ?: return null
        val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var best: TextSnapshot? = null
        var bestScore = 0
        try {
            while (queue.isNotEmpty() && visited < 600) {
                val n = queue.removeFirst()
                visited++
                try {
                    val t = n.text?.toString()
                    val caret = n.textSelectionStart.takeIf { it >= 0 } ?: n.textSelectionEnd
                    val focused = n.isFocused
                    val editable = n.isEditable
                    if (!t.isNullOrBlank() && caret >= 0 && (focused || editable)) {
                        val score = if (focused && editable) 3 else if (focused) 2 else 1
                        if (score > bestScore) {
                            bestScore = score
                            best = TextSnapshot(t, caret, "window")
                            if (score == 3) break
                        }
                    }
                    for (i in 0 until n.childCount) {
                        try { n.getChild(i)?.let { queue.add(it) } } catch (_: Throwable) {}
                    }
                } catch (_: Throwable) {
                } finally {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                        try { n.recycle() } catch (_: Throwable) {}
                    }
                }
            }
        } finally {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                try { root.recycle() } catch (_: Throwable) {}
            }
        }
        return best
    }

    /** Compact diagnostic line in the app's own logcat for compatibility debugging. */
    @Suppress("DEPRECATION")
    private fun diagnose(
        event: AccessibilityEvent,
        pkg: String?,
        cls: String?,
        snapshot: TextSnapshot?
    ) {
        val now = System.currentTimeMillis()
        if (now - lastDiagAt < 400L) return
        lastDiagAt = now
        val type = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> "SELECTION"
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> "TEXT_CHANGED"
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> "FOCUSED"
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> "A11Y_FOCUSED"
            AccessibilityEvent.TYPE_VIEW_CLICKED -> "CLICKED"
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "CONTENT_CHANGED"
            else -> event.eventType.toString()
        }
        Log.d(
            TAG,
            "caret type=$type pkg=$pkg cls=$cls via=${snapshot?.via ?: "none"} " +
                "len=${snapshot?.text?.length ?: 0} caret=${snapshot?.caret ?: -1}"
        )
    }

    private fun processCaret(text: String, caret: Int) {
        if (!isConnected || !SegmentationSettings.cursorMode(this)) return
        val params = SegmentationSettings.params(this)
        val word = try {
            CursorWordPicker.pick(text, caret, DictionaryManager.active(), params)
        } catch (_: Throwable) {
            null
        }
        if (word.isNullOrBlank()) {
            handler.post { removePopup() }
            return
        }
        if (word == lastWord) return
        lastWord = word
        val seq = caretSeq
        queryExecutor.execute {
            // The caret moved on while this lookup was queued: drop it instead
            // of running a query whose result can no longer be shown.
            if (seq != caretSeq) return@execute
            val outcome = try {
                runBlocking {
                    DictionaryQuery.query(this@TakeWordAccessibilityService, word, params)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Caret query failed", t)
                null
            }
            if (seq != caretSeq) return@execute
            val flashcardAnswer = outcome?.let {
                FlashcardStore.answerFor(it, this@TakeWordAccessibilityService)
            }
            val rendered = renderOutcome(outcome, word)
            handler.post {
                if (isConnected && seq == caretSeq && SegmentationSettings.cursorMode(this)) {
                    if (flashcardAnswer != null) {
                        try {
                            FlashcardStore.recordSearchIfEnabled(this, word, flashcardAnswer)
                        } catch (t: Throwable) {
                            Log.e(TAG, "Unable to save cursor lookup flashcard", t)
                        }
                    }
                    showPopup(rendered)
                }
            }
        }
    }

    private fun showPopup(body: String) {
        var card = popup
        if (card == null) {
            card = TapPopupCard(
                this,
                palette,
                getString(R.string.tap_cursor_title),
                autoHideMs = {
                    SegmentationSettings.popupSeconds(this@TakeWordAccessibilityService) *
                        1000L
                },
                onClose = { removePopup() }
            )
            try {
                wm.addView(card, popupParams())
                popup = card
            } catch (t: Throwable) {
                Log.e(TAG, "Unable to show live lookup popup", t)
                return
            }
        }
        card.setBody(body)
    }

    private fun popupParams(): WindowManager.LayoutParams =
        baseParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = (resources.displayMetrics.heightPixels * 0.16f).toInt()
        }

    private fun baseParams(w: Int, h: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun renderOutcome(outcome: DictionaryQuery.Outcome?, raw: String): String {
        if (outcome == null) return getString(R.string.tap_cursor_empty) + "\n\n" + raw.trim()
        outcome.error?.let { return it + "\n\n" + raw.trim() }
        val sb = StringBuilder(raw.trim()).append("\n\n")
        if (outcome.segments.isNotEmpty()) {
            for ((index, pair) in outcome.segments.withIndex()) {
                val (token, hit) = pair
                val kind = outcome.segmentKinds.getOrElse(index) { "WORD" }
                val meaning = when {
                    kind == "PARTICLE" -> getString(R.string.segment_particle)
                    else -> hit?.senses?.joinToString("\n") { it.plain.trim() }
                        ?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.segment_oov)
                }
                sb.append(token.trim()).append("  ->  ").append(meaning).append('\n')
            }
            return sb.toString().trimEnd()
        }
        if (outcome.hits.isEmpty()) {
            return getString(R.string.tap_cursor_empty) + "\n\n" + raw.trim()
        }
        for (hit in outcome.hits.take(8)) {
            sb.append('[').append(hit.headword).append("]\n")
            hit.snippet?.let { sb.append(it).append('\n') }
            val senses = hit.senses.take(if (hit.snippet != null) 1 else 3)
            val redundant = hit.snippet != null && senses.size == 1 &&
                senses.first().plain.trim() == hit.snippet.trim()
            if (senses.isEmpty()) {
                if (hit.snippet == null) sb.append("—\n")
            } else if (!redundant) {
                senses.forEach { sb.append(it.plain.trim()).append('\n') }
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }

    private fun removePopup() {
        val view = popup ?: return
        try {
            if (view.isAttachedToWindow || view.parent != null) wm.removeView(view)
        } catch (_: Throwable) {
        }
        popup = null
        lastWord = null
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        isConnected = false
        handler.removeCallbacks(caretTask)
        removePopup()
        queryExecutor.shutdownNow()
        super.onDestroy()
    }
}
