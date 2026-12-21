package com.example.tibetandict.ui

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.tibetandict.R
import com.example.tibetandict.data.DictionaryManager

/**
 * Launcher screen with a local-import button. The user picks an .mdx (or a
 * pre-converted .db) via the system file picker; the file is copied into
 * app-private storage and opened. No storage permission is required (SAF).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        // Grant durable read access so the copied file stays usable.
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        val source = DictionaryManager.import(this, uri)
        if (source != null) {
            Toast.makeText(this, getString(R.string.import_success, source.displayName), Toast.LENGTH_SHORT).show()
            refreshStatus()
        } else {
            Toast.makeText(this, R.string.import_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 22f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { it.bottomMargin = 24 }
        }
        statusText = TextView(this).apply { textSize = 16f }
        val importBtn = Button(this).apply {
            text = getString(R.string.import_dict)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { it.topMargin = 32 }
            setOnClickListener {
                importLauncher.launch(arrayOf("*/*"))
            }
        }
        val hint = TextView(this).apply {
            text = getString(R.string.import_hint)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { it.topMargin = 24 }
        }
        root.addView(title)
        root.addView(statusText)
        root.addView(importBtn)
        root.addView(hint)
        setContentView(root)

        refreshStatus()
    }

    private fun refreshStatus() {
        val file = DictionaryManager.importedFile(this)
        statusText.text = if (file != null) {
            getString(R.string.import_current, file.name, file.length() / 1024 / 1024)
        } else {
            getString(R.string.import_none)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        DictionaryManager.close()
    }
}
