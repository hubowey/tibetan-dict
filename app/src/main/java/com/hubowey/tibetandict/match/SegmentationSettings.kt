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
    private const val KEY_POPUP_SECONDS = "popup_seconds"

    const val MIN_SYLLABLES = 4
    const val MAX_SYLLABLES = 12

    /** Live lookup card stays until the user closes it. */
    const val POPUP_STICKY = 0
    const val MIN_POPUP_SECONDS = 2
    const val MAX_POPUP_SECONDS = 5
    const val DEFAULT_POPUP_SECONDS = 3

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

    /**
     * How long the live lookup card stays on screen, in seconds, or
     * [POPUP_STICKY] to keep it until the user closes it. Stored as an int so
     * the service reads one cheap preference on every lookup instead of a blob.
     */
    fun popupSeconds(context: Context): Int {
        val raw = prefs(context).getInt(KEY_POPUP_SECONDS, DEFAULT_POPUP_SECONDS)
        return if (raw <= POPUP_STICKY) POPUP_STICKY
        else raw.coerceIn(MIN_POPUP_SECONDS, MAX_POPUP_SECONDS)
    }

    fun setPopupSeconds(context: Context, seconds: Int) {
        val value = if (seconds <= POPUP_STICKY) POPUP_STICKY
        else seconds.coerceIn(MIN_POPUP_SECONDS, MAX_POPUP_SECONDS)
        prefs(context).edit().putInt(KEY_POPUP_SECONDS, value).apply()
    }
}
