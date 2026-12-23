package com.hubowey.tibetandict.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import com.hubowey.tibetandict.match.SegmentVocab
import com.hubowey.tibetandict.util.AppLocale
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the dictionary library: downloaded dictionaries plus one locally
 * imported dictionary, each with an enable flag. [active] always returns a
 * [CompositeDictionarySource] over the enabled ones, so callers keep working
 * with the single [DictionarySource] interface.
 *
 * Loading and index builds always run on background threads; the composite is
 * cached at process scope so reopening an activity never re-parses an MDX file.
 */
object DictionaryManager {

    const val INDEX_READY = -1

    private const val TAG = "DictManager"
    private const val PREFS = "dictionary_library"
    private const val KEY_INSTALLED = "installed"
    private const val KEY_ENABLED = "enabled"

    private const val MDX_FILE = "dictionary.mdx"
    private const val DB_FILE = "dict.db"
    private const val BUILD_DB_FILE = "dict.db.build"
    const val LOCAL_ID = "local"

    @Volatile
    var lastImportStats: GlossaryImporter.Stats? = null
        private set

    private val loader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dict-loader").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val indexScheduled = AtomicBoolean(false)
    // Index building and warm-up must not share the loader thread: a rebuild
    // walks the whole dictionary, and while it ran on "dict-loader" every
    // ensureLoaded() call queued behind it, so queries timed out and the user
    // saw an empty result list for as long as the build lasted.
    private val indexWorker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dict-index").apply { isDaemon = true }
    }

    /** Main-thread observer for build progress; [INDEX_READY] signals a completed rebuild. */
    @Volatile
    private var indexProgressListener: ((Int) -> Unit)? = null

    /** Open backends keyed by absolute file path, reused across enable toggles. */
    private val backendCache = HashMap<String, DictionarySource>()
    private var composite: CompositeDictionarySource? = null
    private var compositeKey: String? = null

    data class InstalledDict(
        val id: String,
        val path: String,
        val label: String,
        val enabled: Boolean
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun entries(context: Context): List<InstalledDict> {
        val raw = prefs(context).getString(KEY_INSTALLED, "") ?: ""
        val enabled = enabledIds(context).toSet()
        val parsed = raw.lines().mapNotNull { line ->
            val parts = line.split("|", limit = 3)
            if (parts.size != 3 || parts[0].isBlank() || !File(parts[1]).isFile) return@mapNotNull null
            InstalledDict(parts[0], parts[1], parts[2], parts[0] in enabled)
        }.toMutableList()
        // Migrate a dictionary imported before the library existed, so an
        // upgrade never hides an already working dictionary.
        if (parsed.none { it.id == LOCAL_ID }) {
            val legacy = listOf(MDX_FILE, DB_FILE)
                .map { File(context.filesDir, it) }
                .firstOrNull { it.isFile }
            if (legacy != null) {
                parsed.add(InstalledDict(LOCAL_ID, legacy.absolutePath, legacy.name, true))
                saveEntries(context, parsed)
            }
        }
        return parsed
    }

    private fun saveEntries(context: Context, list: List<InstalledDict>) {
        val installed = list.joinToString("\n") { "${it.id}|${it.path}|${it.label}" }
        val enabled = list.filter { it.enabled }.joinToString(",") { it.id }
        prefs(context).edit()
            .putString(KEY_INSTALLED, installed)
            .putString(KEY_ENABLED, enabled)
            .apply()
    }

    fun installed(context: Context): List<InstalledDict> = synchronized(lock) { entries(context) }

    fun enabledIds(context: Context): List<String> =
        (prefs(context).getString(KEY_ENABLED, "") ?: "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }

    fun hasAny(context: Context): Boolean = installed(context).isNotEmpty()

    fun isEnabled(context: Context, id: String): Boolean = id in enabledIds(context)

    /** Toggle one dictionary. Returns the resulting library state. */
    fun setEnabled(context: Context, id: String, on: Boolean): List<InstalledDict> = synchronized(lock) {
        val list = entries(context).map { if (it.id == id) it.copy(enabled = on) else it }
        saveEntries(context, list)
        // Force a fresh composite on the next ensureLoaded call.
        compositeKey = null
        list
    }

    /** Register a verified download as an enabled dictionary. */
    fun registerDownload(context: Context, item: CatalogItem, file: File): List<InstalledDict> =
        synchronized(lock) {
            val list = entries(context).filter { it.id != item.id } +
                InstalledDict(item.id, file.absolutePath, item.displayName(AppLocale.resolved(context)), true)
            saveEntries(context, list)
            // A re-download may reuse the same path; never keep a backend that
            // still holds the previous file's handles.
            invalidateBackend(file.absolutePath)
            list
        }

    /** Remove a downloaded dictionary and its index; local imports are kept. */
    fun remove(context: Context, id: String): List<InstalledDict> = synchronized(lock) {
        val list = entries(context)
        val victim = list.find { it.id == id }
        if (victim != null) {
            invalidateBackend(victim.path)
            // The index is a cache: dropping it must never block the removal
            // of the dictionary itself.
            runCatching { ChineseIndex.invalidate(context, id) }
                .onFailure { Log.w(TAG, "Cannot drop Chinese index for $id", it) }
            File(victim.path).delete()
        }
        val next = list.filter { it.id != id }
        saveEntries(context, next)
        next
    }

    /** Drop a cached backend and the composite that may still reference it. */
    private fun invalidateBackend(path: String) {
        try {
            backendCache.remove(path)?.close()
        } catch (_: Throwable) {
        }
        composite = null
        compositeKey = null
    }

    fun active(): DictionarySource? = synchronized(lock) { composite }

    fun setIndexProgressListener(listener: ((Int) -> Unit)?) {
        indexProgressListener = listener
    }

    private fun reportIndexProgress(count: Int) {
        mainHandler.post { indexProgressListener?.invoke(count) }
    }

    fun mdxPath(context: Context): String = File(context.filesDir, MDX_FILE).absolutePath
    fun dbPath(context: Context): String = File(context.filesDir, DB_FILE).absolutePath

    /** First installed file, kept for the status card and legacy callers. */
    fun importedFile(context: Context): File? = installed(context).firstOrNull()?.let { File(it.path) }

    /**
     * Ensure every enabled dictionary is loaded, without blocking the caller.
     * When the cached composite matches the current library, [callback] fires
     * immediately; otherwise loading happens in the background.
     */
    fun ensureLoaded(
        context: Context,
        callback: (DictionarySource?, Throwable?) -> Unit
    ) {
        val app = context.applicationContext
        val enabled = installed(app).filter { it.enabled }
        if (enabled.isEmpty()) {
            callback(null, null)
            return
        }
        val key = enabled.joinToString("|") { "${it.id}:${it.path}" }
        val cached = synchronized(lock) { if (compositeKey == key) composite else null }
        if (cached != null) {
            maybeRebuildIndexes(app)
            callback(cached, null)
            return
        }
        loader.execute {
            try {
                val sources = enabled.map { loadBackend(app, it) }
                val built = CompositeDictionarySource(sources, enabled.map { it.id })
                synchronized(lock) {
                    composite = built
                    compositeKey = key
                }
                // Build the segmentation vocabulary here, on the loader thread,
                // so no main-thread caller ever pays for the full headword scan.
                try {
                    SegmentVocab.get(built)
                } catch (t: Throwable) {
                    Log.w(TAG, "Segment vocabulary warm-up failed", t)
                }
                maybeRebuildIndexes(app)
                mainHandler.post { callback(built, null) }
            } catch (t: Throwable) {
                Log.e(TAG, "ensureLoaded failed", t)
                mainHandler.post { callback(null, t) }
            }
        }
    }

    private fun loadBackend(context: Context, entry: InstalledDict): DictionarySource =
        synchronized(lock) {
            backendCache[entry.path]?.let { return@synchronized it }
            val source: DictionarySource = if (entry.path.endsWith(".mdx", ignoreCase = true)) {
                MdxDictionary(entry.path).also { mdx ->
                    // Build the compact map in the background instead of on the
                    // first query that misses.
                    indexWorker.execute {
                        try {
                            mdx.warmUp()
                        } catch (t: Throwable) {
                            Log.w(TAG, "Warm-up failed for ${entry.path}", t)
                        }
                    }
                }
            } else {
                DictionaryDb(context).also { db ->
                    if (!db.open(entry.path)) throw IOException("Cannot open SQLite dictionary")
                }
            }
            backendCache[entry.path] = source
            source
        }

    /** Build missing per-dictionary Chinese shadow indexes in the background. */
    private fun maybeRebuildIndexes(app: Context) {
        if (!indexScheduled.compareAndSet(false, true)) return
        indexWorker.execute {
            var builtAny = false
            try {
                val pending = installed(app).filter {
                    it.enabled && ChineseIndex.needsRebuild(app, it.id)
                }
                for (entry in pending) {
                    // The backend is only cached after ensureLoaded(); a
                    // dictionary enabled while the app was already running used
                    // to be skipped here, so its index was never built and every
                    // Chinese query fell back to the unranked MDX scan.
                    val source = synchronized(lock) { backendCache[entry.path] } ?: try {
                        loadBackend(app, entry)
                    } catch (t: Throwable) {
                        Log.w(TAG, "Cannot open ${entry.path} for indexing", t)
                        null
                    } ?: continue
                    try {
                        val stats = ChineseIndex.rebuild(app, entry.id, source) { count ->
                            reportIndexProgress(count)
                        }
                        Log.i(
                            TAG,
                            "Chinese index ready for ${entry.id}: ${stats.senses} entries" +
                                " in ${stats.elapsedMs} ms"
                        )
                        builtAny = true
                    } catch (t: Throwable) {
                        Log.e(TAG, "Chinese index rebuild failed for ${entry.id}", t)
                        // Without a marker the next Chinese query schedules the
                        // same failing build again, so the screen never leaves
                        // "building index".
                        runCatching { ChineseIndex.markFailed(app, entry.id, t) }
                    }
                }
            } catch (t: Throwable) {
                // Nothing may leave this worker uncaught: an uncaught error
                // kills the whole process ("FATAL EXCEPTION: dict-index")
                // instead of just failing one dictionary.
                Log.e(TAG, "Chinese index worker failed", t)
            } finally {
                runCatching { reportIndexProgress(0) }
                if (builtAny) runCatching { reportIndexProgress(INDEX_READY) }
                indexScheduled.set(false)
                // A dictionary enabled while this worker was running would be
                // skipped by the compareAndSet above. Re-check once, but only
                // after real progress so a broken dictionary cannot cause a
                // tight retry loop.
                if (builtAny) runCatching { maybeRebuildIndexes(app) }
            }
        }
    }

    /**
     * Ask for the shadow indexes from a query path. Idempotent: the worker is
     * guarded by [indexScheduled], so a burst of Chinese queries schedules one
     * build. Without this the first Chinese query on a fresh install answered
     * from the unranked linear MDX scan, which reads as "完全错误".
     */
    fun requestIndexRebuild(context: Context) {
        runCatching { maybeRebuildIndexes(context.applicationContext) }
            .onFailure { Log.w(TAG, "Cannot schedule Chinese index", it) }
    }

    /**
     * Copy the file behind [uri] into app-private storage and register it as
     * the (single) locally imported dictionary. Enabled alongside downloads.
     */
    fun importAsync(
        context: Context,
        uri: Uri,
        callback: (DictionarySource?, Throwable?) -> Unit
    ) {
        val app = context.applicationContext
        loader.execute {
            try {
                val (path, label) = copyToPrivate(app, uri)
                synchronized(lock) {
                    val list = entries(app).filter { it.id != LOCAL_ID } +
                        InstalledDict(LOCAL_ID, path, label, true)
                    saveEntries(app, list)
                    compositeKey = null
                }
                // The shadow index only powers the Chinese reverse lookup.
                // A failure here must not turn a successful import into a
                // reported import error, which is exactly what happened when
                // ChineseIndex failed to initialise.
                runCatching { ChineseIndex.invalidate(app, LOCAL_ID) }
                    .onFailure { Log.w(TAG, "Cannot drop stale Chinese index", it) }
                val result = ensureLoadedBlocking(app)
                // Do not wait for the user to type a query before starting the
                // shadow index; progress is delivered through the listener.
                runCatching { maybeRebuildIndexes(app) }
                    .onFailure { Log.w(TAG, "Cannot schedule Chinese index", it) }
                mainHandler.post { callback(result, null) }
            } catch (t: Throwable) {
                Log.e(TAG, "importAsync failed for $uri", t)
                mainHandler.post { callback(null, t) }
            }
        }
    }

    /** Synchronous import kept for callers already running off the main thread. */
    fun import(context: Context, uri: Uri): DictionarySource? {
        val app = context.applicationContext
        val (path, label) = copyToPrivate(app, uri)
        synchronized(lock) {
            val list = entries(app).filter { it.id != LOCAL_ID } +
                InstalledDict(LOCAL_ID, path, label, true)
            saveEntries(app, list)
            compositeKey = null
        }
        runCatching { ChineseIndex.invalidate(app, LOCAL_ID) }
            .onFailure { Log.w(TAG, "Cannot drop stale Chinese index", it) }
        val result = ensureLoadedBlocking(app)
        runCatching { maybeRebuildIndexes(app) }
            .onFailure { Log.w(TAG, "Cannot schedule Chinese index", it) }
        return result
    }

    private fun ensureLoadedBlocking(context: Context): DictionarySource? {
        val enabled = installed(context).filter { it.enabled }
        if (enabled.isEmpty()) return null
        val sources = enabled.map { loadBackend(context, it) }
        val built = CompositeDictionarySource(sources, enabled.map { it.id })
        synchronized(lock) {
            composite = built
            compositeKey = enabled.joinToString("|") { "${it.id}:${it.path}" }
        }
        return built
    }

    private enum class Kind { MDX, DB, GLOSSARY }

    /** Returns the installed absolute path and a display label. */
    private fun copyToPrivate(context: Context, uri: Uri): Pair<String, String> {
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
        // temp file, then drop the backup.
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
        // Both MDX and SQLite imports reuse a fixed path. Without dropping the
        // cached backend, the next lookup would still read the old file's
        // handles and return the previous dictionary's headwords.
        synchronized(lock) { invalidateBackend(target.absolutePath) }
        return target.absolutePath to displayName
    }

    /** Release every cached backend (e.g. when the process is going away). */
    fun close() {
        synchronized(lock) {
            for (s in backendCache.values) {
                try { s.close() } catch (_: Throwable) {}
            }
            backendCache.clear()
            composite = null
            compositeKey = null
        }
    }
}
