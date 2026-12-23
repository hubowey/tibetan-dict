package com.hubowey.tibetandict.tap

import android.content.Context
import android.content.res.Configuration
import android.os.Build

/** Palette matching the app's system-derived Android 18 theme for the platform popup. */
data class TapPalette(
    val card: Int,
    val onCard: Int,
    val accent: Int,
    val accentContainer: Int,
    val accentBorder: Int
)

fun tapPalette(context: Context): TapPalette {
    val night = (context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        // Material You system tokens: the same wallpaper-derived palette that
        // dynamicDarkColorScheme / dynamicLightColorScheme use in Compose.
        val card = context.getColor(
            if (night) android.R.color.system_neutral1_800 else android.R.color.system_neutral1_100
        )
        val onCard = context.getColor(
            if (night) android.R.color.system_neutral1_100 else android.R.color.system_neutral1_900
        )
        val accent = context.getColor(
            if (night) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
        )
        return TapPalette(
            card = card,
            onCard = onCard,
            accent = accent,
            accentContainer = (accent and 0x00FFFFFF) or 0x33000000,
            accentBorder = accent
        )
    }
    return if (night) {
        TapPalette(
            card = 0xFF333137.toInt(),
            onCard = 0xFFE6E1E5.toInt(),
            accent = 0xFFD0BCFF.toInt(),
            accentContainer = 0x33D0BCFF,
            accentBorder = 0xFFD0BCFF.toInt()
        )
    } else {
        TapPalette(
            card = 0xFFECE6F0.toInt(),
            onCard = 0xFF1C1B1F.toInt(),
            accent = 0xFF6750A4.toInt(),
            accentContainer = 0x336750A4,
            accentBorder = 0xFF6750A4.toInt()
        )
    }
}
