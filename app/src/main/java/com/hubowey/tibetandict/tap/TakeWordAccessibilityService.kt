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
        AccessibilityEvent.TYPE_VIEW_CLICKED -> true
        else -> false
    }

    @Suppress("DEPRECATION")
    private fun onCaretEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() == packageName) return
        var node: AccessibilityNodeInfo? = null
        var text: String? = null
        var caret = -1
        try {
            node = event.source
            if (node != null) {
                text = node.text?.toString()
                caret = node.textSelectionStart
                if (caret < 0) caret = node.textSelectionEnd
            }
        } catch (_: Throwable) {
        }
        if (text == null) {
            text = try {
                event.text.joinToString("")
            } catch (_: Throwable) {
                null
            }
        }
        if (caret < 0) {
            caret = try {
                event.fromIndex
            } catch (_: Throwable) {
                -1
            }
        }
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            try {
                node.recycle()
            } catch (_: Throwable) {
            }
        }
        if (text.isNullOrBlank() || caret < 0) return
        pendingText = text
        pendingCaret = caret.coerceAtMost(text.length)
        caretSeq++
        handler.removeCallbacks(caretTask)
        handler.postDelayed(caretTask, CARET_DEBOUNCE_MS)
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
