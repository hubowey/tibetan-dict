package com.hubowey.tibetandict.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Thin wrapper over the pre-built dictionary SQLite database.
 * The DB is ~113 MB and is expected to be downloaded to app-private storage
 * (or copied from assets on first launch) rather than shipped inside the APK.
 * Uses the platform SQLite only - no Room / no third-party dependencies.
 */
class DictionaryDb(private val context: Context) : DictionarySource {

    override val displayName: String = "SQLite (.db)"

    private var db: SQLiteDatabase? = null

    /** Some platform SQLite builds omit FTS5; queries then fall back to LIKE. */
    private var ftsAvailable = false

    /** Open a read-only database from an app-private file path. */
    fun open(dbPath: String): Boolean {
        return try {
            val file = File(dbPath)
            if (!file.exists()) return false
            val opened = SQLiteDatabase.openDatabase(
                dbPath, null, SQLiteDatabase.OPEN_READONLY
            )
            db = opened
            ftsAvailable = detectFts(opened)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun detectFts(database: SQLiteDatabase): Boolean = try {
        // A table that exists but was never populated is not usable; check the
        // index size so queries take the LIKE fallback instead of returning
        // empty results silently.
        database.rawQuery("SELECT count(*) FROM words_fts", null)
            .use { it.moveToFirst() && it.getLong(0) > 0 }
    } catch (_: Throwable) {
        false
    }

    fun isOpen(): Boolean = db != null && db!!.isOpen

    override fun close() {
        db?.close()
        db = null
    }

    /** Default app-private location for the downloaded dictionary. */
    fun defaultPath(): String = File(context.filesDir, "dict.db").absolutePath

    data class Sense(val html: String, val plain: String)
    data class Entry(val headword: String, val senses: List<Sense>)

    private fun sensesFor(wordIds: List<Long>): Map<Long, List<Sense>> {
        if (wordIds.isEmpty()) return emptyMap()
        val out = HashMap<Long, MutableList<Sense>>()
        val placeholders = wordIds.joinToString(",") { "?" }
        val c = db!!.rawQuery(
            "SELECT word_id, html, plain FROM senses WHERE word_id IN ($placeholders)" +
                " ORDER BY word_id, id",
            wordIds.map { it.toString() }.toTypedArray()
        )
        c.use {
            while (it.moveToNext()) {
                out.getOrPut(it.getLong(0)) { mutableListOf() }
                    .add(Sense(it.getString(1) ?: "", it.getString(2) ?: ""))
            }
        }
        return out
    }

    @Suppress("unused")
    private fun sensesFor(wordId: Long): List<Sense> {
        val out = mutableListOf<Sense>()
        val c = db!!.rawQuery(
            "SELECT html, plain FROM senses WHERE word_id=?", arrayOf(wordId.toString())
        )
        c.use {
            while (it.moveToNext()) out.add(Sense(it.getString(0) ?: "", it.getString(1) ?: ""))
        }
        return out
    }

    private fun entryFromHeadword(hw: String): Entry? {
        val c = db!!.rawQuery(
            "SELECT id FROM words WHERE headword=? LIMIT 1", arrayOf(hw)
        )
        val id = c.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        return Entry(hw, sensesFor(id))
    }

    /** Level A: exact headword or separator-less compact form. */
    override fun lookupExact(word: String): Entry? {
        val compact = word.replace(TSHEG.toString(), "")
        val c = db!!.rawQuery(
            "SELECT id FROM words WHERE headword=? OR compact=? LIMIT 1",
            arrayOf(word, compact)
        )
        val id = c.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        val hw = db!!.rawQuery(
            "SELECT headword FROM words WHERE id=?", arrayOf(id.toString())
        ).use { if (it.moveToFirst()) (it.getString(0) ?: word) else word }
        return Entry(hw, sensesFor(id))
    }

    /** Level C: recall candidate headwords sharing at least one syllable. */
    override fun recallBySyllables(syllables: List<String>, limitPerSyllable: Int): Set<String> {
        val out = linkedSetOf<String>()
        for (s in syllables) {
            val sql: String
            val args: Array<String>
            if (ftsAvailable) {
                sql = """SELECT w.headword FROM words_fts f
                         JOIN words w ON w.id=f.rowid WHERE f.syl MATCH ? LIMIT $limitPerSyllable"""
                args = arrayOf(escapeFts(s))
            } else {
                sql = "SELECT headword FROM words WHERE syl LIKE ? ESCAPE '\\' LIMIT $limitPerSyllable"
                args = arrayOf("%${escapeLike(s)}%")
            }
            val c = db!!.rawQuery(sql, args)
            c.use { while (it.moveToNext()) it.getString(0)?.let(out::add) }
        }
        return out
    }

    /** Prefix recall: full words beginning with the user's partial input. */
    override fun recallByPrefix(word: String, limit: Int): Set<String> {
        val compact = word.replace(TSHEG.toString(), "")
        val out = linkedSetOf<String>()
        if (ftsAvailable) {
            // An FTS5 quoted phrase cannot take a trailing '*', so the previous
            // "\"compact\"*" expression always threw and silently killed this
            // whole recall tier. Use a bareword prefix token instead.
            val expr = prefixToken(compact)
            if (expr != null) {
                val c = try {
                    db?.rawQuery(
                        "SELECT headword FROM words_fts WHERE words_fts MATCH ? LIMIT $limit",
                        arrayOf(expr)
                    )
                } catch (_: Throwable) {
                    null
                }
                c?.use { while (it.moveToNext() && out.size < limit) it.getString(0)?.let(out::add) }
            }
        }
        // LIKE is both the no-FTS5 path and a safety net for inputs whose
        // characters the tokenizer cannot express as a prefix token.
        if (out.size < limit) {
            val c = try {
                db?.rawQuery(
                    "SELECT headword FROM words WHERE compact LIKE ? ESCAPE '\\' LIMIT ${limit - out.size}",
                    arrayOf("${escapeLike(compact)}%")
                )
            } catch (_: Throwable) {
                null
            }
            c?.use { while (it.moveToNext() && out.size < limit) it.getString(0)?.let(out::add) }
        }
        return out
    }

    /** Reverse lookup: Chinese meaning -> Tibetan headwords. */
    override fun lookupChinese(text: String, limit: Int): List<Entry> {
        val rows = linkedMapOf<Long, String>()
        if (ftsAvailable) {
            val sql = """SELECT w.id, w.headword FROM senses_fts f
                        JOIN senses s ON s.id=f.rowid
                        JOIN words w ON w.id=s.word_id
                        WHERE senses_fts MATCH ?
                        ORDER BY bm25(senses_fts)"""
            // Exact phrase first; a bareword prefix then catches partial input
            // (unicode61 keeps consecutive CJK characters in one token).
            val expressions = listOfNotNull(escapeFts(text), prefixToken(text))
            for (expr in expressions) {
                if (rows.size >= limit) break
                val c = try { db!!.rawQuery(sql, arrayOf(expr)) } catch (_: Throwable) { continue }
                c.use {
                    while (it.moveToNext() && rows.size < limit) {
                        val id = it.getLong(0)
                        if (!rows.containsKey(id)) rows[id] = it.getString(1) ?: ""
                    }
                }
            }
        } else {
            val c = db!!.rawQuery(
                """SELECT w.id, w.headword,
                          MIN(CASE WHEN s.plain = ? THEN 0
                                   WHEN instr(s.plain, ?) = 1 THEN 1 ELSE 2 END) AS match_rank,
                          MIN(LENGTH(s.plain)) AS sense_length
                   FROM senses s
                   JOIN words w ON w.id=s.word_id
                   WHERE s.plain LIKE ? ESCAPE '\'
                   GROUP BY w.id, w.headword
                   ORDER BY match_rank, sense_length
                   LIMIT $limit""",
                arrayOf(text, text, "%${escapeLike(text)}%")
            )
            c.use { while (it.moveToNext()) rows[it.getLong(0)] = it.getString(1) ?: "" }
        }
        // One query for every matched word instead of one query per word.
        val senses = sensesFor(rows.keys.toList())
        return rows.map { Entry(it.value, senses[it.key] ?: emptyList()) }
    }

    /** All headwords, used once to build the in-memory segmentation trie. */
    override fun allHeadwords(): List<String> {
        val c = db!!.rawQuery("SELECT headword FROM words", null)
        return c.use {
            val l = mutableListOf<String>()
            while (it.moveToNext()) it.getString(0)?.let(l::add)
            l
        }
    }

    /**
     * Stream every plain sense in a single cursor. Used by [ChineseIndex] to
     * build its shadow index without issuing one query per headword.
     */
    fun forEachSense(block: (headword: String, plain: String) -> Unit) {
        val c = db!!.rawQuery(
            "SELECT w.headword, s.plain FROM senses s JOIN words w ON w.id=s.word_id", null
        )
        c.use {
            val hw = it.getColumnIndex("headword")
            val pl = it.getColumnIndex("plain")
            while (it.moveToNext()) block(it.getString(hw) ?: "", it.getString(pl) ?: "")
        }
    }

    companion object {
        const val TSHEG = '\u0f0b'  // Tibetan tsheg (་), syllable delimiter
        private fun escapeFts(s: String) = "\"${s.replace("\"", "\"\"")}\""

        /** Bareword prefix token: quoted FTS5 phrases cannot take a trailing '*'. */
        private fun prefixToken(s: String): String? =
            s.filter { it.isLetterOrDigit() || it.code in 0x0F00..0x0FFF }
                .takeIf { it.isNotEmpty() }
                ?.let { "$it*" }

        /** Escape LIKE wildcards so user input is matched literally. */
        private fun escapeLike(s: String) = s
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
    }
}
