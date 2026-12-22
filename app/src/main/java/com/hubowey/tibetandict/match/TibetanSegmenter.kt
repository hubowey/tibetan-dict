package com.hubowey.tibetandict.match

import com.hubowey.tibetandict.data.DictionaryDb.Companion.TSHEG
import com.hubowey.tibetandict.data.DictionarySource
import java.text.Normalizer
import kotlin.math.ln

/**
 * Syllable-level Tibetan sentence segmentation.
 *
 * The previous implementation slid a character window and used greedy maximum
 * matching, which produced half-syllable fragments and stray tsheg tokens. Here
 * the sentence is split into clauses and syllables first, then a DAG of
 * dictionary-word / particle / unknown edges is scored with Viterbi to find
 * the globally best path. No ML model, no network, no new dependency: all
 * evidence comes from the active dictionary's headwords and syllable column.
 */
object TibetanSegmenter {

    enum class Granularity { COARSE, PRECISE, FINE }
    enum class Kind { WORD, PARTICLE, OOV }

    /**
     * Exposed as user settings: COARSE favours long compounds, FINE favours
     * short words, and [longWordBias] scales every dictionary-word gain while
     * leaving the particle/OOV penalties fixed.
     */
    data class Params(
        val granularity: Granularity = Granularity.PRECISE,
        val maxSyllables: Int = 8,
        val longWordBias: Double = 1.0
    )

    data class Segment(
        /** Surface form without a trailing tsheg. */
        val text: String,
        val kind: Kind,
        /** Headword to look up after stripping a bound particle. */
        val lookupForm: String
    )

    private const val PARTICLE_GAIN = 0.9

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
     * Viterbi path from tearing them into unknown syllables.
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

    private fun wordGain(k: Int, params: Params): Double = when (params.granularity) {
        // Steeper than PRECISE: one long compound beats several short words.
        Granularity.COARSE -> (3.0 * k - 0.8) * params.longWordBias
        Granularity.PRECISE -> (2.2 * k - 0.6) * params.longWordBias
        // Sub-linear gain makes two short words beat one long compound.
        Granularity.FINE -> (1.0 + 1.5 * ln(k.toDouble() + 1.0) / ln(2.0)) *
            params.longWordBias
    }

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

    fun segment(
        sentence: String,
        source: DictionarySource,
        params: Params = Params()
    ): List<Segment> {
        val vocab = SegmentVocab.get(source)
        val out = ArrayList<Segment>()
        for (clause in clauses(sentence)) {
            val syl = syllables(clause)
            val n = syl.size
            if (n == 0) continue

            val best = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
            val from = IntArray(n + 1) { -1 }
            val kind = arrayOfNulls<Kind>(n + 1)
            val text = arrayOfNulls<String>(n + 1)
            val lookup = arrayOfNulls<String>(n + 1)
            best[0] = 0.0

            for (i in 0 until n) {
                if (best[i] == Double.NEGATIVE_INFINITY) continue
                val limit = minOf(params.maxSyllables, n - i)
                val sb = StringBuilder()
                for (k in 1..limit) {
                    if (k > 1) sb.append(TSHEG)
                    sb.append(syl[i + k - 1])
                    val w = sb.toString()
                    val exact = vocab.words.contains(w)
                    // An inflected surface form is still a
                    // valid word edge if stripping the bound formative yields
                    // a real headword; score it just below a clean match.
                    val stem = if (exact) w else restoreStem(w, vocab)
                    if (exact || stem != w) {
                        val g = wordGain(k, params) - if (exact) 0.0 else 0.8
                        if (best[i] + g > best[i + k]) {
                            best[i + k] = best[i] + g
                            from[i + k] = i
                            kind[i + k] = Kind.WORD
                            text[i + k] = w
                            lookup[i + k] = stem
                        }
                    }
                }
                val s = syl[i]
                val isParticle = PARTICLES.contains(s)
                val g = if (isParticle) PARTICLE_GAIN else vocab.oovPenalty(s)
                if (best[i] + g > best[i + 1]) {
                    best[i + 1] = best[i] + g
                    from[i + 1] = i
                    kind[i + 1] = if (isParticle) Kind.PARTICLE else Kind.OOV
                    text[i + 1] = s
                }
            }

            val reversed = ArrayList<Segment>()
            var at = n
            while (at > 0) {
                val p = from[at]
                if (p < 0) {
                    val s = syl[at - 1]
                    reversed.add(Segment(s, Kind.OOV, s))
                    at--
                    continue
                }
                val t = text[at] ?: syl[p]
                val k = kind[at] ?: Kind.OOV
                val form = when (k) {
                    Kind.WORD -> lookup[at] ?: t
                    Kind.OOV -> restoreStem(t, vocab)
                    else -> t
                }
                reversed.add(Segment(t, k, form))
                at = p
            }
            out.addAll(reversed.asReversed())
        }
        return out
    }
}
