package com.hubowey.tibetandict.tap

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Small, non-fullscreen result card for live caret lookups. It never dims the
 * screen and does not take focus, so typing in the underlying app continues
 * uninterrupted. Each update restarts the auto-hide timer, whose length comes
 * from the user setting; a touch restarts that delay on release, and holding a
 * finger on the card keeps it open until the finger lifts.
 */
class TapPopupCard(
    context: Context,
    palette: TapPalette,
    title: String,
    private val autoHideMs: () -> Long,
    private val onClose: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val autoHide = Runnable { onClose() }
    private var touching = false
    private val bodyView: TextView

    init {
        // Consume touches so ACTION_UP / ACTION_CANCEL always reach this card;
        // without a consumer the sequence ended at ACTION_DOWN and touching
        // stayed true, so the popup never auto-hid again after a tap.
        isClickable = true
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
            setLineSpacing(3f * density, 1f)
        }
        val maxBodyHeight = (resources.displayMetrics.heightPixels * 0.55f).toInt()
        card.addView(object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                if (measuredHeight > maxBodyHeight) {
                    setMeasuredDimension(measuredWidth, maxBodyHeight)
                }
            }
        }.apply {
            addView(bodyView, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }, LinearLayout.LayoutParams(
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
        restartAutoHide()
    }

    /** 0 ms from the setting means "keep open": no timer is scheduled at all. */
    private fun restartAutoHide() {
        handler.removeCallbacks(autoHide)
        if (touching) return
        val delay = autoHideMs()
        if (delay > 0L) handler.postDelayed(autoHide, delay)
    }

    /**
     * Track the whole touch sequence regardless of which child consumes it.
     * Holding the finger down cancels the pending hide; releasing restarts the
     * configured delay from that moment, so every tap gives a fresh window.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                handler.removeCallbacks(autoHide)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                restartAutoHide()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(autoHide)
        super.onDetachedFromWindow()
    }
}
