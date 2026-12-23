package com.hubowey.tibetandict.ui.theme

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/**
 * Android 18 system-native theme: wallpaper-derived Material You colours on
 * Android 12+, the Material 3 Expressive baseline palette on older devices,
 * system light/dark following, and the expressive motion scheme. No custom
 * palette or hand-tuned shape/type scale: the app inherits the platform look.
 */
@Composable
fun TibetanDictTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    frosted: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val baseScheme: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }
    val colorScheme = if (frosted) frostedScheme(baseScheme) else baseScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
            // System cross-window blur on Android 12+ complements the backdrop:
            // needed for live/dynamic wallpapers and anything behind the window.
            // Translucent window background lets the blur show around the edges.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    window.setBackgroundBlurRadius(if (frosted) 48 else 0)
                } catch (_: Throwable) {
                }
            }
            if (frosted) {
                window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            } else {
                // Restore the opaque surface matching the current system theme.
                window.setBackgroundDrawable(ColorDrawable(baseScheme.surface.toArgb()))
            }
        }
    }

    ProvideFrosted(frosted) {
        MaterialTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive()
        ) {
            FrostedBackdrop(content = content)
        }
    }
}

/**
 * Expressive screen/content swap: a spring-driven spatial scale paired with the
 * motion scheme's effect fades. All screen transitions share this so the app
 * moves with one consistent, bouncy character instead of fixed tween timings.
 */
fun expressiveContentTransform(motion: MotionScheme): ContentTransform {
    return (fadeIn(animationSpec = motion.defaultEffectsSpec()) +
        scaleIn(animationSpec = motion.defaultSpatialSpec(), initialScale = 0.94f)) togetherWith
        (fadeOut(animationSpec = motion.fastEffectsSpec()) +
            scaleOut(animationSpec = motion.fastSpatialSpec(), targetScale = 1.04f))
}

/** Lightweight version for text/status swaps where scale would be distracting. */
fun expressiveFade(motion: MotionScheme): ContentTransform {
    return fadeIn(animationSpec = motion.defaultEffectsSpec()) togetherWith
        fadeOut(animationSpec = motion.fastEffectsSpec())
}

/**
 * Material 3 Expressive shape morphing: corner radius springs between two
 * soft shapes instead of snapping, driven by the theme's spatial spec.
 */
@Composable
fun expressiveMorphShape(active: Boolean, label: String = "shape-morph"): Shape {
    val radius by animateFloatAsState(
        targetValue = if (active) 30f else 14f,
        animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
        label = label
    )
    return RoundedCornerShape(radius.dp)
}
