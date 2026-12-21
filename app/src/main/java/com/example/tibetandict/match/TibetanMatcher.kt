package com.example.tibetandict.match

import com.example.tibetandict.data.DictionaryDb
import com.example.tibetandict.data.DictionarySource
import com.example.tibetandict.data.DictionaryDb.Companion.TSHEG
import java.text.Normalizer

/**
 * Tiered, tolerant matching for Tibetan text. No ML models, no network.
 * Strategy: exact -> stem -> prefix/syllable recall -> syllable edit distance.
 */
class TibetanMatcher(private val db: DictionarySource) {

    data class Result(
        val entry: DictionaryDb.Entry?,
        val tier: String,       // A exact / B stem / C prefix / D fuzzy / Chinese
        val confidence: Double,
        val guessHeadword: String? = null
    )

    // Common Tibetan case particles stripped to reach a dictionary stem.
    private val particles = listOf(
        "གྱི་", "ཀྱི་", "འི་", "ཡི་", "ལ་", "ནས་", "དུ་", "ཏུ་",
        "པའི་", "བའི་", "པ་", "བ་", "འོ་", "ང་"
    )

    /** NFC-normalize and trim Tibetan punctuation. */
    fun normalize(raw: String): String {
        return Normalizer.normalize(raw, Normalizer.Form.NFC)
            .trim().trim('།', TSHEG, ' ', '\n', '\r')
    }

    fun syllables(word: String): List<String> =
        word.split(TSHEG).filter { it.isNotEmpty() }

    /** Strip a trailing case particle to obtain a lookup stem. */
    fun stem(word: String): String {
        for (p in particles) if (word.endsWith(p) && word.length > p.length) {
            return word.removeSuffix(p)
        }
        return word
    }

    /** Levenshtein distance over syllable tokens. */
    private fun syllableDistance(a: List<String>, b: List<String>): Int {
        var prev = IntArray(b.size + 1) { it }
        for (i in a.indices) {
            val cur = IntArray(b.size + 1)
            cur[0] = i + 1
            for (j in b.indices) {
                cur[j + 1] = minOf(
                    prev[j + 1] + 1, cur[j] + 1, prev[j] + if (a[i] == b[j]) 0 else 1
                )
            }
            prev = cur
        }
        return prev[b.size]
    }

    /** Similarity in 0..1 at the syllable level. */
    fun similarity(a: String, b: String): Double {
        val x = syllables(a)
        val y = syllables(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return 1.0 - syllableDistance(x, y).toDouble() / maxOf(x.size, y.size)
    }

    /** Full tiered match for a single word / short phrase. */
    fun match(input: String): Result {
        val w = normalize(input)
        if (w.isEmpty()) return Result(null, "empty", 0.0)

        // A: exact
        db.lookupExact(w)?.let { return Result(it, "A", 1.0) }

        // Chinese input -> reverse lookup
        if (isChinese(w)) {
            val hits = db.lookupChinese(w)
            if (hits.isNotEmpty()) return Result(hits.first(), "Chinese", 0.7, hits.first().headword)
        }

        // B: stem
        val s = stem(w)
        if (s != w) {
            db.lookupExact(s)?.let { return Result(it, "B", 0.85, it.headword) }
        }

        // C + D: recall candidates then rerank by syllable similarity.
        val candidates = linkedSetOf<String>()
        candidates.addAll(db.recallByPrefix(w))
        candidates.addAll(db.recallBySyllables(syllables(w)))
        candidates.remove(w)

        var best: String? = null
        var bestScore = 0.0
        for (c in candidates) {
            var score = similarity(w, c)
            // A complete word starting with the partial input is a strong hint.
            if (c.startsWith(w)) score = maxOf(score, 0.75)
            // Prefer shorter completions when scores tie (avoid long compounds).
            if (score > bestScore || (score == bestScore && best != null && c.length < best.length)) {
                bestScore = score
                best = c
            }
        }
        if (best != null && bestScore >= 0.5) {
            val entry = db.lookupExact(best)
            val tier = if (w.length < best!!.length) "C" else "D"
            return Result(entry, tier, bestScore, best)
        }
        return Result(null, "none", 0.0)
    }

    /**
     * Segment a long sentence and match each token by maximum matching
     * against the dictionary headword set. Returns headword -> result pairs.
     */
    fun matchSentence(sentence: String): List<Pair<String, Result>> {
        val clean = Normalizer.normalize(sentence, Normalizer.Form.NFC)
        val sentences = clean.split('།').filter { it.isNotBlank() }
        val vocab = lazy { db.allHeadwords().toHashSet() }
        val out = mutableListOf<Pair<String, Result>>()
        for (part in sentences) {
            var i = 0
            val chars = part.trim().toCharArray()
            while (i < chars.size) {
                if (chars[i].isWhitespace()) { i++; continue }
                // Maximum forward matching: try the longest headword first.
                var matched: String? = null
                var end = i
                for (j in (chars.size - 1) downTo i + 1) {
                    val candidate = String(chars, i, j - i)
                    if (candidate in vocab.value) { matched = candidate; end = j; break }
                }
                val token = matched ?: run {
                    // Fall back to one syllable (tsheg-delimited).
                    var e = i
                    while (e < chars.size && chars[e] != TSHEG) e++
                    if (e < chars.size) e++ // include the tsheg
                    String(chars, i, e - i)
                }
                if (token.isNotBlank()) out.add(token to match(token))
                i = maxOf(end, i + 1)
            }
        }
        return out
    }

    private fun isChinese(s: String): Boolean = s.any { it.code in 0x4E00..0x9FFF }
}
