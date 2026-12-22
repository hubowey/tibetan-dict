package com.hubowey.tibetandict.data

import android.content.Context
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.match.SegmentationSettings
import com.hubowey.tibetandict.match.TibetanMatcher
import com.hubowey.tibetandict.match.TibetanSegmenter
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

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
        val segmentKinds: List<String> = emptyList(),
        /** Human-readable reason why no result could be produced. */
        val error: String? = null
    )

    /**
     * Wait for the cached dictionary without blocking the caller. The loader
     * uses a single background thread, so a queued import or index rebuild can
     * delay the callback; a timeout plus the cached source avoids a query that
     * hangs forever with a spinner on screen.
     */
    private suspend fun loadedSource(context: Context): DictionarySource? =
        try {
            withTimeout(12_000L) {
                suspendCancellableCoroutine { cont ->
                    DictionaryManager.ensureLoaded(context) { source, _ ->
                        if (cont.isActive) cont.resume(source)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            DictionaryManager.active()
        }

    suspend fun query(
        context: Context,
        raw: String,
        params: TibetanSegmenter.Params? = null
    ): Outcome = withContext(Dispatchers.IO) {
        val text = raw.trim()
        if (text.isEmpty()) return@withContext Outcome()
        val source = loadedSource(context)
            ?: return@withContext Outcome(error = context.getString(R.string.search_dict_unavailable))
        val p = params ?: SegmentationSettings.params(context)

        // Direction is inferred from the script: Chinese input reverses the
        // lookup, Tibetan input goes through the tiered tolerant matcher.
        if (isChineseInput(text)) {
            // Prefer the full-coverage shadow index: all headwords, bigram
            // granularity and bm25 ordering. Fall back to the backend's
            // built-in reverse lookup if the index has not been built yet.
            val indexed = try {
                ChineseIndex.lookup(context, text, 40, DictionaryManager.enabledIds(context))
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

        if (TibetanSegmenter.isLongSentence(text)) {
            // Syllable DAG + Viterbi instead of greedy character-level matching.
            val segs = try {
                TibetanSegmenter.segment(text, source, p)
            } catch (_: Throwable) {
                emptyList()
            }
            if (segs.isNotEmpty()) {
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
            // Segmentation failed (e.g. a backend without full enumeration):
            // fall through to tolerant single-word matching rather than
            // returning an empty screen.
        }
        Outcome(Direction.TIBETAN, wordHits(text, source))
    }

    /** Tiered match plus prefix/syllable candidate recall for a short input. */
    private fun wordHits(text: String, source: DictionarySource): List<Hit> {
        val matcher = TibetanMatcher(source)
        val hits = linkedMapOf<String, Hit>()
        try {
            val best = matcher.match(text)
            best.entry?.let { hits[it.headword] = Hit(it.headword, it.senses, best.tier) }
        } catch (_: Throwable) {
        }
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
        return hits.values.toList()
    }

    private fun isChineseInput(text: String): Boolean =
        text.none { it.code in 0x0F00..0x0FFF } && text.any { it.code in 0x4E00..0x9FFF }
}
