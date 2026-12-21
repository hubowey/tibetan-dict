package com.example.tibetandict.data

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Owns the currently active dictionary backend and handles importing a
 * dictionary from a local file (SAF Uri) into app-private storage.
 *
 * Import accepts either:
 *   - an .mdx file (preferred; small, queried live via mdict4j), or
 *   - a pre-converted .db file (fastest, enables Chinese full-text reverse lookup).
 */
object DictionaryManager {

    private const val MDX_FILE = "dictionary.mdx"
    private const val DB_FILE = "dict.db"

    @Volatile
    private var source: DictionarySource? = null

    fun active(): DictionarySource? = source

    fun mdxPath(context: Context): String = File(context.filesDir, MDX_FILE).absolutePath
    fun dbPath(context: Context): String = File(context.filesDir, DB_FILE).absolutePath

    /** Which file (if any) is currently present. */
    fun importedFile(context: Context): File? {
        val mdx = File(context.filesDir, MDX_FILE)
        val db = File(context.filesDir, DB_FILE)
        return when {
            mdx.exists() -> mdx
            db.exists() -> db
            else -> null
        }
    }

    /**
     * Copy the file behind [uri] into app-private storage and open it.
     * Returns the opened source on success, or null on failure.
     */
    fun import(context: Context, uri: Uri): DictionarySource? {
        val name = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        } ?: uri.lastPathSegment ?: ""

        val targetName = when {
            name.endsWith(".mdx", ignoreCase = true) -> MDX_FILE
            name.endsWith(".db", ignoreCase = true) ||
                name.endsWith(".sqlite", ignoreCase = true) -> DB_FILE
            else -> return null // unsupported type
        }

        val target = File(context.filesDir, targetName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: return null

        // Never keep both formats: the freshest import wins.
        val other = File(context.filesDir, if (targetName == MDX_FILE) DB_FILE else MDX_FILE)
        if (other.exists()) other.delete()

        return open(context)
    }

    /** Open whichever dictionary file is present. */
    fun open(context: Context): DictionarySource? {
        close()
        source = try {
            val mdx = File(context.filesDir, MDX_FILE)
            val db = File(context.filesDir, DB_FILE)
            when {
                mdx.exists() -> MdxDictionary(mdx.absolutePath)
                db.exists() -> DictionaryDb(context).also { it.open(db.absolutePath) }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
        return source
    }

    fun close() {
        source?.close()
        source = null
    }
}
