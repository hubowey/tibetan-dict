package com.hubowey.tibetandict.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/**
 * A lightweight Chinese reverse-lookup index (a "shadow index") built once per
 * imported dictionary.
 *
 * MDX indexes headwords only, so without this the Chinese reverse lookup can
 * only scan a small fraction of the articles. This index stores just the
 * Chinese text of every sense plus a bigram copy - never the dictionary data
 * itself - and turns both the MDX and the SQLite backend into one FTS5 query
 * path.
 *
 * Version 2 indexes the individual gloss units of a sense (joined by
 * [GLOSS_SEPARATOR]) instead of the whole sense paragraph. That is what makes a
 * Chinese query land on the right Tibetan headword: for 水 the 2296 senses that
 * merely mention water anywhere in their text are no longer treated the same as
 * the 62 whose gloss unit is exactly 水. Hits are ranked by how the query met
 * the gloss - unit equals query, gloss contains query, only an example contains
 * it - and ties are broken by gloss length, so the most specific headword wins.
 *
 * The bigram column works around a real limitation: platform SQLite cannot
 * register custom FTS5 tokenizers, and unicode61 keeps a run of consecutive
 * CJK characters in a single token, so a trailing or middle character of a
 * token cannot be matched by a prefix query. Splitting the text into
 * space-separated bigrams at build time makes every two-character window a
 * normal token, with no runtime dependency and no native library.
 */
/**
 * CSS rule left over after the HTML strip, e.g. `p{color:#000}`.
 *
 * Kept top-level so the JVM tests can compile-check it without loading
 * [ChineseIndex]; an invalid pattern in the object initialiser is what broke
 * the app.
 */
internal const val CSS_BLOCK_PATTERN = "p\\{[^}]*\\}"

object ChineseIndex {

    private const val TAG = "ChineseIndex"
    private const val BATCH = 5000
    private const val SCHEMA_VERSION = "3"

    /** Separator that keeps the individual gloss units of one sense apart. */
    private const val GLOSS_SEPARATOR = "|"

    /** Longest gloss unit kept in the index; longer ones are truncated. */
    private const val MAX_GLOSS_CHARS = 40

    /** Most gloss units taken from one sense. */
    private const val MAX_GLOSS_UNITS = 10

    /** Marker written for a dictionary that has no Chinese gloss at all. */
    private const val EMPTY_MARKER_SUFFIX = ".none"

    /** How long such a dictionary is left alone before a rebuild is retried. */
    private const val EMPTY_RETRY_MS = 7L * 24 * 60 * 60 * 1000

    data class Stats(val senses: Int, val elapsedMs: Long)

    /** A reverse-lookup hit plus the gloss unit that made it match. */
    data class Hit(val headword: String, val snippet: String)

    private class Reader(val db: SQLiteDatabase, val fts: Boolean) {
        // A rebuild replaces the file and asks for the handle to be closed. A
        // query that is already using the handle must finish first, otherwise
        // it silently degrades to an empty result set.
        var refs: Int = 0
        var stale: Boolean = false
    }

    /** One read handle per dictionary, so toggling a dictionary never rebuilds another's index. */
    private val readers = HashMap<String, Reader>()

    /** @return false when the handle went stale before it could be pinned. */
    private fun acquire(reader: Reader): Boolean = synchronized(this) {
        if (reader.stale || !reader.db.isOpen) {
            false
        } else {
            reader.refs++
            true
        }
    }

    private fun releaseRef(reader: Reader) {
        synchronized(this) {
            if (reader.refs > 0) reader.refs--
            if (reader.refs == 0 && reader.stale) closeReader(reader)
        }
    }

    /** Mark a handle stale; it is closed now unless a query still holds it. */
    private fun releaseReader(id: String) {
        synchronized(this) {
            val reader = readers.remove(id) ?: return
            reader.stale = true
            if (reader.refs == 0) closeReader(reader)
        }
    }

    private fun closeReader(reader: Reader) {
        try {
            if (reader.db.isOpen) reader.db.close()
        } catch (_: Throwable) {
        }
    }

    // Structure, not meaning: 〔名〕 ❶ (1) ① and HTML/CSS leftovers.
    private val BRACKET_MARKER = safeRegex("[〔【\\[][^〕】\\]]{1,8}[〕】\\]]")
    private val ENUM_MARKER = safeRegex("[❶-❿⓫-⓿①-⑳]")
    private val NUMBER_MARKER = safeRegex("[（(]\\s*[0-9]+\\s*[)）]")
    private val TIBETAN = safeRegex("[\\u0F00-\\u0FFF]+")
    private val SOURCE_NOTE = safeRegex("[（(][^）)]{0,24}《[^》]{0,24}》[^）)]{0,24}[）)]")
    private val HTML_TAG = safeRegex("<[^>]+>")
    private val CSS_BLOCK = safeRegex(CSS_BLOCK_PATTERN)
    private val SPACES = safeRegex("\\s+")

    /** Characters that may not appear in a generated index file name. */
    private val UNSAFE_ID = safeRegex("[^A-Za-z0-9_-]")

    /**
     * Compiles one of the pre-built patterns above.
     *
     * A malformed pattern must never escape from here. These fields run inside
     * the class initialiser, so one PatternSyntaxException used to abort the
     * whole object with ExceptionInInitializerError - which took down
     * dictionary import, the Chinese reverse lookup and the search screen at
     * the same time. Falling back to a never-matching pattern keeps every
     * other pattern usable instead.
     */
    private fun safeRegex(pattern: String): Regex = try {
        Regex(pattern)
    } catch (t: Throwable) {
        Log.e(TAG, "Invalid pattern, disabled: $pattern", t)
        Regex("(?!)")
    }

    /** Single characters that are structural glue inside a definition. */
    private val NOISE_UNITS = setOf(
        "如", "例", "例如", "比如", "即", "等", "也", "又", "见", "同", "及", "或", "其", "此", "之", "与"
    )

    /** Sanitize an id used as part of a file name. */
    private fun fileName(id: String, suffix: String = ""): String =
        "chinese_index_" + id.replace(UNSAFE_ID, "_") + suffix + ".db"

    fun path(context: Context, id: String): String = File(context.filesDir, fileName(id)).absolutePath
    fun exists(context: Context, id: String): Boolean = File(context.filesDir, fileName(id)).isFile

    fun hasUsableIndex(context: Context, id: String): Boolean =
        exists(context, id) && reader(path(context, id), id) != null

    /**
     * True when a build is worth attempting.
     *
     * A dictionary that contains no Chinese gloss leaves a marker, so it is not
     * walked from scratch on every launch. That walk used to run in front of the
     * dictionaries that do have Chinese glosses and starve their rebuild, and
     * until a rebuild finished every Chinese query fell back to the unranked
     * MDX scan.
     */
    fun needsRebuild(context: Context, id: String): Boolean {
        if (hasUsableIndex(context, id)) return false
        val marker = File(context.filesDir, fileName(id, EMPTY_MARKER_SUFFIX))
        if (!marker.isFile) return true
        return System.currentTimeMillis() - marker.lastModified() > EMPTY_RETRY_MS
    }

    /**
     * Rebuild the index into a temporary file and atomically replace the old
     * one. [onProgress] reports the number of indexed senses on the caller's
     * thread (already a background thread); the caller decides how to display it.
     */
    fun rebuild(
        context: Context,
        id: String,
        source: DictionarySource,
        onProgress: (Int) -> Unit = {}
    ): Stats {
        val started = System.currentTimeMillis()
        val build = File(context.filesDir, fileName(id, ".build"))
        val target = File(context.filesDir, fileName(id))
        if (build.exists() && !build.delete()) {
            throw IOException("Cannot replace the existing index build file")
        }

        var count = 0
        var rows = 0
        var ftsReady = false
        val db = SQLiteDatabase.openOrCreateDatabase(build.absolutePath, null)
        try {
            db.execSQL("PRAGMA journal_mode=OFF")
            db.execSQL("PRAGMA synchronous=OFF")
            db.execSQL(
                """CREATE TABLE zh(
                       id INTEGER PRIMARY KEY,
                       headword TEXT NOT NULL,
                       sense INTEGER NOT NULL,
                       gloss TEXT NOT NULL,
                       gloss_bi TEXT NOT NULL,
                       plain TEXT NOT NULL,
                       plain_bi TEXT NOT NULL)"""
            )
            db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
            try {
                db.execSQL(
                    """CREATE VIRTUAL TABLE zh_fts USING fts5(
                           gloss, gloss_bi, plain_bi,
                           content='zh', content_rowid='id',
                           tokenize='unicode61')"""
                )
                ftsReady = true
            } catch (t: Throwable) {
                Log.w(TAG, "FTS5 unavailable, falling back to LIKE lookups", t)
            }

            db.beginTransaction()
            try {
                val insert = db.compileStatement(
                    "INSERT INTO zh(id, headword, sense, gloss, gloss_bi, plain, plain_bi)" +
                        " VALUES(?,?,?,?,?,?,?)"
                )
                var rowId = 1L
                forEachSense(source) { headword, plain ->
                    val gloss = glossUnits(plain)
                    if (gloss.isNotEmpty()) {
                        insert.clearBindings()
                        insert.bindLong(1, rowId++)
                        insert.bindString(2, headword)
                        insert.bindLong(3, count.toLong())
                        insert.bindString(4, gloss)
                        insert.bindString(5, bigrams(gloss))
                        insert.bindString(6, plain)
                        insert.bindString(7, bigrams(plain))
                        insert.executeInsert()
                        rows++
                    }
                    count++
                    if (count % BATCH == 0) {
                        onProgress(count)
                        db.setTransactionSuccessful()
                        db.endTransaction()
                        db.beginTransaction()
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                if (db.inTransaction()) db.endTransaction()
            }
            if (rows == 0) {
                // English-only dictionaries have nothing to reverse-index; the
                // marker stops every launch from re-walking 100k headwords.
                runCatching {
                    File(context.filesDir, fileName(id, EMPTY_MARKER_SUFFIX))
                        .writeText("no-chinese")
                }
                throw IOException("No Chinese senses to index")
            }

            // External-content tables are populated from zh in one pass.
            if (ftsReady) {
                try {
                    db.execSQL("INSERT INTO zh_fts(zh_fts) VALUES('rebuild')")
                } catch (t: Throwable) {
                    Log.w(TAG, "FTS5 rebuild failed, falling back to LIKE", t)
                }
            }
            db.execSQL("INSERT INTO meta(key,value) VALUES('schema_version','$SCHEMA_VERSION')")
        } finally {
            db.close()
        }

        synchronized(this) {
            releaseReader(id)
        }
        // Keep the previous index around until the new one is in place, so a
        // failed rename leaves a usable index instead of none at all.
        val backup = File(context.filesDir, fileName(id, ".old"))
        if (backup.exists()) backup.delete()
        val hadTarget = target.exists()
        if (hadTarget && !target.renameTo(backup)) {
            build.delete()
            throw IOException("Cannot replace the existing Chinese index")
        }
        if (!build.renameTo(target)) {
            build.delete()
            if (hadTarget) backup.renameTo(target)
            throw IOException("Cannot store the Chinese index")
        }
        if (backup.exists()) backup.delete()
        runCatching {
            File(context.filesDir, fileName(id, EMPTY_MARKER_SUFFIX)).delete()
        }
        return Stats(count, System.currentTimeMillis() - started)
    }

    /**
     * Extract the gloss units of one sense, joined by [GLOSS_SEPARATOR].
     *
     * A sense reads like
     * `།ཆུ། 名词。(1 ) རླན་ཞིང་གཤེར་བ། 水。湿润为性者 ; ཁྲོན་ཆུ། 井水。`
     * so splitting on Chinese punctuation and stripping the Tibetan/structural
     * noise leaves the units 名词 / 水 / 湿润为性者 / 井水. Keeping the units
     * rather than the paragraph is what lets a query tell an actual definition
     * from a mention inside an example.
     */
    private fun glossUnits(plain: String): String {
        val text = stripMarkup(plain)
        if (text.isBlank()) return ""
        val out = LinkedHashSet<String>()
        for (chunk in splitChunks(text)) {
            val unit = cleanUnit(chunk)
            if (unit.isEmpty() || unit in NOISE_UNITS) continue
            out.add(unit)
            if (out.size >= MAX_GLOSS_UNITS) break
        }
        return out.joinToString(GLOSS_SEPARATOR)
    }

    private fun stripMarkup(plain: String): String {
        var text = HTML_TAG.replace(plain, " ")
        text = CSS_BLOCK.replace(text, " ")
        return text.trim()
    }

    /** Split a sense on the punctuation that separates glosses and examples. */
    private fun splitChunks(text: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        for (i in text.indices) {
            val c = text[i]
            val cut = c == '\n' || c == '。' || c == '；' || c == ';' || c == '，' || c == ',' ||
                c == '、' || c == '：' || c == ':' || c == '！' || c == '？' || c == '|'
            if (cut) {
                if (i > start) out.add(text.substring(start, i))
                start = i + 1
            }
        }
        if (start < text.length) out.add(text.substring(start))
        return out
    }

    /** Turn one raw chunk into a clean Chinese gloss unit (empty when worthless). */
    private fun cleanUnit(chunk: String): String {
        if (chunk.isBlank()) return ""
        var s = BRACKET_MARKER.replace(chunk, " ")
        s = ENUM_MARKER.replace(s, " ")
        s = NUMBER_MARKER.replace(s, " ")
        s = SOURCE_NOTE.replace(s, " ")
        // Examples carry the Tibetan phrase they illustrate; the Chinese
        // remainder ("井水") is still a useful unit, so keep it and drop only
        // the Tibetan itself.
        s = TIBETAN.replace(s, " ")
        s = SPACES.replace(s, " ").trim()
        s = s.trim('。', '；', ';', '，', ',', '、', '：', ':', '(', ')', '（', '）', '《', '》', '“', '”', '"')
        if (s.length == 1 && s in NOISE_UNITS) return ""
        if (s.length > MAX_GLOSS_CHARS) s = s.substring(0, MAX_GLOSS_CHARS)
        return s
    }

    /** Stream every plain sense once, using the fastest path per backend. */
    private fun forEachSense(
        source: DictionarySource,
        block: (headword: String, plain: String) -> Unit
    ) {
        if (source is DictionaryDb) {
            source.forEachSense(block)
            return
        }
        // MDX has no definition index; enumerate headwords and read articles.
        for (headword in source.allHeadwords()) {
            val entry = try {
                source.lookupExact(headword)
            } catch (_: Throwable) {
                null
            } ?: continue
            for (sense in entry.senses) block(entry.headword, sense.plain)
        }
    }

    /**
     * Merge results from the indexes of all enabled dictionaries. Each index
     * ranks hits by gloss quality (see [lookupOne]). Deduplicates by headword so
     * the first (highest priority) dictionary wins, and never exceeds [limit].
     */
    fun lookup(
        context: Context,
        text: String,
        limit: Int = 40,
        ids: List<String> = emptyList()
    ): List<Hit> {
        val query = text.trim()
        if (query.isEmpty() || limit <= 0) return emptyList()
        val out = linkedMapOf<String, String>()
        for (id in ids) {
            if (out.size >= limit) break
            if (!exists(context, id)) continue
            val file = path(context, id)
            // The handle can go stale between reader() and pinning it, in which
            // case reader() hands out a fresh one on the retry.
            var handle = reader(file, id) ?: continue
            if (!acquire(handle)) {
                handle = reader(file, id) ?: continue
                if (!acquire(handle)) continue
            }
            try {
                for ((headword, snippet) in lookupOne(handle, query, limit - out.size)) {
                    if (out.size >= limit) break
                    // putAll() would let a lower-priority dictionary overwrite an
                    // earlier hit; keep the first one instead.
                    if (!out.containsKey(headword)) out[headword] = snippet
                }
            } finally {
                releaseRef(handle)
            }
        }
        return out.map { Hit(it.key, it.value) }
    }

    private fun lookupOne(reader: Reader, query: String, limit: Int): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val single = query.length == 1 && isHan(query[0])
        val unit = "%$GLOSS_SEPARATOR${escapeLike(query)}$GLOSS_SEPARATOR%"
        val contains = "%${escapeLike(query)}%"
        // Position of the matching unit inside gloss: the first unit is the
        // primary sense, so "月" puts ཟླ་བ (月 | 月亮 | 月 份) ahead of an entry
        // that only lists 月 as its fifth gloss.
        val unitAt = "$GLOSS_SEPARATOR$query$GLOSS_SEPARATOR"

        // Exact substring ranking runs FIRST. It used to run last, so a weak FTS
        // tier could claim a headword and then block the far better exact match
        // from ever replacing it: results depended on which phrases FTS5 happened
        // to tokenise, which is what made the reverse lookup look completely
        // wrong. LIKE reads only the shadow index and never parses an MDX
        // article, so the full scan is cheap.
        val likeSql = """SELECT z.headword, z.gloss,
                            CASE
                                WHEN '$GLOSS_SEPARATOR' || z.gloss ||
                                     '$GLOSS_SEPARATOR' LIKE ? ESCAPE '\' THEN 0
                                WHEN z.gloss LIKE ? ESCAPE '\' THEN 1
                                ELSE 2
                            END AS tier,
                            INSTR('$GLOSS_SEPARATOR' || z.gloss ||
                                  '$GLOSS_SEPARATOR', ?) AS pos
                         FROM zh z
                         WHERE z.gloss LIKE ? ESCAPE '\' OR z.plain LIKE ? ESCAPE '\'
                         ORDER BY tier, pos, LENGTH(z.headword), LENGTH(z.gloss)
                         LIMIT ?"""
        val exact = try {
            reader.db.rawQuery(
                likeSql,
                arrayOf(unit, contains, unitAt, contains, contains, limit.toString())
            )
        } catch (_: Throwable) {
            null
        }
        exact?.use {
            while (it.moveToNext()) {
                val hw = it.getString(0) ?: continue
                if (!out.containsKey(hw)) out[hw] = snippet(it.getString(1) ?: "", query)
            }
        }

        // FTS5 is only an accelerator now: it tops up the remaining budget and
        // can never displace an exact match.
        if (reader.fts && out.size < limit) {
            val sql = """SELECT z.headword, z.gloss
                         FROM zh_fts f JOIN zh z ON z.id=f.rowid
                         WHERE zh_fts MATCH ?
                         ORDER BY LENGTH(z.headword), LENGTH(z.gloss)
                         LIMIT ?"""
            for (expr in expressionsFor(query, single)) {
                if (out.size >= limit) break
                val c = try {
                    reader.db.rawQuery(sql, arrayOf(expr, (limit * 4).toString()))
                } catch (t: Throwable) {
                    Log.w(TAG, "FTS5 expression failed: $expr", t)
                    continue
                }
                c.use {
                    while (it.moveToNext() && out.size < limit) {
                        val hw = it.getString(0) ?: continue
                        if (!out.containsKey(hw)) out[hw] = snippet(it.getString(1) ?: "", query)
                    }
                }
            }
        }
        return out
    }

    /**
     * FTS5 expressions, best first. A quoted FTS5 phrase cannot take a trailing
     * '*', so prefix tiers use bareword tokens.
     */
    private fun expressionsFor(query: String, single: Boolean): List<String> {
        val out = mutableListOf<String>()
        out.add("gloss : " + escapeFts(query))
        val bi = bigrams(query)
        if (single && bi.isNotEmpty()) {
            out.add("gloss_bi : $bi*")
            out.add("plain_bi : $bi*")
        } else {
            prefixToken(query)?.let { out.add("gloss : $it") }
            if (bi.isNotEmpty()) {
                out.add("gloss_bi : " + escapeFts(bi))
                out.add("plain_bi : " + escapeFts(bi))
            }
        }
        return out
    }

    private fun reader(p: String, id: String): Reader? = synchronized(this) {
        val hit = readers[id]
        if (hit != null && !hit.stale && hit.db.isOpen) return@synchronized hit
        releaseReader(id)
        return@synchronized try {
            val db = SQLiteDatabase.openDatabase(p, null, SQLiteDatabase.OPEN_READONLY)
            try {
                // An index written by an older build has a different layout;
                // treat it as missing so the caller rebuilds instead of failing
                // every query with a SQL error.
                val version = try {
                    db.rawQuery("SELECT value FROM meta WHERE key='schema_version'", null)
                        .use { if (it.moveToFirst()) it.getString(0) else null }
                } catch (_: Throwable) {
                    null
                }
                if (version != SCHEMA_VERSION) {
                    db.close()
                    return@synchronized null
                }
                val hasRows = db.rawQuery("SELECT 1 FROM zh LIMIT 1", null)
                    .use { it.moveToFirst() }
                if (!hasRows) {
                    db.close()
                    return@synchronized null
                }
                val fts = try {
                    // An unpopulated external-content table would make every
                    // FTS5 tier return nothing; fall back to LIKE in that case.
                    db.rawQuery("SELECT count(*) FROM zh_fts", null)
                        .use { it.moveToFirst() && it.getLong(0) > 0 }
                } catch (_: Throwable) {
                    false
                }
                Reader(db, fts).also { readers[id] = it }
            } catch (t: Throwable) {
                db.close()
                throw t
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot open Chinese index", t)
            null
        }
    }

    /** Close the read handle for one dictionary so a rebuilt file can be swapped in. */
    fun close(id: String) = synchronized(this) {
        releaseReader(id)
    }

    /** Drop the index for a dictionary that is being replaced or removed. */
    fun invalidate(context: Context, id: String) {
        close(id)
        File(context.filesDir, fileName(id)).delete()
        File(context.filesDir, fileName(id, ".build")).delete()
    }

    /** Split CJK runs into overlapping space-separated bigrams. */
    private fun bigrams(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (!isHan(text[i])) {
                i++
                continue
            }
            var j = i
            while (j < text.length && isHan(text[j])) j++
            val run = text.substring(i, j)
            if (run.length == 1) {
                if (out.isNotEmpty()) out.append(' ')
                out.append(run)
            } else {
                for (k in 0 until run.length - 1) {
                    if (out.isNotEmpty()) out.append(' ')
                    out.append(run[k]).append(run[k + 1])
                }
            }
            i = j
        }
        return out.toString()
    }

    private fun isHan(c: Char): Boolean = c.code in 0x3400..0x9FFF

    private fun escapeFts(s: String) = "\"${s.replace("\"", "\"\"")}\""

    /** Bareword prefix token: quoted FTS5 phrases cannot take a trailing '*'. */
    private fun prefixToken(s: String): String? =
        s.filter { it.isLetterOrDigit() }
            .takeIf { it.isNotEmpty() }
            ?.let { "$it*" }

    /** Escape LIKE wildcards so user input is matched literally. */
    private fun escapeLike(s: String) = s
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

    /** Short excerpt of the matching gloss unit, for the result card. */
    private fun snippet(gloss: String, query: String): String {
        val at = gloss.indexOf(query)
        if (at < 0) return gloss.take(120).replace(GLOSS_SEPARATOR, "；")
        val start = max(0, at - 12)
        val end = min(gloss.length, at + query.length + 36)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < gloss.length) "…" else ""
        val body = gloss.substring(start, end).trim().replace(GLOSS_SEPARATOR, "；")
        return prefix + body + suffix
    }
}
