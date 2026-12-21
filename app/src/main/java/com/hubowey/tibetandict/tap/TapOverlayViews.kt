package com.hubowey.tibetandict.tap

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A readable text node and its screen-space bounds from the accessibility tree. */
data class TextNode(val text: String, val bounds: Rect)

/**
 * Platform-view palette mirroring the Compose theme, because an
 * AccessibilityService has no Compose host. Light/dark values are aligned
 * with the M3 Expressive colors in ui/theme/Theme.kt.
 */
data class TapPalette(
    val card: Int,
    val onCard: Int,
    val muted: Int,
    val accent: Int,
    val bubble: Int,
    val bubbleOn: Int,
    val hotzoneFill: Int,
    val hotzoneStroke: Int,
    val hintBar: Int,
    val hintText: Int,
    val scrim: Int
)

fun tapPalette(context: Context): TapPalette {
    val night = (context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    return if (night) {
        TapPalette(
            card = 0xFF333137.toInt(),
            onCard = 0xFFE6E1E5.toInt(),
            muted = 0xFFCAC4D0.toInt(),
            accent = 0xFFD0BCFF.toInt(),
            bubble = 0xFFD0BCFF.toInt(),
            bubbleOn = 0xFF381E72.toInt(),
            hotzoneFill = 0x33D0BCFF,
            hotzoneStroke = 0xFFD0BCFF.toInt(),
            hintBar = 0xF24A4458.toInt(),
            hintText = 0xFFFFFFFF.toInt(),
            scrim = 0x66000000
        )
    } else {
        TapPalette(
            card = 0xFFECE6F0.toInt(),
            onCard = 0xFF1C1B1F.toInt(),
            muted = 0xFF49454F.toInt(),
            accent = 0xFF6750A4.toInt(),
            bubble = 0xFF6750A4.toInt(),
            bubbleOn = 0xFFFFFFFF.toInt(),
            hotzoneFill = 0x336750A4,
            hotzoneStroke = 0xFF6750A4.toInt(),
            hintBar = 0xF2EADDFF.toInt(),
            hintText = 0xFF21005D.toInt(),
            scrim = 0x55000000
        )
    }
}

/**
 * One-shot full-screen overlay that turns every captured text node into a
 * tappable hotzone. The smallest rect containing the touch wins, since
 * accessibility trees are deeply nested and bounds frequently overlap.
 */
class HotzoneOverlay(
    context: Context,
    private val nodes: List<TextNode>,
    palette: TapPalette,
    private val hint: String,
    private val onPick: (String) -> Unit,
    private val onCancel: () -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private val corner = 10f * density
    private val hintRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = palette.hotzoneFill
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = palette.hotzoneStroke
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = palette.hintBar
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
        color = palette.hintText
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (node in nodes) {
            val r = RectF(node.bounds)
            canvas.drawRoundRect(r, corner, corner, fillPaint)
            canvas.drawRoundRect(r, corner, corner, strokePaint)
        }
        val barWidth = hintPaint.measureText(hint) + 36f * density
        val left = (width - barWidth) / 2f
        val top = 36f * density
        hintRect.set(left, top, left + barWidth, top + 40f * density)
        canvas.drawRoundRect(hintRect, 20f * density, 20f * density, barPaint)
        canvas.drawText(hint, width / 2f, top + 26f * density, hintPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            val hit = smallestContaining(event.x.toInt(), event.y.toInt())
            if (hit == null) onCancel() else onPick(hit.text)
        }
        return true
    }

    private fun smallestContaining(x: Int, y: Int): TextNode? {
        var best: TextNode? = null
        var bestArea = Long.MAX_VALUE
        for (node in nodes) {
            val r = node.bounds
            if (x < r.left || x > r.right || y < r.top || y > r.bottom) continue
            val area = r.width().toLong() * r.height().toLong()
            if (area < bestArea) {
                bestArea = area
                best = node
            }
        }
        return best
    }
}

/**
 * Full-screen dim scrim with a centered result card. Tapping the scrim
 * dismisses it; the card itself consumes its own touches.
 */
class TapResultCard(
    context: Context,
    private val palette: TapPalette,
    title: String,
    initialBody: String,
    private val onClose: () -> Unit,
    private val onCopy: (String) -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val bodyView: TextView
    private val card: LinearLayout
    private var latestBody = initialBody

    init {
        setBackgroundColor(palette.scrim)
        setOnClickListener { onClose() }

        card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.card)
                cornerRadius = 28f * density
            }
            elevation = 16f * density
            val pad = (20 * density).toInt()
            setPadding(pad, pad, pad, pad)
            setOnClickListener { /* consume so only the scrim dismisses */ }
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = title
            setTextColor(palette.accent)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(actionButton(context.getString(android.R.string.cancel)) { onClose() })
        card.addView(header)
        card.addView(spacerView(context, (12 * density).toInt()))

        bodyView = TextView(context).apply {
            text = initialBody
            setTextColor(palette.onCard)
            textSize = 15f
            setLineSpacing(4f * density, 1f)
        }
        val scroll = ScrollView(context).apply {
            addView(
                bodyView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val metrics = resources.displayMetrics
        val scrollHeight = minOf((300 * density).toInt(), (metrics.heightPixels * 0.55f).toInt())
        card.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, scrollHeight
        ))
        card.addView(spacerView(context, (14 * density).toInt()))
        card.addView(actionButton(context.getString(android.R.string.copy)) { onCopy(latestBody) })

        // Keep the card inside narrow screens instead of clipping a fixed
        // 340dp width on small phones and in split-screen windows.
        val margin = (24 * density).toInt()
        val cardWidth = minOf((340 * density).toInt(), metrics.widthPixels - margin * 2)
        val lp = FrameLayout.LayoutParams(
            cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        )
        lp.setMargins(margin, margin, margin, margin)
        addView(card, lp)
    }

    private fun actionButton(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(palette.accent)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(palette.hotzoneFill)
                cornerRadius = 18f * density
            }
            val hp = (14 * density).toInt()
            val vp = (8 * density).toInt()
            setPadding(hp, vp, hp, vp)
            setOnClickListener { onClick() }
        }

    private fun spacerView(ctx: Context, height: Int): View =
        View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height)
        }

    fun setBody(text: String) {
        latestBody = text
        bodyView.text = text
    }

    /** Spring-like entrance consistent with the Expressive motion scheme. */
    fun animateIn() {
        card.alpha = 0f
        card.scaleX = 0.88f
        card.scaleY = 0.88f
        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(320L)
            .setInterpolator(OvershootInterpolator(0.85f))
            .start()
    }
}
