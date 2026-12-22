package com.hubowey.tibetandict.util

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale

/**
 * In-app language selection, independent of the device locale.
 *
 * The app ships English in values/ and Simplified Chinese in values-zh-rCN/.
 * Because English is the default, the base context must be pinned to the
 * selected tag explicitly: on a Chinese device an unwrapped context would
 * resolve values-zh-rCN/ and silently ignore the English default.
 * createConfigurationContext() is the platform-supported way to do this on
 * every API level we support, and works for activities, services and the
 * application context alike.
 */
object AppLocale {

    const val DEFAULT = "en"

    private const val PREFS = "app_locale"
    private const val KEY = "tag"

    data class Option(val tag: String, val label: String)

    /** Labels are written in their own language, so they need no translation. */
    val options: List<Option> = listOf(
        Option("en", "English"),
        Option("zh-CN", "简体中文")
    )

    fun current(context: Context): String = try {
        val tag = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, DEFAULT)
        if (tag != null && options.any { it.tag == tag }) tag else DEFAULT
    } catch (_: Throwable) {
        // attachBaseContext runs very early; never let a preference failure
        // take down the whole app.
        DEFAULT
    }

    fun set(context: Context, tag: String) {
        val value = if (options.any { it.tag == tag }) tag else DEFAULT
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, value).apply()
    }

    /** Return a context whose resources resolve against the selected locale. */
    fun wrap(base: Context): Context = try {
        val locale = Locale.forLanguageTag(current(base))
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(locale))
        config.setLayoutDirection(locale)
        base.createConfigurationContext(config)
    } catch (_: Throwable) {
        base
    }
}
