package com.hubowey.tibetandict.ui.theme

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.MaterialTheme

/**
 * Optional frosted-glass look inspired by the Android quick settings shade:
 * a soft blurred wallpaper behind translucent, lightly tinted cards.
 *
 * Everything is local and permission-free: the current wallpaper is read via
 * [WallpaperManager.getDrawable] (no permission needed for the device's own
 * wallpaper) and downsampled to a tiny bitmap so bilinear upscaling produces a
 * smooth blur on every API level, including devices where the system's
 * cross-window background blur is unavailable. On Android 12+ the system window
 * blur is enabled as well, so dynamic wallpapers and anything behind the window
 * still get a genuine blur.
 */
object FrostedPrefs {

    private const val PREFS = "appearance_prefs"
    private const val KEY_FROSTED = "frosted_glass"

    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_FROSTED, false)

    fun set(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FROSTED, enabled).apply()
    }
}

/** True when the frosted-glass look is active for the current composition. */
val LocalFrosted = staticCompositionLocalOf { false }

/**
 * Give the Material scheme a translucent surface family so Scaffold, bars,
 * cards and dialogs all let the blurred backdrop show through as one glass
 * surface instead of opaque blocks.
 */
internal fun frostedScheme(base: androidx.compose.material3.ColorScheme): androidx.compose.material3.ColorScheme =
    base.copy(
        background = base.background.copy(alpha = 0.30f),
        surface = base.surface.copy(alpha = 0.44f),
        surfaceDim = base.surfaceDim.copy(alpha = 0.55f),
        surfaceBright = base.surfaceBright.copy(alpha = 0.55f),
        surfaceContainerLowest = base.surfaceContainerLowest.copy(alpha = 0.80f),
        surfaceContainerLow = base.surfaceContainerLow.copy(alpha = 0.72f),
        surfaceContainer = base.surfaceContainer.copy(alpha = 0.76f),
        surfaceContainerHigh = base.surfaceContainerHigh.copy(alpha = 0.82f),
        surfaceContainerHighest = base.surfaceContainerHighest.copy(alpha = 0.86f)
    )

/** Downsample the wallpaper to ~40 px so bilinear upscaling renders as a soft blur. */
private fun blurredWallpaper(context: Context): BitmapPainter? {
    val source: Bitmap = try {
        val drawable = WallpaperManager.getInstance(context).drawable ?: return null
        (drawable as? BitmapDrawable)?.bitmap ?: return null
    } catch (_: Throwable) {
        return null
    }
    return try {
        val maxDim = 40
        val longest = maxOf(source.width, source.height).coerceAtLeast(1)
        val scale = maxDim.toFloat() / longest
        val w = maxOf(4, (source.width * scale).toInt())
        val h = maxOf(4, (source.height * scale).toInt())
        val small = Bitmap.createScaledBitmap(source, w, h, true)
        // BitmapPainter defaults to high filter quality, so bilinear upscaling
        // from ~40 px gives a smooth blur without RenderEffect or API 31+.
        BitmapPainter(small.asImageBitmap())
    } catch (_: Throwable) {
        null
    }
}

/**
 * Draw the frosted backdrop behind the whole UI. A translucent tint keeps text
 * readable in both light and dark themes while letting the blurred wallpaper
 * show through between and underneath the cards.
 */
@Composable
internal fun FrostedBackdrop(content: @Composable () -> Unit) {
    val frosted = LocalFrosted.current
    if (!frosted) {
        content()
        return
    }
    val context = LocalContext.current
    val wallpaper by produceState<BitmapPainter?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) { blurredWallpaper(context) }
    }
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        val glassWallpaper = wallpaper
        if (glassWallpaper != null) {
            Image(
                painter = glassWallpaper,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                scheme.primaryContainer,
                                scheme.secondaryContainer,
                                scheme.tertiaryContainer
                            )
                        )
                    )
            )
        }
        // Translucent veil: enough contrast for text, still lets the wallpaper read.
        Box(
            Modifier
                .fillMaxSize()
                .background(scheme.surface.copy(alpha = 0.34f))
        )
        content()
    }
}

/** Provide [LocalFrosted] to the entire screen. */
@Composable
internal fun ProvideFrosted(enabled: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalFrosted provides enabled) {
        content()
    }
}
