package com.kitty.agent.core.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/**
 * Aurora-style listening overlay.
 *
 * Renders soft pulsing gradient glows along the bottom and side edges of the screen,
 * plus a centered "Listening…" pill near the bottom. The view is touch-transparent —
 * the host window must also use FLAG_NOT_TOUCHABLE.
 */
internal class ListeningOverlayView(
    context: Context,
    initialCaption: String = "Listening…",
) : View(context) {

    private var captionText: String = initialCaption

    fun setCaption(text: String) {
        captionText = text
        invalidate()
    }


    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 30, 24, 38)
    }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(80, 200, 180, 255)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 255, 255, 255)
        textSize = sp(15f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.04f
    }
    private val pillRect = RectF()

    private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    private var phase: Float = 0f

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!pulse.isRunning) pulse.start()
    }

    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(w, h)
    }

    private var bottomShader: Shader? = null
    private var leftShader: Shader? = null
    private var rightShader: Shader? = null

    private fun rebuildShaders(w: Int, h: Int) {
        if (w == 0 || h == 0) return

        val pink = Color.argb(220, 255, 105, 200)
        val violet = Color.argb(220, 170, 90, 255)
        val transparent = Color.argb(0, 255, 105, 200)

        bottomShader = LinearGradient(
            0f, h.toFloat(), 0f, h * 0.55f,
            intArrayOf(violet, pink, transparent),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        leftShader = LinearGradient(
            0f, h.toFloat(), w * 0.18f, h * 0.45f,
            intArrayOf(pink, transparent),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        rightShader = LinearGradient(
            w.toFloat(), h.toFloat(), w * 0.82f, h * 0.45f,
            intArrayOf(violet, transparent),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w == 0f || h == 0f) return

        val breath = 0.55f + 0.45f * sin(phase * 2 * Math.PI).toFloat() * 0.5f + 0.225f
        val lateralBreath = 0.4f + 0.6f * sin((phase + 0.33f) * 2 * Math.PI).toFloat() * 0.5f + 0.3f

        // Bottom aurora glow.
        bottomShader?.let { shader ->
            edgePaint.shader = shader
            edgePaint.alpha = (255 * breath).toInt().coerceIn(40, 255)
            canvas.drawRect(0f, h * 0.5f, w, h, edgePaint)
        }

        // Left streak.
        leftShader?.let { shader ->
            edgePaint.shader = shader
            edgePaint.alpha = (200 * lateralBreath).toInt().coerceIn(30, 220)
            canvas.drawRect(0f, h * 0.4f, w * 0.35f, h, edgePaint)
        }

        // Right streak.
        rightShader?.let { shader ->
            edgePaint.shader = shader
            edgePaint.alpha = (200 * lateralBreath).toInt().coerceIn(30, 220)
            canvas.drawRect(w * 0.65f, h * 0.4f, w, h, edgePaint)
        }

        edgePaint.shader = null
        drawPill(canvas, w, h)
    }

    private fun drawPill(canvas: Canvas, w: Float, h: Float) {
        val maxPillWidth = w - dp(40f)
        val maxTextWidth = maxPillWidth - dp(40f)
        val display = ellipsize(captionText, maxTextWidth)
        val pillWidth = (textPaint.measureText(display) + dp(40f)).coerceAtMost(maxPillWidth)
        val pillHeight = dp(38f)
        val cx = w / 2f
        val cy = h - dp(120f)

        pillRect.set(
            cx - pillWidth / 2f,
            cy - pillHeight / 2f,
            cx + pillWidth / 2f,
            cy + pillHeight / 2f,
        )
        val radius = pillHeight / 2f
        canvas.drawRoundRect(pillRect, radius, radius, pillPaint)
        canvas.drawRoundRect(pillRect, radius, radius, pillBorderPaint)

        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(display, cx, baseline, textPaint)
    }

    private fun ellipsize(text: String, maxWidth: Float): String {
        if (textPaint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val ellipsisWidth = textPaint.measureText(ellipsis)
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            val candidate = text.substring(0, mid)
            if (textPaint.measureText(candidate) + ellipsisWidth <= maxWidth) lo = mid else hi = mid - 1
        }
        return text.substring(0, lo).trimEnd() + ellipsis
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}
