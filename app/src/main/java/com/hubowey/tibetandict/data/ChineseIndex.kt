package com.hubowey.tibetandict.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * A lightweight Chinese reverse-lookup index (a "shadow index") built once per
 * imported dictionary.
 *
 * MDX indexes headwords only, so without this the Chinese reverse lookup can
 * only scan a small fraction of the articles. This index stores just the clean
 * Chinese gloss units and their unigram/bigram tokens - never the dictionary
 * data itself - and turns both the MDX and the SQLite backend into one FTS5
 * inverted query path.
 *
 * Version 2 indexes the individual gloss units of a sense (joined by
 * [GLOSS_SEPARATOR]) instead of the whole sense paragraph. That is what makes a
 * Chinese query land on the right Tibetan headword: for 水 the 2296 senses that
 * merely mention water anywhere in their text are no longer treated the same as
 * the 62 whose gloss unit is exactly 水. Hits are ranked by how the query met
 * the gloss - unit equals query, gloss contains query, only an example contains
 * it - and ties are broken by gloss length, so the most specific headword wins.
 *
 * Version 4 makes the build survivable and resumable: the processed count is
 * committed with the rows, an interrupted build continues where it stopped, and
 * only an index marked as completed is served to queries. It also stops storing
 * the whole sense paragraph next to the gloss units - LIKE already ranks the
 * gloss units better, and the extra two columns doubled the file on disk.
 *
 * Version 5 splits glosses on brackets as well as punctuation so a parenthetical
 * note like `大圆满 ( 红教密法之一 )` yields the clean unit `大圆满`. Lookups now
 * rank hits by the share of a unit covered by the query (exact unit first), and
 * drop units with too little coverage so example sentences do not crowd out real
 * definitions.
 *
 * Version 6 stores one row per gloss unit instead of one row per sense, with an
 * FTS5 inverted index over space-separated unigram/bigram tokens. A query now
 * recalls candidates through MATCH (O(log N + hits)) before the hit-ratio
 * scorer runs, instead of full-table LIKE scanning every sense of every
 * dictionary. Results from all enabled dictionaries are ranked together by
 * coverage ratio, unit position and dictionary priority, and the result card
 * renders the matched unit directly without an MDX random read per hit.
 *
 * The bigram token column works around a real limitation: platform SQLite
 * cannot register custom FTS5 tokenizers, and unicode61 keeps a run of
 * consecutive CJK characters in a single token, so a trailing or middle
 * character of a token cannot be matched by a prefix query. Writing the text
 * as space-separated unigrams and bigrams at build time makes every character
 * and two-character window a normal FTS5 token, with no runtime dependency and
 * no native library.
 */
/**
 * CSS rule left over after the HTML strip, e.g. `p{color:#000}`.
 *
 * Kept top-level so the JVM tests can compile-check it without loading
 * [ChineseIndex]; an invalid pattern in the object initialiser is what broke
 * the app.
 */
internal const val CSS_BLOCK_PATTERN = "p\\{[^}]*\\}"

/** Separator that keeps the individual gloss units of one sense apart. */
internal const val GLOSS_SEPARATOR = "|"

/**
 * Minimum share of a gloss unit covered by the query for a reverse-lookup hit
 * to be shown. A unit equal to the query scores 1.0, "大圆满" for "圆满" scores
 * 0.67, while an example such as "他圆满支" scores 0.5 or less and is dropped.
 */
internal const val MIN_HIT_RATIO = 0.5

/** Split a sense paragraph on punctuation and brackets that separate glosses. */
internal fun splitSenseChunks(text: String): List<String> {
    val out = ArrayList<String>()
    var start = 0
    for (i in text.indices) {
        val c = text[i]
        val cut = c == '\n' || c == '。' || c == '；' || c == ';' || c == '，' || c == ',' ||
            c == '、' || c == '：' || c == ':' || c == '！' || c == '？' || c == '|' ||
            c == '(' || c == ')' || c == '（' || c == '）'
        if (cut) {
            if (i > start) out.add(text.substring(start, i))
            start = i + 1
        }
    }
    if (start < text.length) out.add(text.substring(start))
    return out
}

/** Best gloss unit match: ratio = query length / unit length, unit position, offset. */
internal data class UnitMatch(val ratio: Double, val unitOrd: Int, val offset: Int)

internal fun bestUnitMatch(gloss: String, query: String, separator: String = GLOSS_SEPARATOR): UnitMatch? {
    var best: UnitMatch? = null
    var ord = 0
    for (unit in gloss.split(separator)) {
        val at = unit.indexOf(query)
        if (at >= 0 && unit.isNotEmpty()) {
            val ratio = query.length.toDouble() / unit.length
            val prev = best
            if (prev == null || ratio > prev.ratio || (ratio == prev.ratio && ord < prev.unitOrd)) {
                best = UnitMatch(ratio, ord, at)
            }
        }
        ord++
    }
    return best
}

internal data class ReverseCandidate(val headword: String, val gloss: String)

/** One indexed gloss unit, with the priority of the dictionary it came from. */
internal data class UnitCandidate(
    val headword: String,
    val unit: String,
    val unitOrd: Int = 0,
    val dictIndex: Int = 0
)

internal data class RankedReverseHit(
    val headword: String,
    val snippet: String,
    val ratio: Double,
    val unitOrd: Int
)

internal data class RankedUnitHit(
    val headword: String,
    val snippet: String,
    val ratio: Double,
    val unitOrd: Int,
    val dictIndex: Int
)

/** Short excerpt of the unit that made a hit, with the query in context. */
internal fun glossSnippet(unit: String, query: String): String {
    val at = unit.indexOf(query)
    val body = if (at < 0) {
        unit.take(120)
    } else {
        val start = maxOf(0, at - 12)
        val end = minOf(unit.length, at + query.length + 36)
        (if (start > 0) "…" else "") +
            unit.substring(start, end).trim() +
            (if (end < unit.length) "…" else "")
    }
    return body.replace(GLOSS_SEPARATOR, "；")
}

/**
 * Rank one row per gloss unit, deduplicated by headword and merged across all
 * enabled dictionaries in one global pass. Order: coverage ratio desc, unit
 * position asc, dictionary priority asc, then headword length/text. Units whose
 * coverage is at or below [minRatio] are dropped so passing mentions in examples
 * never crowd out real definitions.
 */
internal fun rankUnitCandidates(
    candidates: List<UnitCandidate>,
    query: String,
    limit: Int,
    minRatio: Double = MIN_HIT_RATIO
): List<RankedUnitHit> {
    if (query.isEmpty() || limit <= 0) return emptyList()
    val best = LinkedHashMap<String, RankedUnitHit>()
    for (c in candidates) {
        if (c.unit.isEmpty() || !c.unit.contains(query)) continue
        val ratio = query.length.toDouble() / c.unit.length
        // Strictly greater: a unit half covered by the query (e.g. "他圆满支"
        // for "圆满") is a passing mention, not a definition.
        if (ratio <= minRatio) continue
        val existing = best[c.headword]
        if (existing != null && (existing.ratio > ratio ||
                (existing.ratio == ratio && existing.unitOrd <= c.unitOrd))) continue
        best[c.headword] = RankedUnitHit(
            headword = c.headword,
            snippet = glossSnippet(c.unit, query),
            ratio = ratio,
            unitOrd = c.unitOrd,
            dictIndex = c.dictIndex
        )
    }
    return best.values
        .sortedWith(
            compareByDescending<RankedUnitHit> { it.ratio }
                .thenBy { it.unitOrd }
                .thenBy { it.dictIndex }
                .thenBy { it.headword.length }
                .thenBy { it.headword }
        )
        .take(limit)
}

/**
 * Space-separated unigrams and bigrams of every CJK run in [text], so unicode61
 * indexes each character and adjacent pair as its own FTS5 token.
 */
internal fun indexTokens(text: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
        if (!isHanChar(text[i])) {
            i++
            continue
        }
        var j = i
        while (j < text.length && isHanChar(text[j])) j++
        val run = text.substring(i, j)
        for (k in run.indices) {
            appendToken(out, run[k].toString())
            if (k + 1 < run.length) appendToken(out, run.substring(k, k + 2))
        }
        i = j
    }
    return out.toString()
}

private fun appendToken(out: StringBuilder, token: String) {
    if (out.isNotEmpty()) out.append(' ')
    out.append(token)
}

private fun isHanChar(c: Char): Boolean = c.code in 0x3400..0x9FFF

/**
 * Pick a selective single-token MATCH expression that every unit containing
 * [query] must also contain: the longest adjacent Han pair when available,
 * otherwise a single Han character. Recall is a superset; the exact hit-ratio
 * scorer filters it down afterwards.
 */
internal fun recallExpression(query: String): String? {
    val grams = indexTokens(query).split(' ').filter { it.isNotEmpty() }
    if (grams.isEmpty()) return null
    val anchor = grams.firstOrNull { it.length >= 2 } ?: grams.last()
    return "tokens : " + escapeFtsToken(anchor)
}

private fun escapeFtsToken(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""

/**
 * Adapter over the `|`-joined gloss representation for tests and callers that
 * still hold a whole sense; delegates to [rankUnitCandidates].
 */
internal fun rankReverseHits(
    candidates: List<ReverseCandidate>,
    query: String,
    limit: Int,
    minRatio: Double = MIN_HIT_RATIO,
    separator: String = GLOSS_SEPARATOR
): List<RankedReverseHit> {
    val units = ArrayList<UnitCandidate>()
    for (c in candidates) {
        c.gloss.split(separator).forEachIndexed { ord, unit ->
            units.add(UnitCandidate(c.headword, unit, ord))
        }
    }
    return rankUnitCandidates(units, query, limit, minRatio).map {
        RankedReverseHit(it.headword, it.snippet, it.ratio, it.unitOrd)
    }
}

object ChineseIndex {

    private const val TAG = "ChineseIndex"

    /**
     * Senses per committed batch. Small enough that an interrupted build loses
     * one batch of work instead of the whole walk.
     */
    private const val BATCH = 2000
    private const val SCHEMA_VERSION = "6"

    /** `meta` keys that make a partial build resumable and a finished one detectable. */
    private const val META_SCHEMA = "schema_version"
    private const val META_UNIT = "unit"
    private const val META_PHASE = "phase"
    private const val META_PROCESSED = "processed"
    private const val META_ROWS = "rows"
    private const val META_COMPLETED = "completed"
    private const val PHASE_SCAN = "scan"
    private const val PHASE_FTS = "fts"

    /** Longest gloss unit kept in the index; longer ones are truncated. */
    private const val MAX_GLOSS_CHARS = 40

    /** Most gloss units taken from one sense. */
    private const val MAX_GLOSS_UNITS = 10

    /** Max candidate rows recalled per FTS5 expression before exact re-ranking. */
    private const val RECALL_CAP = 6000

    /** Marker written for a dictionary that has no Chinese gloss at all. */
    private const val EMPTY_MARKER_SUFFIX = ".none"

    /** How long such a dictionary is left alone before a rebuild is retried. */
    private const val EMPTY_RETRY_MS = 7L * 24 * 60 * 60 * 1000

    /** Marker written after a build failed, so it is not retried on every query. */
    private const val FAIL_MARKER_SUFFIX = ".fail"

    /** How long a failed dictionary is left alone before its build is retried. */
    private const val FAIL_RETRY_MS = 24L * 60 * 60 * 1000

    data class Stats(val senses: Int, val elapsedMs: Long)

    /** A reverse-lookup hit, the matched unit, and its dictionary's index. */
    data class Hit(val headword: String, val snippet: String, val dictIndex: Int = 0)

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
     * Three markers keep this from turning into a build that restarts forever:
     * a dictionary with no Chinese gloss leaves an empty marker, a dictionary
     * whose build failed leaves a fail marker, and both are ignored for a while.
     * A partial `.build` file is never a reason to start over - [rebuild]
     * continues it from the last committed sense.
     */
    fun needsRebuild(context: Context, id: String): Boolean {
        if (hasUsableIndex(context, id)) return false
        val files = context.filesDir
        if (recent(File(files, fileName(id, FAIL_MARKER_SUFFIX)), FAIL_RETRY_MS)) return false
        if (recent(File(files, fileName(id, EMPTY_MARKER_SUFFIX)), EMPTY_RETRY_MS)) return false
        return true
    }

    private fun recent(file: File, window: Long): Boolean =
        file.isFile && System.currentTimeMillis() - file.lastModified() < window

    /**
     * Record a failed build so [needsRebuild] backs off instead of rebuilding on
     * every Chinese query. A dictionary that threw half way through used to be
     * retried by the next query, so the screen stayed on "building index" for as
     * long as the user kept typing.
     */
    fun markFailed(context: Context, id: String, cause: Throwable) {
        val marker = File(context.filesDir, fileName(id, FAIL_MARKER_SUFFIX))
        runCatching {
            marker.writeText(
                "${System.currentTimeMillis()}\n${cause.javaClass.name}\n${cause.message ?: ""}"
            )
        }.onFailure { Log.w(TAG, "Cannot record index failure for $id", it) }
    }

    /**
     * Build, or continue, the index in a temporary file and swap it in only once
     * it is complete.
     *
     * The build is resumable. Every [BATCH] senses the processed count is
     * committed to `meta` inside the same transaction as the rows, and the next
     * call continues from that count instead of from the first headword, so a
     * kill costs one batch rather than the entire walk. The unfinished file is
     * kept on disk between such attempts.
     *
     * Only an index carrying [META_COMPLETED] is served to queries, so a
     * half-built file can never be mistaken for the finished answer.
     *
     * [onProgress] reports the number of processed senses on the caller's thread
     * (already a background thread); the caller decides how to display it.
     */
    fun rebuild(
        context: Context,
        id: String,
        source: DictionarySource,
        onProgress: (Int) -> Unit = {}
    ): Stats {
        val started = System.currentTimeMillis()
        val files = context.filesDir
        val build = File(files, fileName(id, ".build"))
        val target = File(files, fileName(id))
        val unit = enumUnit(source)

        // A file written by another schema - or by another backend, which counts
        // its rows differently - cannot be continued: its processed count means
        // something else. Start over in that case.
        val previous = readMeta(build)
        val resume = previous[META_SCHEMA] == SCHEMA_VERSION && previous[META_UNIT] == unit
        if (build.exists() && !resume) {
            if (!build.delete()) throw IOException("Cannot replace the existing index build file")
        }

        val phase = if (resume) previous[META_PHASE] else null
        val resumedFrom = if (resume) (previous[META_PROCESSED]?.toIntOrNull() ?: 0) else 0
        // Row level resume is exact for the SQLite backend. For MDX one headword
        // may carry several senses, so the last headword is walked again rather
        // than skipped (a repeated row is deduplicated by headword at query time,
        // a skipped one would silently lose senses).
        val exactResume = source is DictionaryDb
        var processed = resumedFrom
        var rows = if (resume) (previous[META_ROWS]?.toIntOrNull() ?: 0) else 0
        var ftsReady = false

        val db = SQLiteDatabase.openOrCreateDatabase(build.absolutePath, null)
        try {
            db.execSQL("PRAGMA journal_mode=OFF")
            db.execSQL("PRAGMA synchronous=OFF")
            if (!resume) {
                processed = 0
                rows = 0
                createTables(db, unit)
            }

            if (phase != PHASE_FTS) {
                var pending = 0
                db.beginTransaction()
                try {
                    val insert = db.compileStatement(
                        "INSERT INTO zh_unit(headword, unit_ord, unit, tokens)" +
                            " VALUES(?,?,?,?)"
                    )
                    forEachSense(source, resumedFrom) { at, headword, _, plain ->
                        val units = glossUnitList(plain)
                        for ((ord, unit) in units.withIndex()) {
                            insert.clearBindings()
                            insert.bindString(1, headword)
                            insert.bindLong(2, ord.toLong())
                            insert.bindString(3, unit)
                            insert.bindString(4, indexTokens(unit))
                            insert.executeInsert()
                            rows++
                        }
                        processed = if (exactResume) at + 1 else at
                        pending++
                        if (pending >= BATCH) {
                            writeMeta(db, processed, rows)
                            db.setTransactionSuccessful()
                            db.endTransaction()
                            db.beginTransaction()
                            pending = 0
                            onProgress(processed)
                        }
                    }
                    writeMeta(db, processed, rows)
                    db.setTransactionSuccessful()
                } finally {
                    if (db.inTransaction()) db.endTransaction()
                }
                db.execSQL(
                    "INSERT OR REPLACE INTO meta(key,value) VALUES('$META_PHASE','$PHASE_FTS')"
                )
            }

            ftsReady = hasFts(db)
            if (rows == 0) {
                // English-only dictionaries have nothing to reverse-index; the
                // marker stops every launch from re-walking 100k headwords.
                runCatching {
                    File(files, fileName(id, EMPTY_MARKER_SUFFIX)).writeText("no-chinese")
                }
                build.delete()
                throw IOException("No Chinese senses to index")
            }

            // External-content tables are populated from zh_unit in one pass.
            if (ftsReady) {
                try {
                    db.execSQL("INSERT INTO zh_unit_fts(zh_unit_fts) VALUES('rebuild')")
                } catch (t: Throwable) {
                    Log.w(TAG, "FTS5 rebuild failed, falling back to LIKE", t)
                    ftsReady = false
                }
            }
            db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('$META_COMPLETED','1')")
        } finally {
            db.close()
        }

        synchronized(this) {
            releaseReader(id)
        }
        // Keep the previous index around until the new one is in place, so a
        // failed rename leaves a usable index instead of none at all.
        val backup = File(files, fileName(id, ".old"))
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
            File(files, fileName(id, EMPTY_MARKER_SUFFIX)).delete()
            File(files, fileName(id, FAIL_MARKER_SUFFIX)).delete()
        }
        return Stats(processed, System.currentTimeMillis() - started)
    }

    private fun createTables(db: SQLiteDatabase, unit: String) {
        // One row per gloss unit: the exact unit is kept for hit-ratio scoring
        // and result rendering, while `tokens` carries unigrams and bigrams for
        // FTS5 inverted recall on platforms with unicode61 only.
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS zh_unit(
                   id INTEGER PRIMARY KEY,
                   headword TEXT NOT NULL,
                   unit_ord INTEGER NOT NULL,
                   unit TEXT NOT NULL,
                   tokens TEXT NOT NULL)"""
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY, value TEXT)")
        db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('$META_SCHEMA','$SCHEMA_VERSION')")
        db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('$META_UNIT','$unit')")
        db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('$META_PHASE','$PHASE_SCAN')")
        db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('$META_PROCESSED','0')")
        db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('$META_ROWS','0')")
        try {
            db.execSQL(
                """CREATE VIRTUAL TABLE IF NOT EXISTS zh_unit_fts USING fts5(
                       tokens,
                       content='zh_unit', content_rowid='id',
                       tokenize='unicode61')"""
            )
        } catch (t: Throwable) {
            Log.w(TAG, "FTS5 unavailable, falling back to LIKE lookups", t)
        }
    }

    /** Write the resume point; must run inside the transaction it belongs to. */
    private fun writeMeta(db: SQLiteDatabase, processed: Int, rows: Int) {
        db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('$META_PROCESSED','$processed')")
        db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('$META_ROWS','$rows')")
    }

    private fun hasFts(db: SQLiteDatabase): Boolean = try {
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='zh_unit_fts'", null)
            .use { it.moveToFirst() }
    } catch (_: Throwable) {
        false
    }

    /** Read the `meta` table of an index file without keeping a handle on it. */
    private fun readMeta(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return try {
            val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            try {
                val out = HashMap<String, String>()
                db.rawQuery("SELECT key, value FROM meta", null).use { c ->
                    while (c.moveToNext()) {
                        val key = c.getString(0) ?: continue
                        out[key] = c.getString(1) ?: ""
                    }
                }
                out
            } finally {
                db.close()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Cannot read the index meta of ${file.name}", t)
            emptyMap()
        }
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
    internal fun glossUnits(plain: String): String =
        glossUnitList(plain).joinToString(GLOSS_SEPARATOR)

    /** Clean, ordered gloss units of one sense, ready to be stored as rows. */
    internal fun glossUnitList(plain: String): List<String> {
        var text = stripMarkup(plain)
        if (text.isBlank()) return emptyList()
        // Strip paired-bracket markup and source citations BEFORE splitting on
        // brackets, otherwise （甘肃版《藏汉词典》） would leave stray fragments
        // once parentheses become split boundaries.
        text = SOURCE_NOTE.replace(text, " ")
        text = BRACKET_MARKER.replace(text, " ")
        text = ENUM_MARKER.replace(text, " ")
        text = NUMBER_MARKER.replace(text, " ")
        // Examples carry the Tibetan phrase they illustrate; the Chinese
        // remainder ("井水") is still a useful unit, so keep it and drop only
        // the Tibetan itself.
        text = TIBETAN.replace(text, " ")
        val out = LinkedHashSet<String>()
        for (chunk in splitSenseChunks(text)) {
            val unit = cleanUnit(chunk)
            if (unit.isEmpty() || unit in NOISE_UNITS) continue
            out.add(unit)
            if (out.size >= MAX_GLOSS_UNITS) break
        }
        return out.toList()
    }

    private fun stripMarkup(plain: String): String {
        var text = HTML_TAG.replace(plain, " ")
        text = CSS_BLOCK.replace(text, " ")
        return text.trim()
    }

    /** Turn one split chunk into a clean Chinese gloss unit (empty when worthless). */
    private fun cleanUnit(chunk: String): String {
        if (chunk.isBlank()) return ""
        var s = SPACES.replace(chunk, " ").trim()
        s = s.trim('。', '；', ';', '，', ',', '、', '：', ':', '(', ')', '（', '）', '《', '》', '“', '”', '"')
        if (s.length == 1 && s in NOISE_UNITS) return ""
        if (s.length > MAX_GLOSS_CHARS) s = s.substring(0, MAX_GLOSS_CHARS)
        return s
    }

    /**
     * Stream every plain sense once, using the fastest path per backend.
     *
     * The first [skip] enumeration units are consumed without opening an
     * article, which is what makes a resumed build cheap: already indexed
     * headwords are counted, not parsed again. [block] receives the enumeration
     * index of the sense, which the caller stores as its resume point.
     */
    private fun forEachSense(
        source: DictionarySource,
        skip: Int = 0,
        block: (at: Int, headword: String, sense: Int, plain: String) -> Unit
    ) {
        var at = 0
        if (source is DictionaryDb) {
            source.forEachSense { headword, plain ->
                val index = at++
                if (index >= skip) block(index, headword, 0, plain)
            }
            return
        }
        // MDX has no definition index; enumerate headwords and read articles.
        for (headword in source.allHeadwords()) {
            val index = at++
            if (index < skip) continue
            val entry = try {
                source.lookupExact(headword)
            } catch (_: Throwable) {
                null
            } ?: continue
            var ordinal = 0
            for (sense in entry.senses) block(index, entry.headword, ordinal++, sense.plain)
        }
    }

    /** What one step of [forEachSense] counts, stored so a resume means the same thing. */
    private fun enumUnit(source: DictionarySource): String =
        if (source is DictionaryDb) "sense" else "headword"

    /**
     * Merge results from the indexes of all enabled dictionaries in one global
     * ranking pass (coverage ratio, unit position, dictionary priority). The
     * earlier per-dictionary loop let a poor hit in the first dictionary claim a
     * slot before a far better hit in the second; here every dictionary's
     * candidates compete on the same score.
     */
    fun lookup(
        context: Context,
        text: String,
        limit: Int = 40,
        ids: List<String> = emptyList()
    ): List<Hit> {
        val query = text.trim()
        if (query.isEmpty() || limit <= 0) return emptyList()
        val candidates = ArrayList<UnitCandidate>()
        ids.forEachIndexed { dictIndex, id ->
            if (!exists(context, id)) return@forEachIndexed
            val file = path(context, id)
            // The handle can go stale between reader() and pinning it, in which
            // case reader() hands out a fresh one on the retry.
            var handle = reader(file, id) ?: return@forEachIndexed
            if (!acquire(handle)) {
                handle = reader(file, id) ?: return@forEachIndexed
                if (!acquire(handle)) return@forEachIndexed
            }
            try {
                collectCandidates(handle, query, dictIndex, candidates)
            } finally {
                releaseRef(handle)
            }
        }
        return rankUnitCandidates(candidates, query, limit)
            .map { Hit(it.headword, it.snippet, it.dictIndex) }
    }

    /**
     * Inverted recall first: FTS5 MATCH returns only rows whose `tokens` contain
     * a character or pair from the query (O(log N + hits)) instead of scanning
     * every unit of every dictionary. On platforms without FTS5, degrade to a
     * LIKE scan over the unit table. Exact hit-ratio scoring happens afterwards
     * in [rankUnitCandidates].
     */
    private fun collectCandidates(
        reader: Reader,
        query: String,
        dictIndex: Int,
        out: MutableList<UnitCandidate>
    ) {
        val expr = recallExpression(query) ?: return
        if (reader.fts) {
            val sql = """SELECT u.headword, u.unit_ord, u.unit
                         FROM zh_unit_fts f JOIN zh_unit u ON u.id=f.rowid
                         WHERE zh_unit_fts MATCH ?
                         LIMIT ?"""
            val c = try {
                reader.db.rawQuery(sql, arrayOf(expr, RECALL_CAP.toString()))
            } catch (t: Throwable) {
                Log.w(TAG, "FTS5 recall failed: $expr", t)
                null
            }
            if (c != null) {
                c.use {
                    while (it.moveToNext()) {
                        val hw = it.getString(0) ?: continue
                        out.add(
                            UnitCandidate(
                                hw, it.getString(2) ?: "", it.getInt(1), dictIndex
                            )
                        )
                    }
                }
                return
            }
        }
        val likeSql = """SELECT headword, unit_ord, unit FROM zh_unit
                         WHERE unit LIKE ? ESCAPE '\' LIMIT ?"""
        val like = try {
            reader.db.rawQuery(likeSql, arrayOf("%${escapeLike(query)}%", RECALL_CAP.toString()))
        } catch (_: Throwable) {
            null
        }
        like?.use {
            while (it.moveToNext()) {
                val hw = it.getString(0) ?: continue
                out.add(UnitCandidate(hw, it.getString(2) ?: "", it.getInt(1), dictIndex))
            }
        }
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
                // A `.build` file being filled right now has rows but is not
                // the answer; only a finished index may be served.
                val completed = try {
                    db.rawQuery("SELECT value FROM meta WHERE key='$META_COMPLETED'", null)
                        .use { it.moveToFirst() && it.getString(0) == "1" }
                } catch (_: Throwable) {
                    false
                }
                if (!completed) {
                    db.close()
                    return@synchronized null
                }
                val hasRows = db.rawQuery("SELECT 1 FROM zh_unit LIMIT 1", null)
                    .use { it.moveToFirst() }
                if (!hasRows) {
                    db.close()
                    return@synchronized null
                }
                val fts = try {
                    // An unpopulated external-content table would make every
                    // FTS5 recall return nothing; fall back to LIKE in that case.
                    db.rawQuery("SELECT count(*) FROM zh_unit_fts", null)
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
        File(context.filesDir, fileName(id, FAIL_MARKER_SUFFIX)).delete()
        File(context.filesDir, fileName(id, EMPTY_MARKER_SUFFIX)).delete()
    }

    /** Escape LIKE wildcards so user input is matched literally. */
    private fun escapeLike(s: String) = s
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

}
