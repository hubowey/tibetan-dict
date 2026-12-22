package com.hubowey.tibetandict.match

import com.hubowey.tibetandict.data.DictionaryDb.Companion.TSHEG

/**
 * Syllable-level Aho-Corasick automaton over the headwords of one dictionary.
 *
 * The segmenter needs *all* dictionary matches of a clause, including the ones
 * a bounded Viterbi window cannot see: a compound longer than the window had no
 * edge at all, so a real headword was cut into pieces. Scanning here is linear
 * in the clause length and independent of dictionary size, and it can never
 * miss a match, which is what makes the longest-word decision trustworthy.
 *
 * Built once per vocabulary, next to the headword set, on the loader thread.
 */
class SyllableAutomaton(words: Collection<String>) {

    private val syllableIds = HashMap<String, Int>(1 shl 13)

    private val firstEdge: IntArray
    private val edgeLabel: IntArray
    private val edgeTarget: IntArray
    private val fail: IntArray
    private val termLength: IntArray
    private val dictLink: IntArray

    /** Number of trie nodes; exposed for tests and diagnostics. */
    val nodeCount: Int

    init {
        val goto = ArrayList<HashMap<Int, Int>>(1 shl 12)
        val term = ArrayList<Int>(1 shl 12)
        goto.add(HashMap())
        term.add(0)

        for (word in words) {
            if (word.isEmpty()) continue
            val parts = word.split(TSHEG)
            if (parts.isEmpty() || parts.any { it.isEmpty() }) continue
            var node = 0
            for (part in parts) {
                var id = syllableIds[part]
                if (id == null) {
                    id = syllableIds.size
                    syllableIds[part] = id
                }
                val child = goto[node][id]
                if (child == null) {
                    goto.add(HashMap())
                    term.add(0)
                    val created = goto.size - 1
                    goto[node][id] = created
                    node = created
                } else {
                    node = child
                }
            }
            term[node] = parts.size
        }

        nodeCount = goto.size

        // Compact adjacency: labels sorted per node so lookups can bisect.
        val first = IntArray(nodeCount + 1)
        var total = 0
        for (n in 0 until nodeCount) {
            total += goto[n].size
            first[n + 1] = total
        }
        val labels = IntArray(total)
        val targets = IntArray(total)
        for (n in 0 until nodeCount) {
            var slot = first[n]
            for ((label, target) in goto[n]) {
                labels[slot] = label
                targets[slot] = target
                slot++
            }
            for (a in first[n] + 1 until first[n + 1]) {
                val movedLabel = labels[a]
                val movedTarget = targets[a]
                var b = a - 1
                while (b >= first[n] && labels[b] > movedLabel) {
                    labels[b + 1] = labels[b]
                    targets[b + 1] = targets[b]
                    b--
                }
                labels[b + 1] = movedLabel
                targets[b + 1] = movedTarget
            }
        }
        firstEdge = first
        edgeLabel = labels
        edgeTarget = targets
        termLength = IntArray(nodeCount)
        for (n in 0 until nodeCount) termLength[n] = term[n]

        fail = IntArray(nodeCount)
        dictLink = IntArray(nodeCount)
        val order = IntArray(nodeCount)
        var tail = 0
        for (slot in firstEdge[0] until firstEdge[1]) {
            val child = edgeTarget[slot]
            fail[child] = 0
            order[tail++] = child
        }
        var head = 0
        while (head < tail) {
            val u = order[head++]
            for (slot in firstEdge[u] until firstEdge[u + 1]) {
                val label = edgeLabel[slot]
                val v = edgeTarget[slot]
                var f = fail[u]
                var fallback = next(f, label)
                while (fallback < 0 && f != 0) {
                    f = fail[f]
                    fallback = next(f, label)
                }
                fail[v] = if (fallback < 0 || fallback == v) 0 else fallback
                order[tail++] = v
            }
        }
        for (i in 0 until tail) {
            val v = order[i]
            val f = fail[v]
            dictLink[v] = if (f != 0 && termLength[f] != 0) f else dictLink[f]
        }
    }

    private fun next(node: Int, label: Int): Int {
        var lo = firstEdge[node]
        var hi = firstEdge[node + 1] - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val value = edgeLabel[mid]
            when {
                value < label -> lo = mid + 1
                value > label -> hi = mid - 1
                else -> return edgeTarget[mid]
            }
        }
        return -1
    }

    /**
     * Flattened [start, end) syllable intervals of every dictionary match in
     * [tokens], longest or shortest, overlapping or not.
     */
    fun matches(tokens: List<String>): IntArray {
        if (tokens.isEmpty() || nodeCount <= 1) return IntArray(0)
        var buffer = IntArray(32)
        var size = 0
        var node = 0
        for (index in tokens.indices) {
            val id = syllableIds[tokens[index]] ?: -1
            if (id < 0) {
                node = 0
                continue
            }
            while (node != 0 && next(node, id) < 0) node = fail[node]
            val moved = next(node, id)
            node = if (moved < 0) 0 else moved
            if (node == 0) continue
            var at = if (termLength[node] != 0) node else dictLink[node]
            while (at != 0) {
                val length = termLength[at]
                if (length in 1..(index + 1)) {
                    if (size + 2 > buffer.size) buffer = buffer.copyOf(buffer.size * 2)
                    buffer[size++] = index + 1 - length
                    buffer[size++] = index + 1
                }
                at = dictLink[at]
            }
        }
        return buffer.copyOf(size)
    }
}
