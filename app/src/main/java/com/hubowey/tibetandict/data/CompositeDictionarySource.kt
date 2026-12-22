package com.hubowey.tibetandict.data

/**
 * A [DictionarySource] that queries every enabled dictionary in priority order.
 * Keeping this behind the same interface means the matcher, segmenter, query
 * facade, text-selection entry and accessibility picker need no changes when
 * more than one dictionary is enabled.
 */
class CompositeDictionarySource(
    private val sources: List<DictionarySource>
) : DictionarySource {

    override val displayName: String =
        if (sources.isEmpty()) "No dictionary" else sources.joinToString(" + ") { it.displayName }

    override fun lookupExact(word: String): DictionaryDb.Entry? {
        for (s in sources) {
            val hit = try { s.lookupExact(word) } catch (_: Throwable) { null }
            if (hit != null && hit.senses.isNotEmpty()) return hit
        }
        return null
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

    override fun close() {
        for (s in sources) {
            try { s.close() } catch (_: Throwable) {}
        }
    }
}
