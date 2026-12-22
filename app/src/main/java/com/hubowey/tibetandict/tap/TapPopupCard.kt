package com.hubowey.tibetandict.tap

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Small, non-fullscreen result card for live caret lookups. It never dims the
 * screen and does not take focus, so typing in the underlying app continues
 * uninterrupted. Each update restarts a short auto-hide timer.
 */
class TapPopupCard(
    context: Context,
    palette: TapPalette,
    title: String,
    private val onClose: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val autoHide = Runnable { onClose() }
    private val bodyView: TextView

    init {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.card)
                cornerRadius = 20f * density
                setStroke((1 * density).toInt(), palette.accentBorder)
            }
            elevation = 12f * density
            val pad = (16 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = title
            setTextColor(palette.accent)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = context.getString(android.R.string.cancel)
            setTextColor(palette.accent)
            textSize = 12f
            val hp = (12 * density).toInt()
            val vp = (6 * density).toInt()
            setPadding(hp, vp, hp, vp)
            background = GradientDrawable().apply {
                setColor(palette.accentContainer)
                cornerRadius = 14f * density
            }
            setOnClickListener { onClose() }
        })
        card.addView(header)
        card.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (8 * density).toInt()
            )
        })

        bodyView = TextView(context).apply {
            setTextColor(palette.onCard)
            textSize = 14f
            maxLines = 10
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(3f * density, 1f)
        }
        card.addView(bodyView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val margin = (16 * density).toInt()
        val width = minOf(
            (320 * density).toInt(),
            resources.displayMetrics.widthPixels - margin * 2
        )
        val lp = LayoutParams(width, LayoutParams.WRAP_CONTENT)
        lp.setMargins(margin, margin, margin, margin)
        addView(card, lp)
    }

    fun setBody(text: String) {
        bodyView.text = text
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, AUTO_HIDE_MS)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(autoHide)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val AUTO_HIDE_MS = 5000L
    }
}
