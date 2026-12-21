package com.hubowey.tibetandict.match

import android.content.Context

/**
 * User-tunable segmentation parameters, persisted once and shared by every
 * entry point (in-app search, PROCESS_TEXT, screen word picker). Without a
 * single store, the in-app toggle had no effect on the other two entries.
 */
object SegmentationSettings {

    private const val PREFS = "segmentation_prefs"
    private const val KEY_GRANULARITY = "granularity"
    private const val KEY_MAX_SYLLABLES = "max_syllables"
    private const val KEY_LONG_WORD_BIAS = "long_word_bias"
    private const val KEY_CURSOR_MODE = "cursor_mode"

    const val MIN_SYLLABLES = 4
    const val MAX_SYLLABLES = 12
    const val MIN_BIAS = 0.5f
    const val MAX_BIAS = 2.0f

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun params(context: Context): TibetanSegmenter.Params {
        val p = prefs(context)
        val granularity = try {
            TibetanSegmenter.Granularity.valueOf(
                p.getString(KEY_GRANULARITY, TibetanSegmenter.Granularity.PRECISE.name)
                    ?: TibetanSegmenter.Granularity.PRECISE.name
            )
        } catch (_: Throwable) {
            TibetanSegmenter.Granularity.PRECISE
        }
        return TibetanSegmenter.Params(
            granularity = granularity,
            maxSyllables = p.getInt(KEY_MAX_SYLLABLES, 8)
                .coerceIn(MIN_SYLLABLES, MAX_SYLLABLES),
            longWordBias = p.getFloat(KEY_LONG_WORD_BIAS, 1.0f)
                .coerceIn(MIN_BIAS, MAX_BIAS).toDouble()
        )
    }

    fun save(context: Context, params: TibetanSegmenter.Params) {
        prefs(context).edit()
            .putString(KEY_GRANULARITY, params.granularity.name)
            .putInt(
                KEY_MAX_SYLLABLES,
                params.maxSyllables.coerceIn(MIN_SYLLABLES, MAX_SYLLABLES)
            )
            .putFloat(
                KEY_LONG_WORD_BIAS,
                params.longWordBias.toFloat().coerceIn(MIN_BIAS, MAX_BIAS)
            )
            .apply()
    }

    /** Live lookup follows the text caret; hotzone picking stays as fallback. */
    fun cursorMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CURSOR_MODE, true)

    fun setCursorMode(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CURSOR_MODE, enabled).apply()
    }
}
