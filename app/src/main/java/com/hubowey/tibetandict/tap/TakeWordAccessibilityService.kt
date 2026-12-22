package com.hubowey.tibetandict.tap

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.data.DictionaryManager
import com.hubowey.tibetandict.data.DictionaryQuery
import com.hubowey.tibetandict.match.SegmentationSettings
import com.hubowey.tibetandict.util.AppLocale
import kotlinx.coroutines.runBlocking
import kotlin.math.abs

/**
 * Screen "tap to translate" service. Reads the accessibility node tree only
 * when the user taps the trigger bubble, then shows a one-shot overlay with
 * a hotzone for every text node. All windows use TYPE_ACCESSIBILITY_OVERLAY,
 * so neither SYSTEM_ALERT_WINDOW nor any OCR engine is involved. The picked
 * text goes straight into the existing offline DictionaryQuery pipeline.
 */
class TakeWordAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "TapWord"
        private const val PREFS = "tap_prefs"
        private const val KEY_X = "bubble_x"
        private const val KEY_Y = "bubble_y"
        private const val BUBBLE_DP = 52
        private const val MAX_NODES = 400
        private const val PICK_GRACE_MS = 350L
        private const val CARET_DEBOUNCE_MS = 160L

        /** Whether the system has bound this service; read by the settings UI. */
        @Volatile
        var isConnected = false
            private set

        /**
         * The static flag is lost when the app process is killed even though
         * the system still has the service enabled, so also consult the secure
         * setting when refreshing the UI.
         */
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
    private val pickPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private lateinit var wm: WindowManager
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val palette by lazy { tapPalette(this) }
    private var bubble: View? = null
    private var overlay: View? = null
    private var resultCard: TapResultCard? = null
    private var popup: TapPopupCard? = null
    // Read from the accessibility-event binder thread and written on main.
    @Volatile
    private var inPickMode = false
    private var pickSince = 0L
    private var querySeq = 0
    private var caretSeq = 0
    private var lastWord: String? = null
    private var pendingText = ""
    private var pendingCaret = 0
    private val caretTask = Runnable { processCaret(pendingText, pendingCaret) }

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
        installBubble()
    }

    /**
     * Two modes: a live caret lookup (default) and the one-shot hotzone picker
     * used as a fallback for non-editable text. Only a real window switch
     * invalidates captured bounds; content-change events used to dismiss the
     * overlay before the user could tap it.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val type = event.eventType
        if (inPickMode) {
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                SystemClock.elapsedRealtime() - pickSince > PICK_GRACE_MS
            ) {
                // Events arrive on a binder thread; window removal must run on main.
                handler.post { exitPickMode() }
            }
            return
        }
        if (isCaretEvent(type) && SegmentationSettings.cursorMode(this)) {
            onCaretEvent(event)
        }
    }

    private fun isCaretEvent(type: Int): Boolean = when (type) {
        AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
        AccessibilityEvent.TYPE_VIEW_FOCUSED,
        AccessibilityEvent.TYPE_VIEW_CLICKED -> true
        else -> false
    }

    /** Read the node text and caret, then debounce the lookup on the main thread. */
    @Suppress("DEPRECATION") // recycle() is required on pre-O devices
    private fun onCaretEvent(event: AccessibilityEvent) {
        // Do not overlay our own UI; the in-app search box already queries.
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
        // Without a caret/selection index there is no "word under the caret";
        // guessing position 0 would pop up a definition on every focus change.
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
        Thread({
            val outcome = try {
                runBlocking { DictionaryQuery.query(this@TakeWordAccessibilityService, word, params) }
            } catch (t: Throwable) {
                Log.e(TAG, "Caret query failed", t)
                null
            }
            val rendered = renderOutcome(outcome, word)
            handler.post {
                if (isConnected && seq == caretSeq && SegmentationSettings.cursorMode(this)) {
                    showPopup(rendered)
                }
            }
        }, "tap-caret-query").start()
    }

    private fun showPopup(body: String) {
        var card = popup
        if (card == null) {
            card = TapPopupCard(
                this,
                palette,
                getString(R.string.tap_cursor_title),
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

    private fun removePopup() {
        removeView(popup)
        popup = null
        lastWord = null
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        isConnected = false
        pickPending.set(false)
        handler.removeCallbacks(caretTask)
        exitPickMode()
        removeResult()
        removePopup()
        removeBubble()
        super.onDestroy()
    }

    private fun baseParams(w: Int, h: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun installBubble() {
        if (bubble != null) return
        val d = resources.displayMetrics.density
        val size = (BUBBLE_DP * d).toInt()
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.bubble)
                setStroke((2 * d).toInt(), palette.hotzoneStroke)
            }
            elevation = 8f * d
            alpha = 0.88f
            contentDescription = getString(R.string.tap_bubble_desc)
        }
        val lp = baseParams(size, size).apply {
            x = prefs.getInt(KEY_X, (16 * d).toInt())
            y = prefs.getInt(KEY_Y, (resources.displayMetrics.heightPixels * 0.45f).toInt())
        }
        dot.setOnTouchListener(BubbleTouch(lp))
        try {
            wm.addView(dot, lp)
            bubble = dot
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to install trigger bubble", t)
        }
    }

    private inner class BubbleTouch(private val lp: WindowManager.LayoutParams) : View.OnTouchListener {
        private var downRawX = 0f
        private var downRawY = 0f
        private var originX = 0
        private var originY = 0
        private var dragged = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    originX = lp.x
                    originY = lp.y
                    dragged = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) dragged = true
                    if (dragged) {
                        lp.x = originX + dx
                        lp.y = originY + dy
                        try {
                            wm.updateViewLayout(v, lp)
                        } catch (_: Throwable) {
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    saveBubblePosition(lp.x, lp.y)
                    if (!dragged) enterPickMode()
                    return true
                }
            }
            return false
        }
    }

    private fun saveBubblePosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_X, x).putInt(KEY_Y, y).apply()
    }

    /** Read the tree once, on a worker thread; never poll in the background. */
    @Suppress("DEPRECATION") // recycle() is required on pre-O devices
    private fun captureNodes(): List<TextNode> {
        val screen = Rect(
            0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels
        )
        val nodes = ArrayList<TextNode>()
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            for (window in windows) {
                val root = try {
                    window.root
                } catch (_: Throwable) {
                    null
                }
                if (root != null) roots.add(root)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Window list unavailable", t)
        }
        if (roots.isEmpty()) {
            try {
                rootInActiveWindow?.let { roots.add(it) }
            } catch (_: Throwable) {
            }
        }
        for (root in roots) {
            try {
                collect(root, screen, nodes)
            } catch (_: Throwable) {
            } finally {
                // Roots are our own references; release them on pre-O devices
                // just like the children collected from them.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    try {
                        root.recycle()
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        val seen = HashSet<String>()
        return nodes.filter { seen.add(it.text + "|" + it.bounds.flattenToString()) }
    }

    @Suppress("DEPRECATION") // recycle() is required on pre-O devices
    private fun collect(node: AccessibilityNodeInfo?, screen: Rect, out: MutableList<TextNode>) {
        if (node == null || out.size >= MAX_NODES) return
        val bounds = Rect()
        try {
            node.getBoundsInScreen(bounds)
        } catch (_: Throwable) {
            return
        }
        if (node.isVisibleToUser && Rect.intersects(bounds, screen)) {
            val text = readableText(node)
            if (!text.isNullOrBlank()) out.add(TextNode(text.trim(), Rect(bounds)))
        }
        for (i in 0 until node.childCount) {
            val child = try {
                node.getChild(i)
            } catch (_: Throwable) {
                null
            } ?: continue
            try {
                collect(child, screen, out)
            } catch (_: Throwable) {
            } finally {
                // Nodes fetched with getChild() must be released explicitly
                // on pre-O devices, otherwise the system node pool drains.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    try {
                        child.recycle()
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    private fun readableText(node: AccessibilityNodeInfo): String? {
        val text = try {
            node.text?.toString()
        } catch (_: Throwable) {
            null
        }
        if (!text.isNullOrBlank()) return text
        val desc = try {
            node.contentDescription?.toString()
        } catch (_: Throwable) {
            null
        }
        if (!desc.isNullOrBlank()) return desc
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hint = try {
                node.hintText?.toString()
            } catch (_: Throwable) {
                null
            }
            if (!hint.isNullOrBlank()) return hint
        }
        return null
    }

    private fun enterPickMode() {
        // A second tap while the tree is still being captured must not install
        // two overlays and leak the first one.
        if (inPickMode || !pickPending.compareAndSet(false, true)) return
        removeResult()
        removePopup()
        Thread({
            val nodes = try {
                captureNodes()
            } catch (t: Throwable) {
                Log.e(TAG, "Node capture failed", t)
                emptyList()
            }
            handler.post {
                pickPending.set(false)
                if (!isConnected) return@post
                if (nodes.isEmpty()) {
                    showResult("", getString(R.string.tap_no_text))
                    return@post
                }
                val view = HotzoneOverlay(
                    this@TakeWordAccessibilityService,
                    nodes,
                    palette,
                    getString(R.string.tap_pick_hint),
                    onPick = { text ->
                        exitPickMode()
                        showResult(text, null)
                    },
                    onCancel = { exitPickMode() }
                )
                try {
                    wm.addView(
                        view,
                        baseParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    )
                    overlay = view
                    inPickMode = true
                    pickSince = SystemClock.elapsedRealtime()
                } catch (t: Throwable) {
                    Log.e(TAG, "Unable to install hotzone overlay", t)
                }
            }
        }, "tap-capture").start()
    }

    private fun showResult(raw: String, body: String?) {
        removeResult()
        querySeq++
        val seq = querySeq
        val card = TapResultCard(
            this,
            palette,
            getString(R.string.tap_result_title),
            body ?: getString(R.string.tap_result_querying),
            onClose = { removeResult() },
            onCopy = { text -> copyToClipboard(text) }
        )
        try {
            wm.addView(
                card,
                baseParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            resultCard = card
            card.animateIn()
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to show result card", t)
            return
        }
        if (body != null) return
        Thread({
            val outcome = try {
                runBlocking { DictionaryQuery.query(this@TakeWordAccessibilityService, raw) }
            } catch (t: Throwable) {
                Log.e(TAG, "Tap query failed", t)
                null
            }
            val rendered = renderOutcome(outcome, raw)
            handler.post {
                if (isConnected && seq == querySeq) resultCard?.setBody(rendered)
            }
        }, "tap-query").start()
    }

    private fun renderOutcome(outcome: DictionaryQuery.Outcome?, raw: String): String {
        if (outcome == null) return getString(R.string.tap_result_empty) + "\n\n" + raw.trim()
        outcome.error?.let { return it + "\n\n" + raw.trim() }
        val sb = StringBuilder(raw.trim()).append("\n\n")
        if (outcome.segments.isNotEmpty()) {
            for ((index, pair) in outcome.segments.withIndex()) {
                val (token, hit) = pair
                val kind = outcome.segmentKinds.getOrElse(index) { "WORD" }
                val meaning = when {
                    kind == "PARTICLE" -> getString(R.string.segment_particle)
                    else -> hit?.senses?.firstOrNull()?.plain?.take(160)
                        ?: getString(R.string.segment_oov)
                }
                sb.append(token.trim()).append("  ->  ").append(meaning).append('\n')
            }
            return sb.toString().trimEnd()
        }
        if (outcome.hits.isEmpty()) {
            return getString(R.string.tap_result_empty) + "\n\n" + raw.trim()
        }
        for (hit in outcome.hits.take(8)) {
            sb.append('[').append(hit.headword).append("]\n")
            hit.snippet?.take(160)?.let { sb.append(it).append('\n') }
            val senses = hit.senses.take(if (hit.snippet != null) 1 else 3)
            if (senses.isEmpty()) {
                sb.append("—\n")
            } else {
                senses.forEach { sb.append(it.plain.take(400)).append('\n') }
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }

    private fun copyToClipboard(text: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.tap_result_title), text))
        } catch (t: Throwable) {
            Log.e(TAG, "Clipboard copy failed", t)
        }
    }

    private fun exitPickMode() {
        inPickMode = false
        removeOverlay()
    }

    private fun removeOverlay() {
        removeView(overlay)
        overlay = null
    }

    private fun removeResult() {
        removeView(resultCard)
        resultCard = null
    }

    private fun removeBubble() {
        removeView(bubble)
        bubble = null
    }

    private fun removeView(view: View?) {
        if (view == null) return
        try {
            if (view.isAttachedToWindow || view.parent != null) wm.removeView(view)
        } catch (_: Throwable) {
        }
    }
}
