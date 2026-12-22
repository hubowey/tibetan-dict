package com.hubowey.tibetandict.util

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * App language policy: follow the system by default, with an optional manual
 * override.
 *
 * English lives in values/ and Simplified Chinese in values-zh-rCN/. When no
 * override is stored the base context is returned untouched, so Android's own
 * resource resolution (including per-app locales set in system settings on
 * API 33+) decides the language. An override is applied with
 * createConfigurationContext(), the platform-supported way to pin a locale on
 * every API level we support, for activities, services and the application
 * context alike.
 */
object AppLocale {

    const val SYSTEM = "system"
    const val DEFAULT = SYSTEM

    private const val PREFS = "app_locale"
    private const val KEY = "tag"

    data class Option(val tag: String, val label: String)

    /** Labels are written in their own language; the system option is translated. */
    val options: List<Option> = listOf(
        Option(SYSTEM, ""),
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

    /**
     * The language actually in effect, resolving the system choice to one of
     * our supported tags. Used for content that is not a string resource, such
     * as the localized dictionary names in the catalog.
     */
    fun resolved(context: Context): String {
        val chosen = current(context)
        if (chosen != SYSTEM) return chosen
        val config = context.resources.configuration
        val first = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.locales.get(0)
        } else {
            @Suppress("DEPRECATION")
            config.locale
        }
        val tag = first?.toLanguageTag().orEmpty()
        return if (tag.startsWith("zh")) "zh-CN" else "en"
    }

    fun set(context: Context, tag: String) {
        val value = if (options.any { it.tag == tag }) tag else DEFAULT
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, value).apply()
    }

    /** Return a context whose resources resolve against the selected locale. */
    fun wrap(base: Context): Context = try {
        val tag = current(base)
        if (tag == SYSTEM) {
            base
        } else {
            val locale = Locale.forLanguageTag(tag)
            val config = Configuration(base.resources.configuration)
            config.setLocales(LocaleList(locale))
            config.setLayoutDirection(locale)
            base.createConfigurationContext(config)
        }
    } catch (_: Throwable) {
        base
    }
}
