package com.hubowey.tibetandict

import com.hubowey.tibetandict.data.CSS_BLOCK_PATTERN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test for the pattern set of the Chinese shadow index.
 *
 * `Regex("p\\{[^}]*}")` looked harmless but is invalid on the JVM: a closing
 * brace without a matching opening brace is a syntax error, so the whole
 * [com.hubowey.tibetandict.data.ChineseIndex] class initialiser threw
 * ExceptionInInitializerError on the device. That broke dictionary import and
 * closed the search screen. Keeping the pattern as a constant lets the build
 * fail instead of the app.
 */
class RegexPatternsTest {

    @Test
    fun cssBlockPatternCompiles() {
        // Throws PatternSyntaxException if the pattern regresses.
        val pattern = Regex(CSS_BLOCK_PATTERN)
        assertTrue(pattern.containsMatchIn("p{color:#000}"))
        assertFalse(pattern.containsMatchIn("plain text"))
    }

    @Test
    fun cssBlockPatternStripsRulesOnly() {
        val pattern = Regex(CSS_BLOCK_PATTERN)
        assertEquals("  text", pattern.replace("p{color:#000} text", " "))
        assertEquals("正文", pattern.replace("正文", " "))
    }
}
