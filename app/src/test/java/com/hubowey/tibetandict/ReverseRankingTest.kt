package com.hubowey.tibetandict

import com.hubowey.tibetandict.data.ChineseIndex
import com.hubowey.tibetandict.data.ReverseCandidate
import com.hubowey.tibetandict.data.bestUnitMatch
import com.hubowey.tibetandict.data.rankReverseHits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reverse lookup ranks a headword by how completely the query covers one of its
 * gloss units, and hides units whose coverage is too small to be a definition.
 * A parenthetical note must not glue itself to the gloss it follows, otherwise
 * "大圆满 ( 红教密法之一 )" would score far below the 0.5 cutoff.
 */
class ReverseRankingTest {

    @Test
    fun glossUnitsYieldCleanDefinitionSeparateFromParenthetical() {
        // Real sense of རྫོགས་ཆེན from tibetan-chinese.mdx.
        val sense = "།རྫོགས་ཆེན། 〔名〕 大圆满 ( 红教密法之一 ) 。 （甘肃版《藏汉词典》）"
        val units = ChineseIndex.glossUnits(sense).split("|")
        assertEquals(listOf("大圆满", "红教密法之一"), units)
    }

    @Test
    fun bestUnitMatchPrefersHigherCoverageThenEarlierUnit() {
        val exact = bestUnitMatch("圆满|完全", "圆满")
        assertEquals(1.0, exact!!.ratio, 0.0001)
        assertEquals(0, exact.unitOrd)

        val partial = bestUnitMatch("吉祥|大圆满|他圆满支", "圆满")
        assertEquals(2.0 / 3.0, partial!!.ratio, 0.0001)
        assertEquals(1, partial.unitOrd)

        assertNull(bestUnitMatch("吉祥|兴盛", "圆满"))
    }

    @Test
    fun exactHitsRankFirstPartialHitsFollowAndLowCoverageIsDropped() {
        val candidates = listOf(
            ReverseCandidate("ཀྱི", "助词|的|他圆满支"),
            ReverseCandidate("རྫོགས་ཆེན", "大圆满 ( 红教密法之一 )"),
            ReverseCandidate("རྫོགས་ལྡན", "圆满|完备"),
            ReverseCandidate("ཆ་རྫོགས", "圆满|完全")
        )
        // "大圆满 ( 红教密法之一 )" is one unit here and falls below 0.5; after
        // bracket splitting (tested above) it becomes "大圆满" at 2/3.
        val ranked = rankReverseHits(candidates, "圆满", limit = 10)
        assertEquals(listOf("ཆ་རྫོགས", "རྫོགས་ལྡན"), ranked.map { it.headword })
    }

    @Test
    fun bracketSplitUnitRanksBelowExactAndAboveExampleNoise() {
        val candidates = listOf(
            ReverseCandidate("ཀྱི", "他圆满支"),
            ReverseCandidate("རྫོགས་ཆེན", "大圆满"),
            ReverseCandidate("རྫོགས་ལྡན", "圆满")
        )
        val ranked = rankReverseHits(candidates, "圆满", limit = 10)
        assertEquals(
            listOf("རྫོགས་ལྡན", "རྫོགས་ཆེན"),
            ranked.map { it.headword }
        )
        assertEquals(1.0, ranked[0].ratio, 0.0001)
        assertEquals(2.0 / 3.0, ranked[1].ratio, 0.0001)
    }

    @Test
    fun withinSameRatioEarlierGlossUnitWins() {
        val candidates = listOf(
            ReverseCandidate("late", "吉祥|圆满"),
            ReverseCandidate("early", "圆满|吉祥")
        )
        val ranked = rankReverseHits(candidates, "圆满", limit = 10)
        assertEquals(listOf("early", "late"), ranked.map { it.headword })
    }
}
