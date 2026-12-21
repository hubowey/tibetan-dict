package com.example.tibetandict.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.tibetandict.R
import com.example.tibetandict.data.DictionaryManager
import com.example.tibetandict.data.DictionarySource
import com.example.tibetandict.match.TibetanMatcher

/**
 * Entry point for Android's system text-selection menu (ACTION_PROCESS_TEXT)
 * and the share sheet (ACTION_SEND). No permissions, no background service.
 */
class ProcessTextActivity : AppCompatActivity() {

    private var source: DictionarySource? = null
    private lateinit var matcher: TibetanMatcher
    private lateinit var resultText: TextView
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        statusText = TextView(this).apply { textSize = 14f }
        resultText = TextView(this).apply { textSize = 17f }
        container.addView(statusText)
        container.addView(resultText)
        setContentView(container)

        source = DictionaryManager.open(this)
        if (source == null) {
            statusText.text = getString(R.string.db_missing)
            resultText.text = getString(R.string.db_missing_hint)
            return
        }
        matcher = TibetanMatcher(source!!)

        val text = when (intent.action) {
            Intent.ACTION_PROCESS_TEXT ->
                intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_SEND ->
                intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }

        if (text.isNullOrBlank()) {
            statusText.text = getString(R.string.no_text)
            return
        }
        process(text)
    }

    private fun process(text: String) {
        val trimmed = text.trim()
        // Long input (multiple syllables / sentences) -> segment and translate each.
        val isLong = trimmed.count { it == '\u0f0b' } >= 4 || trimmed.contains('།')
        if (isLong) {
            val pairs = matcher.matchSentence(trimmed)
            val sb = StringBuilder()
            for ((token, res) in pairs) {
                val meaning = res.entry?.senses?.firstOrNull()?.plain?.take(80)
                sb.append(token).append("\n")
                sb.append("  → ").append(meaning ?: "—").append("\n\n")
            }
            statusText.text = getString(R.string.segmented_count, pairs.size)
            resultText.text = sb.toString()
        } else {
            val res = matcher.match(trimmed)
            val entry = res.entry
            if (entry == null) {
                statusText.text = getString(R.string.no_match)
                resultText.text = trimmed
                return
            }
            val tierLabel = when (res.tier) {
                "A" -> getString(R.string.tier_exact)
                "B" -> getString(R.string.tier_stem)
                "C" -> getString(R.string.tier_guess)
                "D" -> getString(R.string.tier_similar)
                "Chinese" -> getString(R.string.tier_reverse)
                else -> ""
            }
            statusText.text = getString(R.string.match_header, tierLabel, entry.headword)
            when {
                entry.senses.size == 1 -> showDefinition(entry.senses.first().html)
                else -> showSensePicker(entry.headword, entry.senses.map { it.plain })
            }
        }
    }

    private fun showDefinition(html: String) {
        val wv = WebView(this).apply {
            settings.apply {
                builtInZoomControls = true
                displayZoomControls = false
                defaultFontSize = 16
            }
            loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
        AlertDialog.Builder(this)
            .setView(wv)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showSensePicker(headword: String, senses: List<String>) {
        val items = senses.map { it.take(120) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(headword)
            .setItems(items) { _, which ->
                // Re-open full HTML for the chosen sense.
                val entry = matcher.match(headword).entry
                entry?.senses?.getOrNull(which)?.let { showDefinition(it.html) }
            }
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        DictionaryManager.close()
    }
}
