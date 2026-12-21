package com.hubowey.tibetandict.data

import android.content.Context
import com.hubowey.tibetandict.match.TibetanMatcher
import com.hubowey.tibetandict.match.TibetanSegmenter
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Query facade for the in-app search box. It reuses [TibetanMatcher] and the
 * active [DictionarySource], so MDX, the converted .db and a user glossary all
 * behave identically. All work runs off the main thread.
 */
object DictionaryQuery {

    enum class Direction { TIBETAN, CHINESE, NONE }

    data class Hit(
        val headword: String,
        val senses: List<DictionaryDb.Sense>,
        val tier: String,
        val snippet: String? = null
    )

    data class Outcome(
        val direction: Direction = Direction.NONE,
        val hits: List<Hit> = emptyList(),
        val segments: List<Pair<String, Hit?>> = emptyList(),
        /** Kind name (WORD / PARTICLE / OOV) for each segment, same order. */
        val segmentKinds: List<String> = emptyList()
    )

    /** Wait for the cached dictionary without blocking the caller. */
    private suspend fun loadedSource(context: Context): DictionarySource? =
        suspendCancellableCoroutine { cont ->
            DictionaryManager.ensureLoaded(context) { source, _ ->
                if (cont.isActive) cont.resume(source)
            }
        }

    suspend fun query(
        context: Context,
        raw: String,
        granularity: TibetanSegmenter.Granularity = TibetanSegmenter.Granularity.PRECISE
    ): Outcome = withContext(Dispatchers.IO) {
        val text = raw.trim()
        if (text.isEmpty()) return@withContext Outcome()
        val source = loadedSource(context) ?: return@withContext Outcome()
        val matcher = TibetanMatcher(source)

        // Direction is inferred from the script: Chinese input reverses the
        // lookup, Tibetan input goes through the tiered tolerant matcher.
        if (isChineseInput(text)) {
            // Prefer the full-coverage shadow index: all headwords, bigram
            // granularity and bm25 ordering. Fall back to the backend's
            // built-in reverse lookup if the index has not been built yet.
            val indexed = try {
                ChineseIndex.lookup(context, text, 40)
            } catch (_: Throwable) {
                emptyList()
            }
            if (indexed.isNotEmpty()) {
                val hits = indexed.map { idx ->
                    val entry = try { source.lookupExact(idx.headword) } catch (_: Throwable) { null }
                    val senses = entry?.senses?.takeIf { it.isNotEmpty() }
                        ?: listOf(DictionaryDb.Sense(idx.snippet, idx.snippet))
                    Hit(idx.headword, senses, "reverse", idx.snippet)
                }
                return@withContext Outcome(Direction.CHINESE, hits)
            }
            val entries = try { source.lookupChinese(text, 40) } catch (_: Throwable) { emptyList() }
            return@withContext Outcome(
                Direction.CHINESE,
                entries.map { Hit(it.headword, it.senses, "reverse") }
            )
        }

        if (isLongSentence(text)) {
            // Syllable DAG + Viterbi instead of greedy character-level matching.
            val segs = try {
                TibetanSegmenter.segment(text, source, granularity)
            } catch (_: Throwable) {
                emptyList()
            }
            val segments = segs.map { seg ->
                val entry = try {
                    source.lookupExact(seg.lookupForm)
                } catch (_: Throwable) {
                    null
                }
                seg.text to entry?.let { Hit(it.headword, it.senses, "segment") }
            }
            return@withContext Outcome(
                Direction.TIBETAN,
                segments = segments,
                segmentKinds = segs.map { it.kind.name }
            )
        }

        val hits = linkedMapOf<String, Hit>()
        try {
            val best = matcher.match(text)
            best.entry?.let { hits[it.headword] = Hit(it.headword, it.senses, best.tier) }
        } catch (_: Throwable) {
        }
        // Candidate recall makes the search box useful even for partial or
        // slightly wrong Tibetan input, matching the "guess similar words" goal.
        val candidates = linkedSetOf<String>()
        try { candidates.addAll(source.recallByPrefix(text, 12)) } catch (_: Throwable) {}
        try {
            candidates.addAll(source.recallBySyllables(matcher.syllables(text), 12))
        } catch (_: Throwable) {}
        for (candidate in candidates) {
            if (hits.size >= 9) break
            if (hits.containsKey(candidate)) continue
            val entry = try { source.lookupExact(candidate) } catch (_: Throwable) { null }
                ?: continue
            hits[entry.headword] = Hit(entry.headword, entry.senses, "candidate")
        }
        Outcome(Direction.TIBETAN, hits.values.toList())
    }

    private fun isChineseInput(text: String): Boolean =
        text.none { it.code in 0x0F00..0x0FFF } && text.any { it.code in 0x4E00..0x9FFF }

    /** ~6 syllables, or any Tibetan clause terminator. */
    private fun isLongSentence(text: String): Boolean =
        text.count { it == '\u0f0b' } >= 5 || text.any { it.code in 0x0F0D..0x0F14 }
}
