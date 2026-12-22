package com.hubowey.tibetandict.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.hubowey.tibetandict.R
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

data class Flashcard(
    val id: String,
    val front: String,
    val back: String,
    val createdAt: Long,
    val dueAt: Long,
    val intervalDays: Int
)

internal data class FlashcardReviewSchedule(val intervalDays: Int, val dueAt: Long)

private const val FLASHCARD_MINUTE_MS = 60_000L
private const val FLASHCARD_DAY_MS = 24L * 60 * FLASHCARD_MINUTE_MS

internal fun flashcardReviewSchedule(
    currentIntervalDays: Int,
    remembered: Boolean,
    now: Long
): FlashcardReviewSchedule {
    val currentInterval = currentIntervalDays.coerceIn(0, 365)
    val intervalDays = if (!remembered) {
        0
    } else {
        when (currentInterval) {
            0 -> 1
            1 -> 3
            3 -> 7
            else -> (currentInterval * 2).coerceAtMost(365)
        }
    }
    val wait = if (remembered) {
        intervalDays.toLong() * FLASHCARD_DAY_MS
    } else {
        10L * FLASHCARD_MINUTE_MS
    }
    return FlashcardReviewSchedule(intervalDays, now + wait)
}

/** Local flashcard deck populated from successful search and cursor lookups. */
object FlashcardStore {

    private const val TAG = "FlashcardStore"
    private const val PREFS = "flashcard_prefs"
    private const val KEY_CARDS = "cards"
    fun load(context: Context): List<Flashcard> {
        val raw = prefs(context).getString(KEY_CARDS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val json = array.optJSONObject(i) ?: continue
                    val front = json.optString("front").trim()
                    val back = json.optString("back").trim()
                    val id = normalizedId(front)
                    if (id.isEmpty() || back.isEmpty()) continue
                    add(
                        Flashcard(
                            id = id,
                            front = front,
                            back = back,
                            createdAt = json.optLong("createdAt"),
                            dueAt = json.optLong("dueAt"),
                            intervalDays = json.optInt("intervalDays").coerceAtLeast(0)
                        )
                    )
                }
            }
        } catch (t: Exception) {
            Log.e(TAG, "Unable to read saved flashcards", t)
            emptyList()
        }
    }

    fun observe(context: Context, onChanged: (List<Flashcard>) -> Unit): () -> Unit {
        val sharedPreferences = prefs(context)
        val mainHandler = Handler(Looper.getMainLooper())
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_CARDS) {
                mainHandler.post { onChanged(load(context)) }
            }
        }
        sharedPreferences.registerOnSharedPreferenceChangeListener(listener)
        return { sharedPreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun answerFor(outcome: DictionaryQuery.Outcome, context: Context): String? {
        if (outcome.error != null) return null
        if (outcome.segments.isNotEmpty()) {
            return outcome.segments.mapIndexed { index, (token, hit) ->
                val kind = outcome.segmentKinds.getOrElse(index) { "WORD" }
                val meaning = if (kind == "PARTICLE") {
                    context.getString(R.string.segment_particle)
                } else {
                    hit?.senses?.firstOrNull()?.plain?.take(240)
                        ?: context.getString(R.string.segment_oov)
                }
                "${token.trim()}\n$meaning"
            }.joinToString("\n\n").takeIf { it.isNotBlank() }
        }
        val definitions = outcome.hits.take(8).mapNotNull { hit ->
            val senses = hit.senses.take(3).map { it.plain.trim().take(400) }
                .filter { it.isNotEmpty() }
            val detail = when {
                senses.isNotEmpty() -> senses.joinToString("\n")
                !hit.snippet.isNullOrBlank() -> hit.snippet.take(400)
                else -> return@mapNotNull null
            }
            "【${hit.headword}】\n$detail"
        }
        return definitions.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    fun recordSearch(
        context: Context,
        front: String,
        back: String,
        now: Long = System.currentTimeMillis()
    ): List<Flashcard> {
        val question = front.trim()
        val answer = back.trim()
        val id = normalizedId(question)
        if (id.isEmpty() || answer.isEmpty()) return load(context)

        val cards = load(context).toMutableList()
        val existingIndex = cards.indexOfFirst { it.id == id }
        if (existingIndex >= 0) {
            val current = cards[existingIndex]
            if (current.front == question && current.back == answer) return cards
            cards[existingIndex] = current.copy(front = question, back = answer)
        } else {
            cards.add(
                Flashcard(
                    id = id,
                    front = question,
                    back = answer,
                    createdAt = now,
                    dueAt = 0L,
                    intervalDays = 0
                )
            )
        }
        save(context, cards)
        return cards
    }

    fun review(
        context: Context,
        id: String,
        remembered: Boolean,
        now: Long = System.currentTimeMillis()
    ): List<Flashcard> {
        val cards = load(context).map { card ->
            if (card.id != id) return@map card
            val schedule = flashcardReviewSchedule(card.intervalDays, remembered, now)
            card.copy(intervalDays = schedule.intervalDays, dueAt = schedule.dueAt)
        }
        save(context, cards)
        return cards
    }

    fun remove(context: Context, id: String): List<Flashcard> {
        val cards = load(context).filterNot { it.id == id }
        save(context, cards)
        return cards
    }

    private fun normalizedId(front: String): String =
        Normalizer.normalize(front.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun save(context: Context, cards: List<Flashcard>) {
        val array = JSONArray()
        cards.forEach { card ->
            array.put(
                JSONObject()
                    .put("front", card.front)
                    .put("back", card.back)
                    .put("createdAt", card.createdAt)
                    .put("dueAt", card.dueAt)
                    .put("intervalDays", card.intervalDays)
            )
        }
        prefs(context).edit().putString(KEY_CARDS, array.toString()).apply()
    }
}
