package com.hubowey.tibetandict.data

import android.database.sqlite.SQLiteDatabase
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.text.Normalizer

/**
 * Converts a plain-text glossary (TSV / CSV) into the SQLite schema consumed
 * by [DictionaryDb], so a user-authored word list flows through the exact same
 * exact / prefix / syllable / Chinese-reverse matching pipeline as a converted
 * MDX dictionary. No native libraries and no extra dependencies are needed.
 *
 * Expected input: UTF-8, one entry per line, "headword <TAB> definition".
 * For .csv the first comma separates the fields (quoted fields supported).
 * Lines starting with '#' are comments; repeating a headword adds another sense.
 * Definition text may contain lightweight HTML, matching the WebView renderer.
 */
object GlossaryImporter {

    data class Stats(val headwords: Int, val senses: Int)

    private const val TSHEG = '\u0f0b'
    private const val BATCH = 5000

    /** Build [target] from the glossary stream. Returns entry counts. */
    fun convert(input: InputStream, target: File): Stats {
        if (target.exists() && !target.delete()) {
            throw IOException("Cannot replace the existing build database")
        }
        val db = SQLiteDatabase.openOrCreateDatabase(target.absolutePath, null)
        var headwords = 0
        var senses = 0
        var ftsReady = false
        try {
            db.execSQL("PRAGMA journal_mode=OFF")
            db.execSQL("PRAGMA synchronous=OFF")
            ftsReady = createSchema(db)
            db.beginTransaction()
            try {
                val insertWord = db.compileStatement(
                    "INSERT INTO words(id, headword, compact, syl) VALUES(?,?,?,?)"
                )
                val insertSense = db.compileStatement(
                    "INSERT INTO senses(word_id, html, plain) VALUES(?,?,?)"
                )
                val ids = HashMap<String, Long>()
                var nextId = 1L
                var lineNo = 0
                var processed = 0
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        lineNo++
                        var text = line ?: continue
                        // Strip a UTF-8 BOM on the first line.
                        if (lineNo == 1 && text.startsWith("\uFEFF")) {
                            text = text.substring(1)
                        }
                        val trimmed = text.trim()
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                        if (text.contains('\uFFFD')) {
                            throw IOException("Glossary is not valid UTF-8 (line $lineNo)")
                        }
                        val (rawHead, rawDef) = splitFields(text)
                        val headword = Normalizer.normalize(rawHead.trim(), Normalizer.Form.NFC)
                        if (headword.isEmpty() || rawDef.isBlank()) continue

                        val wid = ids[headword] ?: run {
                            val id = nextId++
                            ids[headword] = id
                            insertWord.clearBindings()
                            insertWord.bindLong(1, id)
                            insertWord.bindString(2, headword)
                            insertWord.bindString(3, headword.replace(TSHEG.toString(), ""))
                            insertWord.bindString(4, syllables(headword).joinToString(" "))
                            insertWord.executeInsert()
                            headwords++
                            id
                        }
                        val html = rawDef.trim()
                        insertSense.clearBindings()
                        insertSense.bindLong(1, wid)
                        insertSense.bindString(2, html)
                        insertSense.bindString(3, plain(html))
                        insertSense.executeInsert()
                        senses++
                        processed++
                        // Keep transactions bounded for large glossaries.
                        if (processed % BATCH == 0) {
                            db.setTransactionSuccessful()
                            db.endTransaction()
                            db.beginTransaction()
                        }
                    }
                }
                if (senses == 0) throw IOException("No valid glossary entries found")
                db.setTransactionSuccessful()
            } finally {
                if (db.inTransaction()) db.endTransaction()
            }

            if (ftsReady) {
                // External-content FTS5 tables are fed from words/senses.
                try {
                    db.execSQL("INSERT INTO words_fts(words_fts) VALUES('rebuild')")
                    db.execSQL("INSERT INTO senses_fts(senses_fts) VALUES('rebuild')")
                } catch (_: Throwable) {
                    // DictionaryDb detects missing FTS5 and falls back to LIKE.
                }
            }
            db.execSQL("INSERT INTO meta(key,value) VALUES('source','User glossary (TSV/CSV)')")
            db.execSQL("INSERT INTO meta(key,value) VALUES('schema_version','2')")
        } finally {
            db.close()
        }
        return Stats(headwords, senses)
    }

    /** Returns true when the platform SQLite provides the FTS5 module. */
    private fun createSchema(db: SQLiteDatabase): Boolean {
        db.execSQL(
            """CREATE TABLE words(
                   id INTEGER PRIMARY KEY,
                   headword TEXT NOT NULL,
                   compact TEXT NOT NULL,
                   syl TEXT NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE senses(
                   id INTEGER PRIMARY KEY,
                   word_id INTEGER NOT NULL,
                   html TEXT NOT NULL,
                   plain TEXT NOT NULL)"""
        )
        db.execSQL("CREATE INDEX idx_senses_word ON senses(word_id)")
        db.execSQL("CREATE INDEX idx_words_headword ON words(headword)")
        db.execSQL("CREATE INDEX idx_words_compact ON words(compact)")
        db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
        var ftsReady = true
        val ftsStatements = arrayOf(
            """CREATE VIRTUAL TABLE words_fts USING fts5(
                   headword, compact, syl,
                   content='words', content_rowid='id', tokenize='unicode61')""",
            """CREATE VIRTUAL TABLE senses_fts USING fts5(
                   plain, content='senses', content_rowid='id', tokenize='unicode61')"""
        )
        for (stmt in ftsStatements) {
            try {
                db.execSQL(stmt)
            } catch (_: Throwable) {
                ftsReady = false
            }
        }
        return ftsReady
    }

    private fun syllables(word: String): List<String> =
        word.split(TSHEG).filter { it.isNotEmpty() }

    /** Split "headword <TAB> definition", or the first comma for CSV. */
    private fun splitFields(line: String): Pair<String, String> {
        val tab = line.indexOf('\t')
        if (tab >= 0) return line.substring(0, tab) to line.substring(tab + 1)
        if (line.startsWith("\"")) {
            val close = line.indexOf('"', 1)
            if (close > 0) {
                val head = line.substring(1, close)
                val rest = if (close + 1 < line.length && line[close + 1] == ',') {
                    line.substring(close + 2)
                } else ""
                return head to unquote(rest)
            }
        }
        val comma = line.indexOf(',')
        if (comma >= 0) return line.substring(0, comma) to unquote(line.substring(comma + 1))
        return line to ""
    }

    private fun unquote(s: String): String =
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s.substring(1, s.length - 1).replace("\"\"", "\"")
        } else s

    private fun plain(html: String): String {
        val decoded = Regex("<[^>]+>").replace(html, " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
        return Normalizer.normalize(decoded, Normalizer.Form.NFC)
            .replace(Regex("\\s+"), " ").trim()
    }
}
