package com.example.tibetandict.data

import io.github.eb4j.mdict.MDictDictionary
import java.text.Normalizer

/**
 * Dictionary backend backed directly by an MDX file via mdict4j.
 * No pre-conversion needed: the user imports the original .mdx and queries
 * are answered in a few milliseconds. Verified against a real MDX 2.0 file
 * whose index is "encrypted" (mdict4j handles it transparently).
 */
class MdxDictionary(private val path: String) : DictionarySource {

    override val displayName: String = "MDX (.mdx)"

    private val dict: MDictDictionary = MDictDictionary.loadDictionary(path)

    // mdict4j indexes headwords verbatim, so a separator-less query does not
    // match by itself. Build a compact -> original map once for that case.
    private val compactToHeadword: Map<String, String> by lazy {
        val map = HashMap<String, String>()
        for (letter in TIBETAN_LETTERS) {
            val entries = dict.getEntriesPredictive(letter.toString()) ?: continue
            for (e in entries) {
                map.putIfAbsent(e.key.replace(TSHEG.toString(), ""), e.key)
            }
        }
        map
    }

    companion object {
        const val TSHEG = '\u0f0b'
        // All 34 Tibetan root letters, used to enumerate the full headword list.
        private const val TIBETAN_LETTERS = "ཀཁགངཅཆཇཉཏཐདནཔཕབམཙཚཛཞཟའཡརལཤསཧཨ"
    }

    private fun plain(html: String): String {
        return Normalizer.normalize(html.replace(Regex("<[^>]+>"), " "), Normalizer.Form.NFC)
            .replace(Regex("\\s+"), " ").trim()
    }

    override fun lookupExact(word: String): DictionaryDb.Entry? {
        val compact = word.replace(TSHEG.toString(), "")
        val queries = linkedSetOf(word, compact)
        for (q in queries) {
            val articles = dict.readArticles(q) ?: continue
            if (articles.isEmpty()) continue
            val senses = articles.map { DictionaryDb.Sense(it.value, plain(it.value)) }
            return DictionaryDb.Entry(articles.first().key, senses)
        }
        // Last resort: resolve a separator-less form through the compact map.
        val resolved = compactToHeadword[compact]
        if (resolved != null) {
            val articles = dict.readArticles(resolved) ?: return null
            if (articles.isNotEmpty()) {
                val senses = articles.map { DictionaryDb.Sense(it.value, plain(it.value)) }
                return DictionaryDb.Entry(articles.first().key, senses)
            }
        }
        return null
    }

    override fun recallBySyllables(syllables: List<String>, limitPerSyllable: Int): Set<String> {
        val out = linkedSetOf<String>()
        for (s in syllables) {
            val entries = dict.getEntriesPredictive(s) ?: continue
            for (e in entries.take(limitPerSyllable)) out.add(e.key)
        }
        return out
    }

    override fun recallByPrefix(word: String, limit: Int): Set<String> {
        val compact = word.replace(TSHEG.toString(), "")
        val entries = dict.getEntriesPredictive(compact) ?: return emptySet()
        val out = linkedSetOf<String>()
        for (e in entries) {
            out.add(e.key)
            if (out.size >= limit) break
        }
        return out
    }

    /**
     * MDX indexes headwords only, not definitions, so true full-text Chinese
     * reverse lookup is not available on this backend. We approximate it by
     * scanning a bounded set of articles; for full reverse lookup import the .db.
     */
    override fun lookupChinese(text: String, limit: Int): List<DictionaryDb.Entry> {
        val out = mutableListOf<DictionaryDb.Entry>()
        for (letter in TIBETAN_LETTERS) {
            val entries = dict.getEntriesPredictive(letter.toString()) ?: continue
            for (e in entries) {
                val articles = dict.readArticles(e.key) ?: continue
                for (a in articles) {
                    if (plain(a.value).contains(text)) {
                        out.add(DictionaryDb.Entry(a.key, listOf(DictionaryDb.Sense(a.value, plain(a.value)))))
                        break
                    }
                }
                if (out.size >= limit) return out
            }
        }
        return out
    }

    override fun allHeadwords(): List<String> {
        val out = linkedSetOf<String>()
        for (letter in TIBETAN_LETTERS) {
            val entries = dict.getEntriesPredictive(letter.toString()) ?: continue
            for (e in entries) out.add(e.key)
        }
        return out.toList()
    }

    override fun close() {
        // mdict4j keeps no long-lived handles that require explicit release.
    }
}
