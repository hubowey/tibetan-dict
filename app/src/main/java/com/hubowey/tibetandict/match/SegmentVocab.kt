package com.hubowey.tibetandict.match

import com.hubowey.tibetandict.data.DictionaryDb.Companion.TSHEG
import com.hubowey.tibetandict.data.DictionarySource

/**
 * Cached segmentation vocabulary. Building the headword set and the syllable
 * unigram counts used to require a full table scan on every sentence query;
 * the source is a singleton in DictionaryManager, so caching by identity is
 * enough and a new import automatically invalidates the cache.
 */
object SegmentVocab {

    data class Vocab(
        val words: Set<String>,
        val syllableFreq: Map<String, Int>,
        val automaton: SyllableAutomaton
    ) {
        /** Frequent syllables are likelier to be real words, so penalize less. */
        fun oovPenalty(syllable: String): Double {
            val f = syllableFreq[syllable] ?: 0
            return when {
                f >= 20 -> -1.1
                f >= 3 -> -1.4
                else -> -1.9
            }
        }
    }

    @Volatile
    private var cachedFor: DictionarySource? = null
    @Volatile
    private var cached: Vocab? = null

    /** The cached vocabulary for [source], or null when it was never built. */
    fun cached(source: DictionarySource): Vocab? {
        val existing = cached
        return if (existing != null && cachedFor === source) existing else null
    }

    @Synchronized
    fun get(source: DictionarySource): Vocab {
        val existing = cached
        if (existing != null && cachedFor === source) return existing
        val words = try {
            source.allHeadwords()
        } catch (_: Throwable) {
            emptyList()
        }
        val set = HashSet<String>(words.size * 2)
        val freq = HashMap<String, Int>()
        for (word in words) {
            set.add(word)
            for (s in word.split(TSHEG)) {
                if (s.isNotEmpty()) freq[s] = (freq[s] ?: 0) + 1
            }
        }
        val built = Vocab(set, freq, SyllableAutomaton(set))
        cached = built
        cachedFor = source
        return built
    }
}
