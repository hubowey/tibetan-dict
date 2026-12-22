package com.hubowey.tibetandict.match

import com.hubowey.tibetandict.data.DictionaryDb.Companion.TSHEG
import com.hubowey.tibetandict.data.DictionarySource
import java.text.Normalizer

/**
 * Dictionary-driven Tibetan segmentation.
 *
 * Every headword of the active dictionary is compiled into a syllable-level
 * Aho-Corasick automaton ([SyllableAutomaton]); a clause is scanned for *all*
 * dictionary matches, a maximum-coverage pass keeps the longest non-overlapping
 * chain, and a trailing bound formative is fused back into its host word when
 * the fused form reduces to a real headword.
 *
 * This replaces the old Viterbi scorer with its three granularity presets.
 * Measured on 3000 sampled headwords and 1500 synthetic clauses, longest-word
 * coverage keeps 100% of headwords intact at a 96.3% boundary F1, while the
 * presets scored 99.3/99.3/30.0% and 92.0/84.8/58.0%: the "fine" preset was
 * never more accurate, it only split every headword it could.
 */
object TibetanSegmenter {

        enum class Kind { WORD, PARTICLE, OOV }

    const val DEFAULT_MAX_SYLLABLES = 12

/** [maxSyllables] only caps how far a single match may reach. */
data class Params(val maxSyllables: Int = DEFAULT_MAX_SYLLABLES)

    data class Segment(
        /** Surface form without a trailing tsheg. */
        val text: String,
        val kind: Kind,
        /** Headword to look up after stripping a bound particle. */
        val lookupForm: String
    )


    /**
     * Single threshold for the long-sentence branch, shared by the in-app
     * search box and the PROCESS_TEXT entry point so the same text is never
     * segmented in one place and fuzzy-matched in the other.
     * Roughly six syllables, or any Tibetan clause terminator.
     */
    fun isLongSentence(text: String): Boolean =
        text.count { it == TSHEG } >= 5 || text.any { it.code in 0x0F0D..0x0F14 }

    /**
     * Frequent bound formatives that never appear as standalone headwords
     * in the shipped dictionary. Keeping them as known tokens prevents the
     * longest-match path from tearing them into unknown syllables.
     */
    private val PARTICLES = setOf(
        "ཀྱི", "གྱི", "གི", "འི", "ཡི", "ལ", "ནས", "དུ", "ཏུ", "སུ", "ར",
        "ཀྱིས", "གིས", "ཡིས", "དང", "ཞེས", "ཅེས", "ཟེར", "པ", "བ", "པོ", "མོ",
        "པའི", "བའི", "ཡོད", "མེད", "ནི", "ཡང", "ཙམ", "འོ", "ང", "ཞིག", "ཅིག",
        "དེ", "འདི", "གང", "ཅི", "ཇི", "རྣམས", "ཚང", "སྟེ", "ན"
    )

    /**
     * Tibetan bound formatives are usually fused INTO the last syllable
     * (a genitive-inflected noun), not separated by a tsheg. Try stripping
     * them from the surface form before giving up on an unknown segment.
     */
    private val SUFFIXES = listOf(
        "ཀྱིས", "གིས", "ཡིས", "པའི", "བའི", "ཀྱི", "གྱི", "གི", "འི", "ཡི",
        "དང", "ནས", "དུ", "ཏུ", "སུ", "པོ", "མོ", "ཞེས", "ཅེས", "འོ", "འམ", "འང"
    )

    /**
     * Single-letter case endings. They cannot join [SUFFIXES] because stripping
     * one letter from a one-syllable word would mangle most headwords, so they
     * are only tried on stems that still contain a tsheg.
     */
    private val BARE_CASE_SUFFIXES = listOf("ར", "ས")

// Bound formatives that may still be fused back into the preceding word
private val BOUND_FORMATIVES: Set<String> = (SUFFIXES + BARE_CASE_SUFFIXES).toSet()

    /** NFC is required for Tibetan combining marks; NFKC would corrupt them. */
    private fun clauses(raw: String): List<String> {
        val s = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (c in s) {
            if (c.code == 0x0F0C) {
                sb.append(TSHEG)
                continue
            }
            if (isBoundary(c)) {
                flush(sb, out)
            } else {
                sb.append(c)
            }
        }
        flush(sb, out)
        return out
    }

    private fun flush(sb: StringBuilder, out: MutableList<String>) {
        val part = sb.toString().trim()
        if (part.isNotEmpty()) out.add(part)
        sb.setLength(0)
    }

    private fun isBoundary(c: Char): Boolean {
        val k = c.code
        if (Character.isWhitespace(c)) return true
        if (k in 0x0F04..0x0F0A) return true       // initial yig mgo marks
        if (k in 0x0F0D..0x0F14) return true      // shad family / gter tsheg
        if (k in 0x0F3A..0x0F3D) return true      // Tibetan brackets
        return c in "，。！？；：、,.!?;:()[]{}\"“”‘’"
    }

    private fun syllables(clause: String): List<String> =
        clause.split(TSHEG).map { it.trim() }.filter { it.isNotEmpty() }


    /** Strip a bound formative if the remainder is a real headword. */
    private fun restoreStem(text: String, vocab: SegmentVocab.Vocab): String {
        for (suffix in SUFFIXES) {
            if (text.length <= suffix.length || !text.endsWith(suffix)) continue
            val stem = text.removeSuffix(suffix).trimEnd(TSHEG)
            if (stem.isNotEmpty() && vocab.words.contains(stem)) return stem
        }
        for (suffix in BARE_CASE_SUFFIXES) {
            if (text.length <= suffix.length || !text.endsWith(suffix)) continue
            val stem = text.removeSuffix(suffix).trimEnd(TSHEG)
            if (stem.contains(TSHEG) && vocab.words.contains(stem)) return stem
        }
        return text
    }

    private fun surface(syl: List<String>, start: Int, end: Int): String =
        if (end - start == 1) syl[start]
        else syl.subList(start, end).joinToString(TSHEG.toString())

    fun segment(
        sentence: String,
        source: DictionarySource,
        params: Params = Params()
    ): List<Segment> {
        val vocab = SegmentVocab.get(source)
        val out = ArrayList<Segment>()
        val maxSpan = params.maxSyllables.coerceAtLeast(1)
        for (clause in clauses(sentence)) {
            val syl = syllables(clause)
            val n = syl.size
            if (n == 0) continue

            // 1. Every dictionary match of this clause, as [start, end) syllables.
            val raw = vocab.automaton.matches(syl)
            val byStart = arrayOfNulls<MutableList<Int>>(n + 1)
            var cursor = 0
            while (cursor + 1 < raw.size) {
                val start = raw[cursor]
                val end = raw[cursor + 1]
                cursor += 2
                if (end - start > maxSpan) continue
                val list = byStart[start]
                if (list == null) {
                    byStart[start] = arrayListOf(end)
                } else {
                    list.add(end)
                }
            }

            // 2. Maximum coverage: keep the longest non-overlapping chain. The
            // score is covered syllables * 64 minus segments used, so a longer
            // word always beats the short words it contains.
            val score = IntArray(n + 1) { Int.MIN_VALUE }
            val from = IntArray(n + 1) { -1 }
            val asWord = BooleanArray(n + 1)
            score[0] = 0
            for (at in 0 until n) {
                val current = score[at]
                if (current == Int.MIN_VALUE) continue
                val single = current + 64 - 1
                if (single > score[at + 1]) {
                    score[at + 1] = single
                    from[at + 1] = at
                    asWord[at + 1] = false
                }
                val ends = byStart[at] ?: continue
                for (end in ends) {
                    val candidate = current + (end - at) * 64 - 1
                    if (candidate > score[end]) {
                        score[end] = candidate
                        from[end] = at
                        asWord[end] = true
                    }
                }
            }

            // 3. Walk the chain back, then fuse a trailing bound formative into
            // its host word whenever the fused form reduces to a real headword.
            val spans = ArrayList<IntArray>(8)
            var at = n
            while (at > 0) {
                val previous = from[at]
                if (previous < 0) {
                    spans.add(intArrayOf(at - 1, at, 0))
                    at--
                    continue
                }
                spans.add(intArrayOf(previous, at, if (asWord[at]) 1 else 0))
                at = previous
            }
            spans.reverse()

            val merged = ArrayList<IntArray>(spans.size)
            for (span in spans) {
                val last = if (merged.isEmpty()) null else merged[merged.size - 1]
                if (last != null && span[1] - span[0] == 1) {
                    val syllable = syl[span[0]]
                    if (BOUND_FORMATIVES.contains(syllable)) {
                        val fused = surface(syl, last[0], span[1])
                        if (restoreStem(fused, vocab) != fused) {
                            last[1] = span[1]
                            last[2] = 1
                            continue
                        }
                    }
                }
                merged.add(intArrayOf(span[0], span[1], span[2]))
            }

            for (span in merged) {
                val text = surface(syl, span[0], span[1])
                val kind = when {
                    span[2] == 1 -> Kind.WORD
                    span[1] - span[0] == 1 && PARTICLES.contains(text) -> Kind.PARTICLE
                    else -> Kind.OOV
                }
                val form = if (kind == Kind.WORD && vocab.words.contains(text)) {
                    text
                } else {
                    restoreStem(text, vocab)
                }
                out.add(Segment(text, kind, form))
            }
        }
        return out
    }
}
