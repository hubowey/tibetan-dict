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
 * only scan the first 2000 articles. This index stores just the plain Chinese
 * text of every sense plus a bigram copy - never the dictionary data itself -
 * and turns both the MDX and the SQLite backend into one FTS5 query path.
 *
 * The bigram column works around a real limitation: platform SQLite cannot
 * register custom FTS5 tokenizers, and unicode61 keeps a run of consecutive
 * CJK characters in a single token, so a trailing or middle character of a
 * token cannot be matched by a prefix query. Splitting the text
 * into space-separated bigrams at build time makes every two-character window
 * a normal token, with no runtime dependency and no native library.
 */
object ChineseIndex {

    private const val TAG = "ChineseIndex"
    private const val BATCH = 5000
    private const val SCHEMA_VERSION = "1"

    data class Stats(val senses: Int, val elapsedMs: Long)

    /** A reverse-lookup hit plus a short excerpt of the matching definition. */
    data class Hit(val headword: String, val snippet: String)

    private data class Reader(val db: SQLiteDatabase, val fts: Boolean)

    /** One read handle per dictionary, so toggling a dictionary never rebuilds another's index. */
    private val readers = HashMap<String, Reader>()

    /** Sanitize an id used as part of a file name. */
    private fun fileName(id: String, suffix: String = ""): String =
        "chinese_index_" + id.replace(Regex("[^A-Za-z0-9_-]"), "_") + suffix + ".db"

    fun path(context: Context, id: String): String = File(context.filesDir, fileName(id)).absolutePath
    fun exists(context: Context, id: String): Boolean = File(context.filesDir, fileName(id)).isFile

    fun hasUsableIndex(context: Context, id: String): Boolean =
        exists(context, id) && reader(path(context, id), id) != null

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
        var ftsReady = false
        val db = SQLiteDatabase.openOrCreateDatabase(build.absolutePath, null)
        try {
            db.execSQL("PRAGMA journal_mode=OFF")
            db.execSQL("PRAGMA synchronous=OFF")
            db.execSQL(
                """CREATE TABLE zh(
                       id INTEGER PRIMARY KEY,
                       headword TEXT NOT NULL,
                       plain TEXT NOT NULL,
                       plain_bi TEXT NOT NULL)"""
            )
            db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
            try {
                db.execSQL(
                    """CREATE VIRTUAL TABLE zh_fts USING fts5(
                           plain, plain_bi,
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
                    "INSERT INTO zh(id, headword, plain, plain_bi) VALUES(?,?,?,?)"
                )
                var id = 1L
                forEachSense(source) { headword, plain ->
                    if (plain.isNotEmpty()) {
                        insert.clearBindings()
                        insert.bindLong(1, id++)
                        insert.bindString(2, headword)
                        insert.bindString(3, plain)
                        insert.bindString(4, bigrams(plain))
                        insert.executeInsert()
                        count++
                        if (count % BATCH == 0) {
                            onProgress(count)
                            db.setTransactionSuccessful()
                            db.endTransaction()
                            db.beginTransaction()
                        }
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                if (db.inTransaction()) db.endTransaction()
            }
            if (count == 0) throw IOException("No Chinese senses to index")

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
            readers.remove(id)?.db?.close()
        }
        if (target.exists() && !target.delete()) {
            build.delete()
            throw IOException("Cannot replace the existing Chinese index")
        }
        if (!build.renameTo(target)) {
            build.delete()
            throw IOException("Cannot store the Chinese index")
        }
        return Stats(count, System.currentTimeMillis() - started)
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
     * uses tiered recall (exact phrase, prefix, bigram phrase/prefix, LIKE) with
     * bm25 weighting the plain column above the bigram column. Deduplicates by
     * headword so the first (highest priority) dictionary wins, and never
     * exceeds [limit].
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
            val reader = reader(path(context, id), id) ?: continue
            for ((headword, snippet) in lookupOne(reader, query, limit - out.size)) {
                if (out.size >= limit) break
                // putAll() would let a lower-priority dictionary overwrite an
                // earlier hit; keep the first one instead.
                if (!out.containsKey(headword)) out[headword] = snippet
            }
        }
        return out.map { Hit(it.key, it.value) }
    }

    private fun lookupOne(reader: Reader, query: String, limit: Int): Map<String, String> {
        val out = linkedMapOf<String, String>()

        if (reader.fts) {
            // A single CJK character can be the second character of a token,
            // which no FTS5 prefix expression can express.
            // Reserve half of the budget for the LIKE substring tier so those
            // hits are not crowded out by ranked FTS5 results.
            val singleChar = query.length == 1 && isHan(query[0])
            val ftsBudget = if (singleChar) limit / 2 else limit
            val sql = """SELECT z.headword, z.plain FROM zh_fts f
                         JOIN zh z ON z.rowid=f.rowid
                         WHERE zh_fts MATCH ?
                         ORDER BY bm25(zh_fts, 10.0, 1.0)"""
            val phrase = escapeFts(query)
            val bi = bigrams(query)
            // A quoted FTS5 phrase cannot take a trailing '*', so the old
            // "\"phrase\"*" expression always failed and the prefix tier never
            // returned anything. Use a bareword prefix token instead.
            val expressions = mutableListOf(phrase)
            prefixToken(query)?.let { expressions.add(it) }
            // A single character matches bigrams starting with it, which needs
            // a bareword prefix (an FTS5 quoted phrase cannot take a trailing
            // '*'). Longer input matches its bigram sequence as one phrase.
            expressions.add(
                if (bi == query && query.length == 1 && isHan(query[0])) {
                    "plain_bi : $query*"
                } else {
                    "plain_bi : ${escapeFts(bi)}"
                }
            )
            for (expr in expressions) {
                if (out.size >= ftsBudget) break
                val c = try {
                    reader.db.rawQuery(sql, arrayOf(expr))
                } catch (t: Throwable) {
                    Log.w(TAG, "FTS5 expression failed: $expr", t)
                    continue
                }
                c.use {
                    while (it.moveToNext() && out.size < ftsBudget) {
                        val hw = it.getString(0)
                        if (!out.containsKey(hw)) out[hw] = snippet(it.getString(1), query)
                    }
                }
            }
        }

        // LIKE is both the no-FTS5 path and a final safety net that catches
        // characters FTS5 token boundaries cannot express.
        if (out.size < limit) {
            val remaining = limit - out.size
            val c = try {
                reader.db.rawQuery(
                    """SELECT headword, MIN(plain) FROM zh
                       WHERE plain LIKE ? ESCAPE '\'
                       GROUP BY headword
                       ORDER BY MIN(CASE WHEN plain = ? THEN 0 ELSE 1 END), MIN(LENGTH(plain))
                       LIMIT $remaining""",
                    arrayOf("%${escapeLike(query)}%", query)
                )
            } catch (_: Throwable) {
                null
            }
            c?.use {
                while (it.moveToNext()) {
                    val hw = it.getString(0)
                    if (!out.containsKey(hw)) out[hw] = snippet(it.getString(1), query)
                }
            }
        }
        return out
    }

    private fun reader(p: String, id: String): Reader? = synchronized(this) {
        val hit = readers[id]
        if (hit != null && hit.db.isOpen) return@synchronized hit
        readers.remove(id)?.db?.close()
        return@synchronized try {
            val db = SQLiteDatabase.openDatabase(p, null, SQLiteDatabase.OPEN_READONLY)
            try {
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
        readers.remove(id)?.db?.close()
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

    /** Short excerpt around the first occurrence, for the result card. */
    private fun snippet(plain: String, query: String): String {
        val at = plain.indexOf(query)
        if (at < 0) return plain.take(120)
        val start = max(0, at - 24)
        val end = min(plain.length, at + query.length + 60)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < plain.length) "…" else ""
        return prefix + plain.substring(start, end).trim() + suffix
    }
}
