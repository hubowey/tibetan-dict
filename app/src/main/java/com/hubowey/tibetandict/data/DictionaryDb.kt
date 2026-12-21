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

    /** Open a read-only database from an app-private file path. */
    fun open(dbPath: String): Boolean {
        return try {
            val file = File(dbPath)
            if (!file.exists()) return false
            db = SQLiteDatabase.openDatabase(
                dbPath, null, SQLiteDatabase.OPEN_READONLY
            )
            true
        } catch (e: Exception) {
            false
        }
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

    private fun sensesFor(wordId: Long): List<Sense> {
        val out = mutableListOf<Sense>()
        val c = db!!.rawQuery(
            "SELECT html, plain FROM senses WHERE word_id=?", arrayOf(wordId.toString())
        )
        c.use {
            while (it.moveToNext()) out.add(Sense(it.getString(0), it.getString(1)))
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
        ).use { if (it.moveToFirst()) it.getString(0) else word }
        return Entry(hw, sensesFor(id))
    }

    /** Level C: recall candidate headwords sharing at least one syllable. */
    override fun recallBySyllables(syllables: List<String>, limitPerSyllable: Int): Set<String> {
        val out = linkedSetOf<String>()
        for (s in syllables) {
            val c = db!!.rawQuery(
                """SELECT w.headword FROM words_fts f
                   JOIN words w ON w.id=f.rowid WHERE f.syl MATCH ? LIMIT $limitPerSyllable""",
                arrayOf(escapeFts(s))
            )
            c.use { while (it.moveToNext()) out.add(it.getString(0)) }
        }
        return out
    }

    /** Prefix recall: full words beginning with the user's partial input. */
    override fun recallByPrefix(word: String, limit: Int): Set<String> {
        val compact = word.replace(TSHEG.toString(), "")
        val c = db!!.rawQuery(
            "SELECT headword FROM words_fts WHERE words_fts MATCH ? LIMIT $limit",
            arrayOf("\"$compact\"*")
        )
        return c.use { val s = linkedSetOf<String>(); while (it.moveToNext()) s.add(it.getString(0)); s }
    }

    /** Reverse lookup: Chinese meaning -> Tibetan headwords. */
    override fun lookupChinese(text: String, limit: Int): List<Entry> {
        val c = db!!.rawQuery(
            """SELECT w.id, w.headword FROM senses_fts f
               JOIN senses s ON s.id=f.rowid
               JOIN words w ON w.id=s.word_id
               WHERE senses_fts MATCH ? LIMIT $limit""",
            arrayOf(escapeFts(text))
        )
        val rows = c.use {
            val l = mutableListOf<Pair<Long, String>>()
            while (it.moveToNext()) l.add(it.getLong(0) to it.getString(1))
            l
        }
        return rows.map { Entry(it.second, sensesFor(it.first)) }
    }

    /** All headwords, used once to build the in-memory segmentation trie. */
    override fun allHeadwords(): List<String> {
        val c = db!!.rawQuery("SELECT headword FROM words", null)
        return c.use { val l = mutableListOf<String>(); while (it.moveToNext()) l.add(it.getString(0)); l }
    }

    companion object {
        const val TSHEG = '\u0f0b'  // Tibetan tsheg (་), syllable delimiter
        private fun escapeFts(s: String) = "\"${s.replace("\"", "\"\"")}\""
    }
}
