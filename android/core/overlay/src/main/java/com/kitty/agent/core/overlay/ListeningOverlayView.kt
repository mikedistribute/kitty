package com.kitty.agent.core.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Dynamic-island overlay rendered as two black pills that hug the camera cutout.
 * Left pill carries the state label; right pill carries the animated indicator.
 *
 * Touch-transparent: the host window must also use FLAG_NOT_TOUCHABLE.
 */
internal class ListeningOverlayView(
    context: Context,
    initialState: IslandState = IslandState.Listening,
    initialLabel: String = initialState.label,
) : View(context) {

    private var state: IslandState = initialState
    private var label: String = initialLabel.ifBlank { initialState.label }
    private var phase: Float = 0f

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(252, 4, 5, 8)
    }
    private val pillEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.7f)
        color = Color.argb(36, 255, 255, 255)
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(238, 245, 247, 249)
        textSize = sp(13f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
        letterSpacing = 0.01f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = state.accent
    }

    private val leftPath = Path()
    private val rightPath = Path()
    private val leftRect = RectF()
    private val rightRect = RectF()

    private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    fun setState(newState: IslandState, newLabel: String? = null) {
        state = newState
        label = (newLabel ?: newState.label).ifBlank { newState.label }
        barPaint.color = newState.accent
        invalidate()
    }

    fun setLabel(text: String) {
        label = text.ifBlank { state.label }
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

        val notch = notchBounds(w)
        val pillHeight = max(notch.height, dp(32f))
        val pillTop = 0f
        val pillBottom = pillTop + pillHeight
        val outerRadius = dp(4f)
        val innerRadius = pillHeight / 2f

        // Left pill: full-bleed at left edge, curved at the right (toward cutout).
        leftRect.set(0f, pillTop, max(notch.left, dp(72f)), pillBottom)
        drawPill(canvas, leftRect, leftPath, outerLeftRadius = outerRadius, innerRadius = innerRadius)
        drawLabel(canvas, leftRect)

        // Right pill: curved on the left (toward cutout), full-bleed at right edge.
        rightRect.set(min(notch.right, w - dp(72f)), pillTop, w, pillBottom)
        drawPill(canvas, rightRect, rightPath, outerLeftRadius = outerRadius, innerRadius = innerRadius, mirrored = true)
        drawIndicator(canvas, rightRect)
    }

    private fun drawPill(
        canvas: Canvas,
        rect: RectF,
        path: Path,
        outerLeftRadius: Float,
        innerRadius: Float,
        mirrored: Boolean = false,
    ) {
        path.reset()
        // Build a shape whose top edge is flat against the screen and whose bottom
        // sweeps inward, with a strong rounded corner facing the cutout.
        if (!mirrored) {
            // Left pill — rounded bottom-right corner (toward cutout).
            path.moveTo(rect.left, rect.top)
            path.lineTo(rect.right - innerRadius, rect.top)
            path.quadTo(rect.right, rect.top, rect.right, rect.top + innerRadius)
            path.lineTo(rect.right, rect.bottom - innerRadius)
            path.quadTo(rect.right, rect.bottom, rect.right - innerRadius, rect.bottom)
            path.lineTo(rect.left + outerLeftRadius, rect.bottom)
            path.quadTo(rect.left, rect.bottom, rect.left, rect.bottom - outerLeftRadius)
            path.lineTo(rect.left, rect.top)
        } else {
            // Right pill — mirror.
            path.moveTo(rect.right, rect.top)
            path.lineTo(rect.left + innerRadius, rect.top)
            path.quadTo(rect.left, rect.top, rect.left, rect.top + innerRadius)
            path.lineTo(rect.left, rect.bottom - innerRadius)
            path.quadTo(rect.left, rect.bottom, rect.left + innerRadius, rect.bottom)
            path.lineTo(rect.right - outerLeftRadius, rect.bottom)
            path.quadTo(rect.right, rect.bottom, rect.right, rect.bottom - outerLeftRadius)
            path.lineTo(rect.right, rect.top)
        }
        path.close()
        canvas.drawPath(path, pillPaint)
        canvas.drawPath(path, pillEdgePaint)
    }

    private fun drawLabel(canvas: Canvas, rect: RectF) {
        val text = TextUtils.ellipsize(
            label,
            labelPaint,
            rect.width() - dp(24f),
            TextUtils.TruncateAt.END,
        ).toString()
        val baseline = rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2f
        // Right-align the label so it sits close to the camera cutout (matches reference).
        labelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(text, rect.right - dp(14f), baseline, labelPaint)
    }

    private fun drawIndicator(canvas: Canvas, rect: RectF) {
        val barCount = 4
        val barWidth = dp(2.4f)
        val barSpacing = dp(3.2f)
        val totalWidth = barCount * barWidth + (barCount - 1) * barSpacing
        val left = rect.left + dp(14f)
        val centerY = rect.centerY()
        val maxBar = rect.height() * 0.55f
        val minBar = dp(3f)

        for (i in 0 until barCount) {
            val phaseOffset = i * 0.22f
            val wave = 0.5f + 0.5f * sin(((phase + phaseOffset) * 2.0 * Math.PI)).toFloat()
            val barHeight = minBar + wave * (maxBar - minBar)
            val x = left + i * (barWidth + barSpacing)
            val top = centerY - barHeight / 2f
            val bottom = centerY + barHeight / 2f
            canvas.drawRoundRect(
                x,
                top,
                x + barWidth,
                bottom,
                barWidth / 2f,
                barWidth / 2f,
                barPaint,
            )
        }

        // Approximate width used (totalWidth + leading inset) — kept for future hit testing.
        @Suppress("UNUSED_VARIABLE")
        val usedWidth = totalWidth + dp(14f)
    }

    /**
     * Returns the cutout bounds in this view's coordinate space. Falls back to a centered
     * "fake notch" gap of [FALLBACK_CUTOUT_WIDTH] dp when the device reports no cutout.
     */
    private fun notchBounds(viewWidth: Float): CutoutBounds {
        val insets = rootWindowInsets
        val cutout = insets?.displayCutout
        if (cutout != null) {
            val rects = cutout.boundingRects
            val rect = rects.firstOrNull()
            if (rect != null && rect.width() > 0) {
                return CutoutBounds(
                    left = rect.left.toFloat(),
                    right = rect.right.toFloat(),
                    height = rect.height().toFloat(),
                )
            }
        }
        val fallbackWidth = dp(FALLBACK_CUTOUT_WIDTH)
        val fallbackHeight = dp(FALLBACK_CUTOUT_HEIGHT)
        val cx = viewWidth / 2f
        return CutoutBounds(
            left = cx - fallbackWidth / 2f,
            right = cx + fallbackWidth / 2f,
            height = fallbackHeight,
        )
    }

    private data class CutoutBounds(val left: Float, val right: Float, val height: Float)

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        const val FALLBACK_CUTOUT_WIDTH = 96f
        const val FALLBACK_CUTOUT_HEIGHT = 28f
    }
}
