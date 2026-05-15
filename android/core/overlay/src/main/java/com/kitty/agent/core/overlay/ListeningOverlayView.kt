package com.kitty.agent.core.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextUtils
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/**
 * Dynamic-island-style listening overlay.
 *
 * Renders a compact, touch-transparent black capsule at the top of the screen with
 * a live STT caption. The host window must also use FLAG_NOT_TOUCHABLE.
 */
internal class ListeningOverlayView(
    context: Context,
    initialCaption: String = "Listening…",
) : View(context) {

    private var captionText: String = initialCaption.ifBlank { "Listening…" }
    private var phase: Float = 0f

    private val islandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(246, 3, 4, 7)
    }
    private val islandHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.8f)
        color = Color.argb(42, 255, 255, 255)
    }
    private val leadingWellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
    }
    private val playPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(38, 232, 224)
        style = Paint.Style.FILL
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(38, 232, 224)
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 238, 246, 246)
        textSize = sp(14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
        letterSpacing = 0f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(38, 232, 224)
        textSize = sp(15f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
        letterSpacing = 0f
    }

    private val islandRect = RectF()
    private val leadingWellRect = RectF()
    private val playPath = Path()

    private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    fun setCaption(text: String) {
        captionText = text.ifBlank { "Listening…" }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!pulse.isRunning) pulse.start()
    }

    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        if (w == 0f) return
        drawIsland(canvas, w)
    }

    private fun drawIsland(canvas: Canvas, screenWidth: Float) {
        val margin = dp(16f)
        val minIslandWidth = dp(126f)
        val maxIslandWidth = (screenWidth - margin * 2f).coerceAtLeast(minIslandWidth)
        val reservedWidth = dp(82f)
        val maxTextWidth = maxIslandWidth - reservedWidth
        val singleLineTextWidth = textPaint.measureText(captionText)
        val wrapsText = singleLineTextWidth > maxTextWidth
        val desiredWidth = singleLineTextWidth + reservedWidth
        val islandWidth = desiredWidth.coerceIn(minIslandWidth, maxIslandWidth)
        val textWidth = (islandWidth - reservedWidth).coerceAtLeast(dp(32f)).toInt()
        val textLayout = wrappedTextLayout(captionText, textWidth)
        val islandHeight = if (wrapsText) {
            (textLayout.height + dp(18f)).coerceAtLeast(dp(54f))
        } else {
            dp(38f)
        }
        val cx = screenWidth / 2f
        val cy = statusBarInset() + islandHeight / 2f + dp(2f)

        islandRect.set(
            cx - islandWidth / 2f,
            cy - islandHeight / 2f,
            cx + islandWidth / 2f,
            cy + islandHeight / 2f,
        )
        val radius = islandHeight / 2f
        canvas.drawRoundRect(islandRect, radius, radius, islandPaint)
        canvas.drawRoundRect(islandRect, radius, radius, islandHighlightPaint)

        val wellSize = dp(28f)
        leadingWellRect.set(
            islandRect.left + dp(7f),
            cy - wellSize / 2f,
            islandRect.left + dp(7f) + wellSize,
            cy + wellSize / 2f,
        )
        canvas.drawRoundRect(leadingWellRect, wellSize / 2f, wellSize / 2f, leadingWellPaint)
        drawPlayGlyph(canvas, leadingWellRect.centerX(), cy)
        drawPulse(canvas, islandRect.left + dp(46f), cy)

        val textLeft = islandRect.left + dp(58f)
        val textTop = if (wrapsText) {
            cy - textLayout.height / 2f
        } else {
            cy - textLayout.height / 2f
        }
        canvas.save()
        canvas.translate(textLeft, textTop)
        textLayout.draw(canvas)
        canvas.restore()

        if (isListeningCaption(captionText)) {
            val baseline = cy - (hintPaint.descent() + hintPaint.ascent()) / 2f
            canvas.drawText("1", islandRect.right - dp(14f), baseline, hintPaint)
        }
    }

    private fun drawPlayGlyph(canvas: Canvas, cx: Float, cy: Float) {
        playPath.reset()
        playPath.moveTo(cx - dp(3f), cy - dp(6f))
        playPath.lineTo(cx - dp(3f), cy + dp(6f))
        playPath.lineTo(cx + dp(7f), cy)
        playPath.close()
        canvas.drawPath(playPath, playPaint)
    }

    private fun drawPulse(canvas: Canvas, cx: Float, cy: Float) {
        val breath = 0.5f + 0.5f * sin(phase * 2 * Math.PI).toFloat()
        pulsePaint.alpha = (125 + 90 * breath).toInt().coerceIn(80, 230)
        canvas.drawCircle(cx, cy, dp(3.5f + breath * 1.5f), pulsePaint)
        pulsePaint.alpha = (35 + 35 * breath).toInt().coerceIn(20, 85)
        canvas.drawCircle(cx, cy, dp(9f + breath * 3f), pulsePaint)
        pulsePaint.alpha = 255
    }

    private fun wrappedTextLayout(text: String, width: Int): StaticLayout =
        StaticLayout.Builder
            .obtain(text, 0, text.length, textPaint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(dp(1f), 1f)
            .setMaxLines(MAX_TRANSCRIPT_LINES)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

    private fun isListeningCaption(text: String): Boolean =
        text.equals("Listening…", ignoreCase = true) || text.equals("Listening...", ignoreCase = true)

    private fun statusBarInset(): Float {
        val insets = rootWindowInsets ?: return dp(8f)
        @Suppress("DEPRECATION")
        return insets.systemWindowInsetTop.toFloat().coerceAtLeast(dp(8f))
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        const val MAX_TRANSCRIPT_LINES = 3
    }
}
