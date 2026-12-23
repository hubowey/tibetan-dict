package com.hubowey.tibetandict.ui.theme

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.hubowey.tibetandict.R

/**
 * Colour source chosen in Settings.
 *
 * [DYNAMIC] keeps the wallpaper-derived Material You palette, which is what the
 * app used before this setting existed. The presets override it with a fixed
 * palette for people who do not want their UI colour to follow the wallpaper.
 * Only the three accent roles change, so surfaces, text and contrast keep the
 * Material 3 defaults in both light and dark mode.
 */
object ThemePrefs {

    const val DYNAMIC = "dynamic"

    private const val PREFS = "theme_prefs"
    private const val KEY_SCHEME = "color_scheme"

    data class Option(
        val id: String,
        @StringRes val label: Int,
        val primary: Color,
        val secondary: Color,
        val tertiary: Color
    )

    val COLOR_SCHEMES: List<Option> = listOf(
        Option(DYNAMIC, R.string.color_dynamic, Color.Unspecified, Color.Unspecified, Color.Unspecified),
        Option("lotus", R.string.color_lotus, Color(0xFF9C4F70), Color(0xFF8A6A3A), Color(0xFF4F7A6B)),
        Option("vajra", R.string.color_vajra, Color(0xFF3A6EA5), Color(0xFF4F6B3A), Color(0xFF7B5AA0)),
        Option("marigold", R.string.color_marigold, Color(0xFFB5761F), Color(0xFF6E7A2F), Color(0xFF8C4A32)),
        Option("slate", R.string.color_slate, Color(0xFF4F5D75), Color(0xFF3C6E71), Color(0xFF6B5B95))
    )

    fun schemeName(context: Context): String {
        val saved = prefs(context).getString(KEY_SCHEME, DYNAMIC)
        return if (COLOR_SCHEMES.any { it.id == saved }) saved!! else DYNAMIC
    }

    fun setSchemeName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_SCHEME, name).apply()
    }

    /** @return null for [DYNAMIC]; the caller then keeps the wallpaper scheme. */
    fun colorScheme(name: String, dark: Boolean): ColorScheme? {
        val option = COLOR_SCHEMES.firstOrNull { it.id == name && it.id != DYNAMIC } ?: return null
        return if (dark) {
            darkColorScheme(
                primary = option.primary,
                secondary = option.secondary,
                tertiary = option.tertiary
            )
        } else {
            lightColorScheme(
                primary = option.primary,
                secondary = option.secondary,
                tertiary = option.tertiary
            )
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
