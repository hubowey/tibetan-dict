package com.hubowey.tibetandict.data

import io.github.eb4j.mdict.MDictDictionary
import com.hubowey.tibetandict.data.DictionaryDb.Entry
import java.text.Normalizer

/**
 * Dictionary backend backed directly by an MDX file via a local, Android-safe
 * fork of mdict4j. No XML/StAX dependency: the header is parsed with plain
 * string handling, so loading works on stock Android.
 *
 * Full-index enumerations (compact map, all headwords) are expensive, so they
 * are computed lazily once and cached. Callers must run the first lookup off
 * the main thread; [warmUp] is provided for that purpose.
 */
class MdxDictionary(private val path: String) : DictionarySource {

    override val displayName: String = "MDX (.mdx)"

    private val dict: MDictDictionary = MDictDictionary.loadDictionary(path)

    @Volatile
    private var compactToHeadword: Map<String, String>? = null

    @Volatile
    private var headwordCache: List<String>? = null

    private val initLock = Any()

    // Reverse lookup strips HTML from the same articles on every query; the
    // page sources never change after import, so keep the recent conversions.
    private val plainCache = object : LinkedHashMap<String, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > PLAIN_CACHE_ENTRIES
    }

    companion object {
        const val TSHEG = '\u0f0b'
        // All 34 Tibetan root letters, used to enumerate the full headword list.
        private const val TIBETAN_LETTERS = "ཀཁགངཅཆཇཉཏཐདནཔཕབམཙཚཛཞཟའཡརལཤསཧཨ"
        // Bound Chinese reverse lookup: MDX has no definition index, so scanning
        // is inherently linear. The 2000-entry cap that used to live here walked
        // less than 3% of the headwords, so almost every Chinese query came back
        // empty. Scan further, but keep a wall-clock budget so the UI stays
        // responsive; once the shadow index in ChineseIndex is ready the query
        // path never reaches this fallback at all.
        private const val REVERSE_SCAN_LIMIT = 12_000
        private const val REVERSE_SCAN_BUDGET_MS = 2_500L
        private const val PLAIN_CACHE_ENTRIES = 4_096
        // Many MDX dictionaries embed a stylesheet in every article; dropping
        // only the tags leaves texts like "p{margin:0}" in the plain definition.
        private val STYLE_BLOCK = Regex("(?is)<(style|script|head)\\b[^>]*>.*?</\\1>")
        private val HTML_COMMENT = Regex("(?s)<!--.*?-->")
        private val HTML_TAG = Regex("<[^>]+>")
        private val WHITESPACE = Regex("\\s+")
    }

    /** Enumerate all headwords once (thread-safe) and cache the result. */
    private fun allHeadwordsCached(): List<String> {
        val cachedHeadwords = headwordCache
        if (cachedHeadwords != null) return cachedHeadwords
        return synchronized(initLock) {
            headwordCache ?: run {
                val out = LinkedHashSet<String>()
                for (letter in TIBETAN_LETTERS) {
                    val entries = dict.getEntriesPredictive(letter.toString()) ?: continue
                    for (e in entries) out.add(e.key)
                }
                val list = out.toList()
                headwordCache = list
                list
            }
        }
    }

    /** Build the compact -> original map once (thread-safe). */
    private fun compactMap(): Map<String, String> {
        val cachedMap = compactToHeadword
        if (cachedMap != null) return cachedMap
        return synchronized(initLock) {
            compactToHeadword ?: run {
                val map = HashMap<String, String>()
                for (hw in allHeadwordsCached()) {
                    map.putIfAbsent(hw.replace(TSHEG.toString(), ""), hw)
                }
                compactToHeadword = map
                map
            }
        }
    }

    /**
     * Pre-compute the expensive indexes. Intended to be called from a
     * background thread right after construction.
     */
    fun warmUp() {
        compactMap()
    }

    private fun plain(html: String): String {
        synchronized(plainCache) { plainCache[html] }?.let { return it }
        val stripped = HTML_TAG.replace(STYLE_BLOCK.replace(HTML_COMMENT.replace(html, " "), " "), " ")
        val decoded = stripped
            .replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'")
        val text = Normalizer.normalize(WHITESPACE.replace(decoded, " "), Normalizer.Form.NFC).trim()
        synchronized(plainCache) { plainCache[html] = text }
        return text
    }

    private fun entryOf(word: String): Entry? {
        val articles = dict.readArticles(word) ?: return null
        if (articles.isEmpty()) return null
        val senses = articles.map { DictionaryDb.Sense(it.value, plain(it.value)) }
        return DictionaryDb.Entry(articles.first().key, senses)
    }

    override fun lookupExact(word: String): Entry? {
        val compact = word.replace(TSHEG.toString(), "")
        // mdict4j indexes headwords verbatim; try the exact form, then the
        // compact form, then resolve the compact form through the cached map.
        val exact = entryOf(word)
        if (exact != null) return exact
        val compactHit = entryOf(compact)
        if (compactHit != null) return compactHit
        // Never build the compact map on the query path: it enumerates every
        // headword (~78k) and was previously triggered by the first miss, so a
        // single "no such word" lookup took seconds and looked like a hang.
        // It is only consulted once warmUp() has finished in the background.
        val resolved = compactToHeadword?.get(compact)
        if (resolved != null) return entryOf(resolved)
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
        val out = linkedSetOf<String>()
        // mdict4j indexes headwords verbatim, tsheg included. Only probing the
        // tsheg-free form (the previous behaviour) meant every input that
        // spanned more than one syllable -- i.e. almost every real query --
        // searched for a key that cannot exist in the index and returned
        // nothing, so the suggestion list stayed empty.
        val compact = word.replace(TSHEG.toString(), "")
        val probes = linkedSetOf(word, compact, word + TSHEG)
        for (probe in probes) {
            if (probe.isEmpty() || out.size >= limit) continue
            val entries = try {
                dict.getEntriesPredictive(probe)
            } catch (_: Throwable) {
                null
            } ?: continue
            for (e in entries) {
                out.add(e.key)
                if (out.size >= limit) break
            }
        }
        return out
    }

    /** A scan hit together with the keys used to rank it. */
    private class ScanHit(
        val at: Int,
        val headwordLength: Int,
        val plainLength: Int,
        val entry: DictionaryDb.Entry
    )

    /**
     * MDX indexes headwords only, not definitions, so true full-text Chinese
     * reverse lookup is unavailable on this backend. We scan a bounded number
     * of articles as an approximation; the shadow index in [ChineseIndex] is
     * what actually answers Chinese queries once it is built.
     *
     * The hits are ranked before they are returned. Returning them in dictionary
     * order was the visible bug: the same query answered with whatever headword
     * happened to sit near the start of the file.
     */
    override fun lookupChinese(text: String, limit: Int): List<DictionaryDb.Entry> {
        if (text.isEmpty()) return emptyList()
        val found = ArrayList<ScanHit>()
        val deadline = System.currentTimeMillis() + REVERSE_SCAN_BUDGET_MS
        val wanted = limit * 8
        var scanned = 0
        for (hw in allHeadwordsCached()) {
            if (scanned >= REVERSE_SCAN_LIMIT || found.size >= wanted) break
            if (System.currentTimeMillis() > deadline) break
            scanned++
            val articles = dict.readArticles(hw) ?: continue
            for (a in articles) {
                val p = plain(a.value)
                val at = p.indexOf(text)
                if (at >= 0) {
                    found.add(
                        ScanHit(
                            at,
                            hw.length,
                            p.length,
                            DictionaryDb.Entry(a.key, listOf(DictionaryDb.Sense(a.value, p)))
                        )
                    )
                    break
                }
            }
        }
        return found
            .sortedWith(compareBy({ it.at }, { it.plainLength }, { it.headwordLength }))
            .take(limit)
            .map { it.entry }
    }

    override fun allHeadwords(): List<String> = allHeadwordsCached()

    override fun close() {
        // The backend holds a RandomAccessFile on the imported .mdx; release it
        // before a new dictionary replaces the file on disk.
        try {
            dict.close()
        } catch (_: Throwable) {
        }
        compactToHeadword = null
        headwordCache = null
    }
}
