package com.hubowey.tibetandict.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the active dictionary backend and handles importing a dictionary from
 * a local file (SAF Uri) into app-private storage.
 *
 * Heavy work (file copy + index load) always runs on a background thread.
 * The loaded source is cached at process scope so re-opening an activity never
 * re-parses the dictionary. All failures are reported as [Throwable] because
 * Android's missing optional classes raise Error, not Exception.
 */
object DictionaryManager {

    private const val TAG = "DictManager"

    private const val MDX_FILE = "dictionary.mdx"
    private const val DB_FILE = "dict.db"
    private const val BUILD_DB_FILE = "dict.db.build"

    /** Entry counts of the most recent custom glossary import, for the UI. */
    @Volatile
    var lastImportStats: GlossaryImporter.Stats? = null
        private set

    private val loader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dict-loader").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val indexLock = Any()
    private val indexScheduled = AtomicBoolean(false)

    @Volatile
    private var source: DictionarySource? = null

    @Volatile
    private var loadedPath: String? = null

    /** The cached source, if one is loaded. Never performs heavy work. */
    fun active(): DictionarySource? = source

    fun mdxPath(context: Context): String = File(context.filesDir, MDX_FILE).absolutePath
    fun dbPath(context: Context): String = File(context.filesDir, DB_FILE).absolutePath

    /** Which dictionary file (if any) is currently present. */
    fun importedFile(context: Context): File? {
        val mdx = File(context.filesDir, MDX_FILE)
        val db = File(context.filesDir, DB_FILE)
        return when {
            mdx.exists() -> mdx
            db.exists() -> db
            else -> null
        }
    }

    private fun currentPath(context: Context): String? = importedFile(context)?.absolutePath

    /**
     * Ensure a dictionary is loaded, without blocking the caller's thread.
     * When the cached source already matches the on-disk file, [callback] fires
     * immediately on the calling thread; otherwise loading happens in the
     * background and [callback] is posted to the main thread.
     */
    fun ensureLoaded(
        context: Context,
        callback: (DictionarySource?, Throwable?) -> Unit
    ) {
        val app = context.applicationContext
        val path = currentPath(app)
        val cached = source
        if (cached != null && path != null && path == loadedPath) {
            maybeRebuildIndex(app, cached)
            callback(cached, null)
            return
        }
        if (path == null) {
            callback(null, null)
            return
        }
        loader.execute {
            try {
                val loaded = loadBlocking(app, path)
                maybeRebuildIndex(app, loaded)
                mainHandler.post { callback(loaded, null) }
            } catch (t: Throwable) {
                Log.e(TAG, "ensureLoaded failed for $path", t)
                mainHandler.post { callback(null, t) }
            }
        }
    }

    /**
     * Copy the file behind [uri] into app-private storage, then open it.
     * Runs fully in the background; [callback] is delivered on the main thread.
     */
    fun importAsync(
        context: Context,
        uri: Uri,
        onProgress: (Int) -> Unit = {},
        callback: (DictionarySource?, Throwable?) -> Unit
    ) {
        val app = context.applicationContext
        loader.execute {
            try {
                copyToPrivate(app, uri)
                val path = currentPath(app)
                    ?: throw IOException("Imported file is missing")
                val loaded = loadBlocking(app, path)
                // Build the Chinese shadow index before reporting success, so a
                // reverse lookup right after import already has full coverage.
                // A failure here must not fail the import itself: the backend's
                // built-in reverse lookup remains as a fallback.
                try {
                    buildIndex(app, loaded) { n -> mainHandler.post { onProgress(n) } }
                } catch (t: Throwable) {
                    Log.e(TAG, "Chinese index rebuild failed, import continues", t)
                }
                mainHandler.post { callback(loaded, null) }
            } catch (t: Throwable) {
                Log.e(TAG, "importAsync failed for $uri", t)
                mainHandler.post { callback(null, t) }
            }
        }
    }

    /** Serialize index builds; both the import path and ensureLoaded may ask. */
    private fun buildIndex(
        app: Context,
        source: DictionarySource,
        onProgress: (Int) -> Unit = {}
    ) = synchronized(indexLock) { ChineseIndex.rebuild(app, source, onProgress) }

    /** Lazily build a missing index (e.g. after an upgrade), never blocking. */
    private fun maybeRebuildIndex(app: Context, source: DictionarySource) {
        if (ChineseIndex.exists(app) || !indexScheduled.compareAndSet(false, true)) return
        loader.execute {
            try {
                val stats = buildIndex(app, source)
                Log.i(
                    TAG,
                    "Chinese index ready: ${stats.senses} senses in ${stats.elapsedMs}ms"
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Chinese index rebuild failed", t)
            } finally {
                indexScheduled.set(false)
            }
        }
    }

    /** Synchronous import kept for callers that already run off the main thread. */
    fun import(context: Context, uri: Uri): DictionarySource? {
        val app = context.applicationContext
        copyToPrivate(app, uri)
        val path = currentPath(app) ?: return null
        return loadBlocking(app, path)
    }

    private fun copyToPrivate(context: Context, uri: Uri) {
        val displayName = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        } ?: uri.lastPathSegment ?: ""

        val kind = when {
            displayName.endsWith(".mdx", ignoreCase = true) -> Kind.MDX
            displayName.endsWith(".db", ignoreCase = true) ||
                displayName.endsWith(".sqlite", ignoreCase = true) -> Kind.DB
            displayName.endsWith(".tsv", ignoreCase = true) ||
                displayName.endsWith(".txt", ignoreCase = true) ||
                displayName.endsWith(".csv", ignoreCase = true) -> Kind.GLOSSARY
            else -> throw IOException("Unsupported dictionary format: $displayName")
        }

        val target = File(context.filesDir, if (kind == Kind.MDX) MDX_FILE else DB_FILE)
        val tmp = File(context.filesDir, if (kind == Kind.GLOSSARY) BUILD_DB_FILE else "${target.name}.tmp")

        if (kind == Kind.GLOSSARY) {
            // Build the SQLite database locally from the word list; the source
            // text is never stored, so the active dictionary stays one file.
            try {
                lastImportStats = context.contentResolver.openInputStream(uri)?.use { input ->
                    GlossaryImporter.convert(input, tmp)
                } ?: throw IOException("Cannot open the selected file")
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        } else {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IOException("Cannot open the selected file")
            lastImportStats = null
        }

        // Reversible replacement: move the old file aside first, promote the
        // temp file, then drop the backup. A failed rename restores the old
        // dictionary instead of leaving the app with no dictionary at all.
        val backup = File(context.filesDir, "${target.name}.bak")
        if (backup.exists() && !backup.delete()) {
            tmp.delete()
            throw IOException("Cannot clear the dictionary backup")
        }
        if (target.exists() && !target.renameTo(backup)) {
            tmp.delete()
            throw IOException("Cannot move the existing dictionary aside")
        }
        if (!tmp.renameTo(target)) {
            backup.renameTo(target)
            tmp.delete()
            throw IOException("Cannot store the imported dictionary")
        }
        backup.delete()

        // Only one format is active at a time; the freshest import wins.
        val other = File(context.filesDir, if (target.name == MDX_FILE) DB_FILE else MDX_FILE)
        if (other.exists()) other.delete()

        // A shadow index belongs to exactly one dictionary; never pair a new
        // dictionary with a stale index.
        ChineseIndex.invalidate(context)

        synchronized(this) {
            source?.close()
            source = null
            loadedPath = null
        }
    }

    private enum class Kind { MDX, DB, GLOSSARY }

    private fun loadBlocking(context: Context, path: String): DictionarySource {
        synchronized(this) {
            if (source != null && path == loadedPath) return source!!
        }
        val candidate: DictionarySource = try {
            if (path.endsWith(".mdx", ignoreCase = true)) {
                MdxDictionary(path)
            } else {
                DictionaryDb(context).also { db ->
                    if (!db.open(path)) throw IOException("Cannot open SQLite dictionary")
                }
            }
        } catch (t: Throwable) {
            synchronized(this) {
                source = null
                loadedPath = null
            }
            throw t
        }
        synchronized(this) {
            source?.close()
            source = candidate
            loadedPath = path
        }
        return candidate
    }

    /** Release the cached source (e.g. when the process is going away). */
    fun close() {
        synchronized(this) {
            source?.close()
            source = null
            loadedPath = null
        }
    }
}
