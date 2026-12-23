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
        val snippet: String? = null,
        /** Id of the dictionary that owns this hit, for loading full senses on demand. */
        val dictionaryId: String? = null
    )

    /**
     * Load the full senses of one reverse hit on the caller's background thread.
     * The reverse index already has the matched gloss unit for the result card;
     * only opening a hit needs the full article from its owning dictionary.
     */
    suspend fun fullSenses(context: Context, hit: Hit): List<DictionaryDb.Sense> =
        withContext(Dispatchers.IO) {
            val composite = DictionaryManager.active() as? CompositeDictionarySource
            val children = composite?.children()
            val ids = composite?.ids()
            val index = if (children != null && ids != null && hit.dictionaryId != null) {
                ids.indexOf(hit.dictionaryId).takeIf { it in children.indices }
            } else {
                null
            }
            val source = if (index != null) children!![index] else DictionaryManager.active()
            try {
                source?.lookupExact(hit.headword)?.senses.orEmpty()
            } catch (_: Throwable) {
                emptyList()
            }
        }

    data class Outcome(
        val direction: Direction = Direction.NONE,
        val hits: List<Hit> = emptyList(),
        val segments: List<Pair<String, Hit?>> = emptyList(),
        /** Kind name (WORD / PARTICLE / OOV) for each segment, same order. */
        val segmentKinds: List<String> = emptyList(),
        /** Human-readable reason why no result could be produced. */
        val error: String? = null,
        /** Non-blocking remark shown above results that are known to be partial. */
        val notice: String? = null
    )

    /**
     * Wait for the cached dictionary without blocking the caller. The loader
     * uses a single background thread, so a queued import or index rebuild can
     * delay the callback; a timeout plus the cached source avoids a query that
     * hangs forever with a spinner on screen.
     */
    private suspend fun loadedSource(context: Context): DictionarySource? =
        try {
            // 30s: the first load parses the whole MDX index on a phone. When
            // this timed out the query was answered with "dictionary
            // unavailable", which the user experiences as "no entry is ever
            // found" rather than as a loading problem.
            withTimeout(30_000L) {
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
            val (hits, building) = reverseHits(context, text, source, 40)
            return@withContext Outcome(
                Direction.CHINESE,
                hits,
                // Only an empty screen gets the full "building" message; a list
                // that is merely partial gets a one-line notice above it.
                error = if (hits.isEmpty() && building) {
                    context.getString(R.string.search_index_building)
                } else {
                    null
                },
                notice = if (hits.isNotEmpty() && building) {
                    context.getString(R.string.search_index_partial)
                } else {
                    null
                }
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
        val normalized = matcher.normalize(text)
        try {
            val best = matcher.match(text)
            best.entry?.let { hits[it.headword] = Hit(it.headword, it.senses, best.tier) }
        } catch (_: Throwable) {
        }
        if (normalized.isEmpty()) return hits.values.toList()
        val candidates = linkedSetOf<String>()
        try { candidates.addAll(source.recallByPrefix(text, 12)) } catch (_: Throwable) {}
        try {
            candidates.addAll(source.recallBySyllables(matcher.syllables(text), 12))
        } catch (_: Throwable) {}
        val rankedCandidates = candidates.mapNotNull { candidate ->
            var score = matcher.similarity(normalized, candidate)
            if (candidate.startsWith(normalized)) score = maxOf(score, 0.75)
            if (score >= 0.5) candidate to score else null
        }.sortedWith(
            compareByDescending<Pair<String, Double>> { it.second }
                .thenBy { it.first.length }
                .thenBy { it.first }
        )
        for ((candidate, _) in rankedCandidates) {
            if (hits.size >= 9) break
            if (hits.containsKey(candidate)) continue
            val entry = try { source.lookupExact(candidate) } catch (_: Throwable) { null }
                ?: continue
            hits[entry.headword] = Hit(entry.headword, entry.senses, "candidate")
        }
        return hits.values.toList()
    }

    /**
     * @return the hits plus whether a shadow index was missing and is now being
     * built; the caller turns that into a "still indexing" message instead of
     * showing the unranked fallback results as if they were answers.
     */
    private fun reverseHits(
        context: Context,
        text: String,
        source: DictionarySource,
        limit: Int
    ): Pair<List<Hit>, Boolean> {
        val composite = source as? CompositeDictionarySource
        val children = composite?.children()
        // Pair every child with the id it was built from. Reading the enabled
        // list again here used to misalign id and child whenever the order of
        // the two lists differed, so a hit could be looked up in another
        // dictionary's source.
        val ids = composite?.ids()
        if (children == null || ids == null || ids.size != children.size) {
            return try {
                source.lookupChinese(text, limit).map { Hit(it.headword, it.senses, "reverse") } to false
            } catch (_: Throwable) {
                emptyList<Hit>() to false
            }
        }

        var building = false
        val indexedIds = ArrayList<String>()
        val fallback = ArrayList<List<Hit>>()
        ids.forEachIndexed { index, dictionaryId ->
            // Touching ChineseIndex runs its class initialiser, and a failure
            // there used to escape as ExceptionInInitializerError straight to
            // the caller - which is what closed the search screen while the
            // user was still typing. Degrade to the plain per-dictionary
            // lookup instead of crashing.
            val hasIndex = runCatching { ChineseIndex.hasUsableIndex(context, dictionaryId) }
                .getOrDefault(false)
            if (hasIndex) {
                indexedIds.add(dictionaryId)
            } else {
                // No finished shadow index for this dictionary. Returning
                // nothing until the build ends is what left the screen on
                // "building index" for minutes; the ranked scan below is a
                // usable answer, marked as partial. The build keeps going in
                // the background, resuming from its last committed sense.
                if (runCatching { ChineseIndex.needsRebuild(context, dictionaryId) }
                        .getOrDefault(false)
                ) {
                    DictionaryManager.requestIndexRebuild(context)
                    building = true
                }
                fallback.add(try {
                    children[index].lookupChinese(text, limit)
                        .map { Hit(it.headword, it.senses, "reverse") }
                } catch (_: Throwable) {
                    emptyList()
                })
            }
        }

        // One global FTS5 recall + hit-ratio ranking across every indexed
        // dictionary. The matched gloss unit is already the result snippet, so
        // rendering it directly avoids up to `limit` random MDX article reads
        // per keystroke; the full senses are loaded only when a hit is opened.
        val indexed = if (indexedIds.isEmpty()) emptyList() else try {
            // Preserve dictionary priority: ids is in enabled order, so pass
            // them in that order for the tie-break inside ChineseIndex.lookup.
            val ordered = ids.filter { it in indexedIds.toSet() }
            ChineseIndex.lookup(context, text, limit, ordered).map { indexed ->
                Hit(
                    indexed.headword,
                    listOf(DictionaryDb.Sense(indexed.snippet, indexed.snippet)),
                    "reverse",
                    indexed.snippet,
                    dictionaryId = ordered.getOrNull(indexed.dictIndex)
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
        return mergeReverseHits(listOf(indexed) + fallback, limit) to building
    }

    private fun isChineseInput(text: String): Boolean =
        text.none { it.code in 0x0F00..0x0FFF } && text.any { it.code in 0x4E00..0x9FFF }
}

internal fun mergeReverseHits(
    perDictionary: List<List<DictionaryQuery.Hit>>,
    limit: Int
): List<DictionaryQuery.Hit> {
    if (limit <= 0) return emptyList()
    val merged = linkedMapOf<String, DictionaryQuery.Hit>()
    val positions = IntArray(perDictionary.size)
    while (true) {
        var added = false
        for (index in perDictionary.indices) {
            val hits = perDictionary[index]
            while (positions[index] < hits.size) {
                val hit = hits[positions[index]++]
                if (merged.containsKey(hit.headword)) continue
                merged[hit.headword] = hit
                added = true
                break
            }
            if (merged.size >= limit) return merged.values.toList()
        }
        if (!added) break
    }
    return merged.values.toList()
}
