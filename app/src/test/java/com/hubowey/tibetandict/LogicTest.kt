package com.hubowey.tibetandict

import com.hubowey.tibetandict.data.DictionaryDb
import com.hubowey.tibetandict.data.DictionarySource
import com.hubowey.tibetandict.data.DictionaryQuery
import com.hubowey.tibetandict.data.mergeReverseHits
import com.hubowey.tibetandict.data.flashcardReviewSchedule
import com.hubowey.tibetandict.match.SegmentVocab
import com.hubowey.tibetandict.match.SyllableAutomaton
import com.hubowey.tibetandict.match.TibetanMatcher
import com.hubowey.tibetandict.match.TibetanSegmenter
import com.hubowey.tibetandict.tap.CursorWordPicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-level regression tests for the pure Tibetan text logic. */
class LogicTest {

    private val tsheg = '\u0f0b'

    private fun stub(headwords: List<String> = emptyList()) = object : DictionarySource {
        override val displayName = "stub"
        override fun lookupExact(word: String): DictionaryDb.Entry? = null
        override fun recallBySyllables(syllables: List<String>, limitPerSyllable: Int) =
            emptySet<String>()
        override fun recallByPrefix(word: String, limit: Int) = emptySet<String>()
        override fun lookupChinese(text: String, limit: Int) = emptyList<DictionaryDb.Entry>()
        override fun allHeadwords(): List<String> = headwords
        override fun close() {}
    }

    @Test
    fun longSentenceThresholdIsConsistent() {
        assertFalse(TibetanSegmenter.isLongSentence("བཀྲ་ཤིས་བདེ་ལེགས"))
        assertTrue(TibetanSegmenter.isLongSentence("ཀ་ཁ་ག་ང་ཅ་ཆ་ཇ"))
        // A shad terminator makes even a short clause a sentence.
        assertTrue(TibetanSegmenter.isLongSentence("བཀྲ་ཤིས།"))
    }

    @Test
    fun similarityAndStemming() {
        val matcher = TibetanMatcher(stub())
        assertEquals(1.0, matcher.similarity("བཀྲ་ཤིས", "བཀྲ་ཤིས"), 0.0)
        assertTrue(matcher.similarity("བཀྲ་ཤིས", "བཀྲ་ཤིས་བདེ་ལེགས") < 1.0)
        assertEquals("བཀྲ་ཤིས", matcher.stem("བཀྲ་ཤིས་ཀྱི"))
        assertEquals("བཀྲ", matcher.normalize(" བཀྲ་། "))
    }

    @Test
    fun segmentationPrefersWholeDictionaryWords() {
        val source = stub(listOf("བཀྲ་ཤིས", "བདེ་ལེགས"))
        val segments = TibetanSegmenter.segment("བཀྲ་ཤིས་བདེ་ལེགས", source)
        assertEquals(listOf("བཀྲ་ཤིས", "བདེ་ལེགས"), segments.map { it.text })
        assertTrue(segments.all { it.kind == TibetanSegmenter.Kind.WORD })
    }

    @Test
    fun frequentSyllablesArePenalizedLess() {
        val words = setOf("བཀྲ་ཤིས")
        val vocab = SegmentVocab.Vocab(
            words, mapOf("བཀྲ" to 25, "ཤིས" to 5), SyllableAutomaton(words)
        )
        assertTrue(vocab.oovPenalty("བཀྲ") > vocab.oovPenalty("ཤིས"))
        assertTrue(vocab.oovPenalty("ཤིས") > vocab.oovPenalty("མེད"))
    }

    @Test
    fun cursorFallbackJoinsWholeSyllables() {
        val params = TibetanSegmenter.Params()
        val text = "བཀྲ་ཤིས་བདེ་ལེགས"
        val word = CursorWordPicker.pick(text, 0, null, params)
        assertNotNull(word)
        assertTrue(word!!.contains(tsheg))
        assertNull(CursorWordPicker.pick("hello", 2, null, params))
        assertNull(CursorWordPicker.pick("", 0, null, params))
        assertNull(CursorWordPicker.pick("，。", 0, null, params))
    }

    @Test
    fun flashcardReviewUsesSpacedIntervalsAndShortRetry() {
        val now = 1_000_000L
        val first = flashcardReviewSchedule(0, remembered = true, now = now)
        assertEquals(1, first.intervalDays)
        assertEquals(24 * 60 * 60 * 1000L, first.dueAt - now)

        val second = flashcardReviewSchedule(
            first.intervalDays, remembered = true, now = now
        )
        assertEquals(3, second.intervalDays)
        val retry = flashcardReviewSchedule(
            second.intervalDays, remembered = false, now = now
        )
        assertEquals(0, retry.intervalDays)
        assertEquals(10 * 60 * 1000L, retry.dueAt - now)
    }

    @Test
    fun bareCaseEndingIsStrippedOnlyForMultiSyllableStems() {
        val source = stub(listOf("བཀྲ་ཤིས", "བ"))
        // བཀྲ་ཤིས + ར is a genitive; the stem is a real headword.
        val inflected = TibetanSegmenter.segment("བཀྲ་ཤིས་ར", source)
        assertEquals("བཀྲ་ཤིས", inflected.first().lookupForm)
        // བར is a single syllable: stripping its final letter would turn a
        // one-syllable word into བ, so the bare-suffix rule must not apply.
        val short = TibetanSegmenter.segment("བར", source)
        assertFalse(short.any { it.lookupForm == "བ" })
    }

    @Test
    fun longestDictionaryMatchBeatsTheWordsInsideIt() {
        // 词典同时收了两个短词和由它们组成的整词，最长覆盖必须一次给出整词。
        val source = stub(listOf("བཀྲ་ཤིས", "བདེ་ལེགས", "བཀྲ་ཤིས་བདེ་ལེགས"))
        val segments = TibetanSegmenter.segment("བཀྲ་ཤིས་བདེ་ལེགས", source)
        assertEquals(listOf("བཀྲ་ཤིས་བདེ་ལེགས"), segments.map { it.text })
        assertEquals(TibetanSegmenter.Kind.WORD, segments.single().kind)
    }

    @Test
    fun trailingParticleIsFusedBackIntoTheHostWord() {
        val source = stub(listOf("བཀྲ་ཤིས"))
        val segments = TibetanSegmenter.segment("བཀྲ་ཤིས་ཀྱི", source)
        val only = segments.single()
        assertEquals("བཀྲ་ཤིས་ཀྱི", only.text)
        assertEquals("བཀྲ་ཤིས", only.lookupForm)
        assertEquals(TibetanSegmenter.Kind.WORD, only.kind)
    }

    @Test
    fun unknownSyllablesStaySeparate() {
        val source = stub(listOf("བཀྲ་ཤིས"))
        val segments = TibetanSegmenter.segment("ཟཟ་ཡཡ", source)
        assertEquals(listOf("ཟཟ", "ཡཡ"), segments.map { it.text })
        assertTrue(segments.all { it.kind == TibetanSegmenter.Kind.OOV })
    }

    @Test
    fun reverseMergeHonoursTheLimit() {
        fun hit(headword: String) = DictionaryQuery.Hit(headword, emptyList(), "reverse")
        val limited = mergeReverseHits(
            listOf(listOf(hit("A"), hit("B")), listOf(hit("C"))),
            limit = 2
        )
        assertEquals(listOf("A", "C"), limited.map { it.headword })
    }

    @Test
    fun reverseResultsMergeDictionaryRanksWithoutStarvingLaterDictionaries() {
        fun hit(headword: String) = DictionaryQuery.Hit(headword, emptyList(), "reverse")
        val merged = mergeReverseHits(
            listOf(
                listOf(hit("A"), hit("B"), hit("C")),
                listOf(hit("X"), hit("A"), hit("Y"))
            ),
            limit = 5
        )
        assertEquals(listOf("A", "X", "B", "Y", "C"), merged.map { it.headword })
    }
}
