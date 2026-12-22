package com.hubowey.tibetandict.data

/**
 * A [DictionarySource] that queries every enabled dictionary in priority order.
 * Keeping this behind the same interface means the matcher, segmenter, query
 * facade, text-selection entry and accessibility picker need no changes when
 * more than one dictionary is enabled.
 */
class CompositeDictionarySource(
    private val sources: List<DictionarySource>,
    private val dictionaryIds: List<String> = emptyList()
) : DictionarySource {

    override val displayName: String =
        if (sources.isEmpty()) "No dictionary" else sources.joinToString(" + ") { it.displayName }

    override fun lookupExact(word: String): DictionaryDb.Entry? {
        // With several dictionaries enabled the user expects the union of the
        // definitions, not whichever source happens to come first. Identical
        // glosses are collapsed so the same definition is not shown twice.
        var headword: String? = null
        val senses = mutableListOf<DictionaryDb.Sense>()
        val seen = HashSet<String>()
        for (s in sources) {
            val hit = try { s.lookupExact(word) } catch (_: Throwable) { null }
            if (hit == null || hit.senses.isEmpty()) continue
            if (headword == null) headword = hit.headword
            for (sense in hit.senses) {
                val key = sense.plain.trim()
                if (seen.add(key)) senses.add(sense)
            }
        }
        val hw = headword ?: return null
        return DictionaryDb.Entry(hw, senses)
    }

    override fun recallBySyllables(syllables: List<String>, limitPerSyllable: Int): Set<String> {
        val out = linkedSetOf<String>()
        for (s in sources) {
            try { out.addAll(s.recallBySyllables(syllables, limitPerSyllable)) } catch (_: Throwable) {}
        }
        return out
    }

    override fun recallByPrefix(word: String, limit: Int): Set<String> {
        val out = linkedSetOf<String>()
        for (s in sources) {
            if (out.size >= limit) break
            try {
                // Each source only gets the remaining budget, otherwise N
                // dictionaries would return N * limit candidates.
                for (candidate in s.recallByPrefix(word, limit - out.size)) {
                    out.add(candidate)
                    if (out.size >= limit) break
                }
            } catch (_: Throwable) {}
        }
        return out
    }

    override fun lookupChinese(text: String, limit: Int): List<DictionaryDb.Entry> {
        val out = mutableListOf<DictionaryDb.Entry>()
        val seen = HashSet<String>()
        for (s in sources) {
            if (out.size >= limit) break
            val rows = try {
                s.lookupChinese(text, limit - out.size)
            } catch (_: Throwable) {
                emptyList()
            }
            for (e in rows) {
                if (seen.add(e.headword)) out.add(e)
                if (out.size >= limit) break
            }
        }
        return out
    }

    override fun allHeadwords(): List<String> {
        val out = LinkedHashSet<String>()
        for (s in sources) {
            try { out.addAll(s.allHeadwords()) } catch (_: Throwable) {}
        }
        return out.toList()
    }

    /** The sources owned by this composite; used to build per-dictionary indexes. */
    fun children(): List<DictionarySource> = sources

    /**
     * Ids parallel to [children]. Callers must pair by position with this list
     * rather than with a freshly read installed-dictionary list: only this list
     * is guaranteed to follow the same order as [children].
     */
    fun ids(): List<String> = dictionaryIds

    override fun close() {
        for (s in sources) {
            try { s.close() } catch (_: Throwable) {}
        }
    }
}
