package com.hubowey.tibetandict.tap

import com.hubowey.tibetandict.data.DictionaryDb.Companion.TSHEG
import com.hubowey.tibetandict.data.DictionarySource
import com.hubowey.tibetandict.match.SegmentVocab
import com.hubowey.tibetandict.match.TibetanSegmenter
import java.text.Normalizer

/**
 * Maps a text caret offset to the dictionary word covering it. The same
 * syllable DAG used for sentence queries is applied to a small window around
 * the caret, so the popup shows a whole word instead of one syllable or a
 * half-syllable fragment.
 */
object CursorWordPicker {

    private const val WINDOW = 80

    private fun isTibetan(c: Char): Boolean = c.code in 0x0F00..0x0FFF

    private fun isHardBoundary(c: Char): Boolean {
        val k = c.code
        return Character.isWhitespace(c) ||
            k in 0x0F04..0x0F14 ||
            k in 0x0F3A..0x0F3D ||
            c in "，。！？；：、,.!?;:()[]{}\"“”‘’"
    }

    /**
     * @return the headword/candidate under [caret], or null when the caret is
     * not inside Tibetan text (punctuation, blank space, Latin text, ...).
     */
    fun pick(
        text: String,
        caret: Int,
        source: DictionarySource?,
        params: TibetanSegmenter.Params
    ): String? {
        val s = Normalizer.normalize(text, Normalizer.Form.NFC)
        if (s.isEmpty() || !s.any(::isTibetan)) return null
        val at = caret.coerceIn(0, s.length)
        var start = (at - WINDOW).coerceAtLeast(0)
        var end = (at + WINDOW).coerceAtMost(s.length)
        // Grow both ends to the nearest hard boundary so a clause is never
        // cut in the middle of a word.
        while (start > 0 && !isHardBoundary(s[start - 1])) start--
        while (end < s.length && !isHardBoundary(s[end])) end++
        val local = s.substring(start, end)
        val localCaret = at - start

        // The caller is the accessibility service, which runs this on the main
        // thread. Building the vocabulary means enumerating ~78k headwords, so
        // only segment when it is already cached; otherwise fall back to the
        // syllable join below and let the background warm-up finish.
        val vocabularyReady = source != null && SegmentVocab.cached(source) != null
        val segments = if (source == null || !vocabularyReady) {
            emptyList()
        } else {
            try {
                TibetanSegmenter.segment(local, source, params)
            } catch (_: Throwable) {
                emptyList()
            }
        }
        if (segments.isNotEmpty()) {
            var from = 0
            for (seg in segments) {
                val idx = local.indexOf(seg.text, from)
                if (idx < 0) continue
                val stop = idx + seg.text.length
                from = stop
                // Include the trailing tsheg: a caret resting on the syllable
                // separator still belongs to the word before it.
                if (localCaret in idx..stop) {
                    if (seg.kind == TibetanSegmenter.Kind.PARTICLE) {
                        return seg.text.takeIf { it.isNotBlank() }
                    }
                    return seg.lookupForm.takeIf { it.isNotBlank() } ?: seg.text
                }
            }
        }
        return syllableFallback(local, localCaret, params.maxSyllables)
    }

    /** Used before the dictionary is loaded: join the nearest syllables. */
    private fun syllableFallback(local: String, caret: Int, maxSyllables: Int): String? {
        val parts = local.split(TSHEG)
        var pos = 0
        var index = -1
        for ((i, part) in parts.withIndex()) {
            if (caret in pos until pos + part.length + 1) {
                index = i
                break
            }
            pos += part.length + 1
        }
        if (index < 0 || parts[index].isEmpty()) return null
        val first = (index - 1).coerceAtLeast(0)
        val last = (first + maxSyllables - 1).coerceAtMost(parts.size - 1)
        val word = parts.subList(first, last + 1)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.any(::isTibetan) }
            .joinToString(TSHEG.toString())
        return word.takeIf { it.isNotEmpty() }
    }
}
