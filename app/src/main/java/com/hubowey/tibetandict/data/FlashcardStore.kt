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
import java.util.concurrent.Executors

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

/**
 * Local flashcard deck populated from successful search and cursor lookups.
 *
 * Every mutation is a read-modify-write over one JSON blob, so all of them run
 * under [lock]: the search screen and the accessibility service used to
 * interleave those writes and lose cards. The deck is also bounded, because an
 * unbounded deck meant an ever growing JSON string parsed on the main thread.
 */
object FlashcardStore {

    private const val TAG = "FlashcardStore"
    private const val PREFS = "flashcard_prefs"
    private const val KEY_CARDS = "cards"
    private const val KEY_AUTO = "auto_record"

    /** Cards kept at most; the oldest unreviewed cards are dropped first. */
    const val MAX_CARDS = 400

    /** Upper bound for one stored answer, in characters. */
    private const val MAX_BACK_CHARS = 2_000

    private val lock = Any()

    @Volatile
    private var autoRecordCache: Boolean? = null

    fun load(context: Context): List<Flashcard> = synchronized(lock) {
        val raw = prefs(context).getString(KEY_CARDS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val json = array.optJSONObject(i) ?: continue
                    val front = json.optString("front").trim()
                    val back = json.optString("back").trim().take(MAX_BACK_CHARS)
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
        val io = Executors.newSingleThreadExecutor()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_CARDS) {
                // Parsing the deck is not free; keep it off the main thread and
                // only hand the finished list back to the UI.
                try {
                    io.execute {
                        val cards = load(context)
                        mainHandler.post { onChanged(cards) }
                    }
                } catch (t: Exception) {
                    // The observer was already unregistered and the worker shut
                    // down; there is nothing left to refresh.
                    Log.w(TAG, "Flashcard observer stopped", t)
                }
            }
        }
        sharedPreferences.registerOnSharedPreferenceChangeListener(listener)
        return {
            sharedPreferences.unregisterOnSharedPreferenceChangeListener(listener)
            io.shutdown()
        }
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
            "\u3010${hit.headword}\u3011\n$detail"
        }
        return definitions.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    /** Whether finished lookups are turned into flashcards automatically. */
    fun autoRecordEnabled(context: Context): Boolean {
        autoRecordCache?.let { return it }
        val stored = prefs(context).getBoolean(KEY_AUTO, true)
        autoRecordCache = stored
        return stored
    }

    fun setAutoRecordEnabled(context: Context, enabled: Boolean) {
        autoRecordCache = enabled
        prefs(context).edit().putBoolean(KEY_AUTO, enabled).apply()
    }

    /** Records a lookup only when the user left automatic recording on. */
    fun recordSearchIfEnabled(
        context: Context,
        front: String,
        back: String,
        now: Long = System.currentTimeMillis()
    ): List<Flashcard> =
        if (autoRecordEnabled(context)) recordSearch(context, front, back, now) else load(context)

    fun recordSearch(
        context: Context,
        front: String,
        back: String,
        now: Long = System.currentTimeMillis()
    ): List<Flashcard> = synchronized(lock) {
        val question = front.trim()
        val answer = back.trim().take(MAX_BACK_CHARS)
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
            trim(cards)
        }
        save(context, cards)
        return cards
    }

    fun review(
        context: Context,
        id: String,
        remembered: Boolean,
        now: Long = System.currentTimeMillis()
    ): List<Flashcard> = synchronized(lock) {
        val cards = load(context).map { card ->
            if (card.id != id) return@map card
            val schedule = flashcardReviewSchedule(card.intervalDays, remembered, now)
            card.copy(intervalDays = schedule.intervalDays, dueAt = schedule.dueAt)
        }
        save(context, cards)
        return cards
    }

    fun remove(context: Context, id: String): List<Flashcard> = synchronized(lock) {
        val cards = load(context).filterNot { it.id == id }
        save(context, cards)
        return cards
    }

    /** Drop the oldest cards that were never reviewed, then the oldest overall. */
    private fun trim(cards: MutableList<Flashcard>) {
        if (cards.size <= MAX_CARDS) return
        val overflow = cards.size - MAX_CARDS
        val doomed = HashSet<String>()
        cards.filter { it.intervalDays == 0 && it.dueAt == 0L }
            .sortedBy { it.createdAt }
            .take(overflow)
            .forEach { doomed.add(it.id) }
        if (doomed.size < overflow) {
            cards.filter { it.id !in doomed }
                .sortedBy { it.createdAt }
                .take(overflow - doomed.size)
                .forEach { doomed.add(it.id) }
        }
        cards.removeAll { it.id in doomed }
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
