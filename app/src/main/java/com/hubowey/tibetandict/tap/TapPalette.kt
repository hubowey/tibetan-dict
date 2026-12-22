package com.hubowey.tibetandict.tap

import android.content.Context
import android.content.res.Configuration

/** Palette matching the app's Material 3 color scheme for the platform popup. */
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
