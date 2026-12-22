package com.hubowey.tibetandict.match

import android.content.Context

/**
 * User-tunable segmentation parameters, persisted once and shared by every
 * entry point (in-app search, PROCESS_TEXT, live cursor lookup). Without a
 * single store, the in-app toggle had no effect on the other two entries.
 */
object SegmentationSettings {

    private const val PREFS = "segmentation_prefs"
    private const val KEY_MAX_SYLLABLES = "max_syllables"
    private const val KEY_CURSOR_MODE = "cursor_mode"

    const val MIN_SYLLABLES = 4
    const val MAX_SYLLABLES = 12

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun params(context: Context): TibetanSegmenter.Params =
        TibetanSegmenter.Params(
            maxSyllables = prefs(context).getInt(KEY_MAX_SYLLABLES, TibetanSegmenter.DEFAULT_MAX_SYLLABLES)
                .coerceIn(MIN_SYLLABLES, MAX_SYLLABLES)
        )

    fun save(context: Context, params: TibetanSegmenter.Params) {
        prefs(context).edit()
            .putInt(
                KEY_MAX_SYLLABLES,
                params.maxSyllables.coerceIn(MIN_SYLLABLES, MAX_SYLLABLES)
            )
            .apply()
    }

    /** Live lookup follows the text caret. */
    fun cursorMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CURSOR_MODE, true)

    fun setCursorMode(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CURSOR_MODE, enabled).apply()
    }
}
