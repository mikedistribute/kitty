package com.kitty.agent.core.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.animation.LinearInterpolator
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Dynamic-island overlay. Renders a single black bar glued to the top edge of the screen
 * with a rectangular notch carved out around the camera cutout. Wings on either side
 * carry the state label and an animated audio-bar indicator.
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
        color = Color.BLACK
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(238, 245, 247, 249)
        textSize = sp(13f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.RIGHT
        letterSpacing = 0.01f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = state.accent
    }

    private val pillPath = Path()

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
        requestApplyInsets()
    }

    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        invalidate()
        return super.onApplyWindowInsets(insets)
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        if (w == 0f) return

        val cutout = cutoutBounds(w)
        val pillBottom = max(cutout.bottom + dp(8f), dp(34f))
        val innerR = min(cutout.height / 2f, dp(12f))
        val outerR = dp(18f)

        val wingWidth = dp(WING_WIDTH_DP)
        val pillLeft = max(cutout.left - wingWidth, 0f)
        val pillRight = min(cutout.right + wingWidth, w)

        buildIslandPath(pillLeft, pillRight, pillBottom, cutout, innerR, outerR)
        canvas.drawPath(pillPath, pillPaint)

        drawLabel(canvas, pillLeft, cutout, pillBottom)
        drawIndicator(canvas, pillRight, cutout, pillBottom)
    }

    /**
     * Trace the dynamic island clockwise from (pillLeft, 0): top edge → down cutout left wall →
     * across cutout bottom (with inner-corner curls) → up cutout right wall → top edge →
     * rounded outer bottom-right → bottom edge → rounded outer bottom-left.
     */
    private fun buildIslandPath(
        pillLeft: Float,
        pillRight: Float,
        pillBottom: Float,
        cutout: CutoutBounds,
        innerR: Float,
        outerR: Float,
    ) {
        val cl = cutout.left
        val cr = cutout.right
        val cb = cutout.bottom
        pillPath.reset()
        pillPath.moveTo(pillLeft, 0f)
        pillPath.lineTo(cl, 0f)
        pillPath.lineTo(cl, cb - innerR)
        pillPath.quadTo(cl, cb, cl + innerR, cb)
        pillPath.lineTo(cr - innerR, cb)
        pillPath.quadTo(cr, cb, cr, cb - innerR)
        pillPath.lineTo(cr, 0f)
        pillPath.lineTo(pillRight, 0f)
        pillPath.lineTo(pillRight, pillBottom - outerR)
        pillPath.quadTo(pillRight, pillBottom, pillRight - outerR, pillBottom)
        pillPath.lineTo(pillLeft + outerR, pillBottom)
        pillPath.quadTo(pillLeft, pillBottom, pillLeft, pillBottom - outerR)
        pillPath.close()
    }

    private fun drawLabel(canvas: Canvas, pillLeft: Float, cutout: CutoutBounds, pillBottom: Float) {
        val wingRight = cutout.left - dp(6f)
        val available = wingRight - (pillLeft + dp(8f))
        if (available <= 0f) return
        val ellipsized = TextUtils.ellipsize(
            label,
            labelPaint,
            available,
            TextUtils.TruncateAt.END,
        ).toString()
        val centerY = pillBottom / 2f
        val baseline = centerY - (labelPaint.descent() + labelPaint.ascent()) / 2f
        canvas.drawText(ellipsized, wingRight, baseline, labelPaint)
    }

    private fun drawIndicator(canvas: Canvas, pillRight: Float, cutout: CutoutBounds, pillBottom: Float) {
        val barCount = 4
        val barWidth = dp(2.2f)
        val barSpacing = dp(2.8f)
        val left = cutout.right + dp(8f)
        val totalWidth = barCount * barWidth + (barCount - 1) * barSpacing
        if (left + totalWidth > pillRight - dp(6f)) return
        val centerY = pillBottom / 2f
        val maxBar = pillBottom * 0.55f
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
    }

    /**
     * Cutout in this view's coordinate space. With LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
     * the window spans the cutout area, so [WindowInsets.getDisplayCutout] gives coords that
     * land where we draw. Falls back to a centered synthetic gap on devices without a cutout.
     */
    private fun cutoutBounds(viewWidth: Float): CutoutBounds {
        val cutout = rootWindowInsets?.displayCutout
        val rect = cutout?.boundingRects?.firstOrNull { it.width() > 0 }
        if (rect != null) {
            Log.d(TAG, "cutout bounds=$rect viewWidth=$viewWidth")
            return CutoutBounds(
                left = rect.left.toFloat(),
                right = rect.right.toFloat(),
                bottom = rect.bottom.toFloat(),
                height = rect.height().toFloat(),
            )
        }
        val fallbackWidth = dp(FALLBACK_CUTOUT_WIDTH)
        val fallbackHeight = dp(FALLBACK_CUTOUT_HEIGHT)
        val cx = viewWidth / 2f
        return CutoutBounds(
            left = cx - fallbackWidth / 2f,
            right = cx + fallbackWidth / 2f,
            bottom = fallbackHeight,
            height = fallbackHeight,
        )
    }

    private data class CutoutBounds(
        val left: Float,
        val right: Float,
        val bottom: Float,
        val height: Float,
    )

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        const val TAG = "ListeningOverlayView"
        const val FALLBACK_CUTOUT_WIDTH = 90f
        const val FALLBACK_CUTOUT_HEIGHT = 28f
        // Width of each wing past the cutout — keeps the pill compact (~25-30% screen width).
        const val WING_WIDTH_DP = 84f
    }
}
