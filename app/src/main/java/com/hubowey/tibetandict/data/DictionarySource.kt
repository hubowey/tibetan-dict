package com.hubowey.tibetandict.data

/**
 * Common query interface implemented by both dictionary backends:
 *  - DictionaryDb      (converted .db / custom glossary, fastest)
 *  - MdxDictionary      (original .mdx via mdict4j, no conversion needed)
 *  - CompositeDictionarySource (all enabled dictionaries in priority order)
 * The matcher only talks to this interface, so the import path is transparent.
 */
interface DictionarySource {
    val displayName: String

    /** Level A: exact headword or separator-less compact form. */
    fun lookupExact(word: String): DictionaryDb.Entry?

    /** Level C: recall headwords sharing at least one syllable. */
    fun recallBySyllables(syllables: List<String>, limitPerSyllable: Int = 80): Set<String>

    /** Prefix recall: headwords beginning with the partial input. */
    fun recallByPrefix(word: String, limit: Int = 40): Set<String>

    /** Reverse lookup: Chinese meaning -> Tibetan headwords. */
    fun lookupChinese(text: String, limit: Int = 20): List<DictionaryDb.Entry>

    /** All headwords, used once to build the segmentation trie. */
    fun allHeadwords(): List<String>

    fun close()
}
