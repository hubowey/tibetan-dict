package com.hubowey.tibetandict

import com.hubowey.tibetandict.data.UnitCandidate
import com.hubowey.tibetandict.data.indexTokens
import com.hubowey.tibetandict.data.rankUnitCandidates
import com.hubowey.tibetandict.data.recallExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Version 6 stores one row per gloss unit with space-separated unigram/bigram
 * tokens, recalls candidates through an FTS5 inverted index, and ranks all
 * enabled dictionaries together by coverage ratio, unit position and priority.
 */
class InvertedRecallTest {

    @Test
    fun indexTokensContainEveryCharacterAndAdjacentPair() {
        val tokens = indexTokens("大圆满").split(' ').toSet()
        assertTrue(tokens.containsAll(listOf("大", "圆", "满", "大圆", "圆满")))
    }

    @Test
    fun recallExpressionUsesSelectiveBigramOrSingleChar() {
        assertEquals("tokens : \"圆满\"", recallExpression("圆满"))
        assertEquals("tokens : \"圆\"", recallExpression("圆"))
    }

    @Test
    fun globalRankingPicksBestCoverageAcrossDictionaries() {
        val candidates = listOf(
            // Lower-priority dictionary has an exact match; higher-priority
            // dictionary only mentions the query inside a longer unit.
            UnitCandidate("རྫོགས་ཆེན", "大圆满", 0, dictIndex = 1),
            UnitCandidate("ཆ་རྫོགས", "圆满", 0, dictIndex = 0),
            UnitCandidate("ཀྱི", "他圆满支", 0, dictIndex = 0)
        )
        val ranked = rankUnitCandidates(candidates, "圆满", limit = 10)
        assertEquals(listOf("ཆ་རྫོགས", "རྫོགས་ཆེན"), ranked.map { it.headword })
        assertEquals(1.0, ranked[0].ratio, 0.0001)
        assertEquals(2.0 / 3.0, ranked[1].ratio, 0.0001)
    }

    @Test
    fun equalCoveragePrefersHigherPriorityDictionary() {
        val candidates = listOf(
            UnitCandidate("second", "圆满", 0, dictIndex = 1),
            UnitCandidate("first", "圆满", 0, dictIndex = 0)
        )
        val ranked = rankUnitCandidates(candidates, "圆满", limit = 10)
        assertEquals(listOf("first", "second"), ranked.map { it.headword })
    }

    @Test
    fun unitRowsDedupByHeadwordKeepingBestRatio() {
        val candidates = listOf(
            UnitCandidate("རྫོགས་ཆེན", "他圆满支", 0),
            UnitCandidate("རྫོགས་ཆེན", "大圆满", 1),
            UnitCandidate("རྫོགས་ཆེན", "圆满", 2)
        )
        val ranked = rankUnitCandidates(candidates, "圆满", limit = 10)
        assertEquals(1, ranked.size)
        assertEquals(1.0, ranked[0].ratio, 0.0001)
    }
}
