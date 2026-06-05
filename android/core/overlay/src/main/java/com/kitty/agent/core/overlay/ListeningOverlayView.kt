package com.kitty.agent.core.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Dynamic-island view. Draws a solid black rounded shape that fills its bounds.
 *
 * Two looks, cross-faded by [morph] (0 = compact pill, 1 = expanded card):
 *  - Compact: state label + camera gap + animated indicator (waveform / thinking dots).
 *  - Expanded: a larger card showing the live transcript, wrapped over multiple lines.
 *
 * The host window resizes around this view; [compactSize]/[expandedSize] report the
 * target dimensions and [onMorph] is driven each animation frame.
 *
 * Tappable: a tap (down/up within touch slop) invokes [onTap] so the host can switch
 * the island into typed-command mode. The host window must omit FLAG_NOT_TOUCHABLE.
 */
internal class ListeningOverlayView(
    context: Context,
    initialState: IslandState = IslandState.Listening,
    initialLabel: String = initialState.label,
) : View(context) {

    private var state: IslandState = initialState
    private var label: String = initialLabel.ifBlank { initialState.label }
    private var phase: Float = 0f
    private var morph: Float = 0f

    /** Invoked on a tap so the host can switch the island into typed-command mode. */
    var onTap: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(238, 245, 247, 249)
        textSize = sp(13f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.01f
    }
    private val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.04f
    }
    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(244, 245, 247, 249)
        textSize = sp(16f)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = state.accent
    }

    private val pillRect = RectF()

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

    /** Driven by the window's morph animator. 0 = compact pill, 1 = expanded card. */
    fun onMorph(progress: Float) {
        morph = progress.coerceIn(0f, 1f)
        invalidate()
    }

    /**
     * True when there is real text to show in the expanded card (not the placeholder
     * state label): a live transcript while listening, or a spoken line while speaking.
     */
    fun hasTranscript(): Boolean =
        (state == IslandState.Listening || state == IslandState.Speaking) &&
            label.isNotBlank() && !label.equals(state.label, true)

    /** Compact pill size [w, h] in px for the current label. */
    fun compactSize(): IntArray {
        val labelWidth = labelPaint.measureText(if (hasTranscript()) state.label else label)
        val raw = dp(SIDE_PADDING_DP) + labelWidth + dp(CONTENT_GAP_DP) +
            dp(CAMERA_GAP_DP) + dp(CONTENT_GAP_DP) + indicatorWidthPx() + dp(SIDE_PADDING_DP)
        val w = raw.coerceIn(dp(MIN_WIDTH_DP), dp(MAX_WIDTH_DP)).toInt()
        return intArrayOf(w, dp(COMPACT_HEIGHT_DP).toInt())
    }

    /** Expanded card size [w, h] in px, adaptive to the wrapped transcript. */
    fun expandedSize(): IntArray {
        val screenW = resources.displayMetrics.widthPixels.toFloat()
        val screenH = resources.displayMetrics.heightPixels.toFloat()
        val w = min(screenW - 2f * dp(EXPANDED_EDGE_MARGIN_DP), dp(EXPANDED_MAX_WIDTH_DP))
        val layout = transcriptLayout(w)
        val headerH = headerPaint.fontSpacing + dp(8f)
        val h = dp(EXPANDED_TOP_ZONE_DP) + headerH + layout.height + dp(EXPANDED_BOTTOM_PAD_DP)
        val clamped = h.coerceIn(dp(EXPANDED_MIN_HEIGHT_DP), screenH * 0.55f)
        return intArrayOf(w.toInt(), clamped.toInt())
    }

    private fun transcriptLayout(cardWidth: Float): StaticLayout {
        val textWidth = (cardWidth - 2f * dp(EXPANDED_H_PAD_DP)).toInt().coerceAtLeast(1)
        val text = if (hasTranscript()) label else "…"
        return StaticLayout.Builder
            .obtain(text, 0, text.length, bodyPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setMaxLines(TRANSCRIPT_MAX_LINES)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setLineSpacing(dp(2f), 1f)
            .build()
    }

    private fun indicatorWidthPx(): Float =
        if (state == IslandState.Thinking) {
            DOT_COUNT * (dp(DOT_RADIUS_DP) * 2f) + (DOT_COUNT - 1) * dp(DOT_SPACING_DP)
        } else {
            INDICATOR_BAR_COUNT * dp(BAR_WIDTH_DP) + (INDICATOR_BAR_COUNT - 1) * dp(BAR_SPACING_DP)
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!pulse.isRunning) pulse.start()
    }

    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean {
        val tapListener = onTap ?: return false
        when (event?.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (abs(event.x - downX) <= touchSlop && abs(event.y - downY) <= touchSlop) {
                    tapListener.invoke()
                }
                return true
            }
        }
        return false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w == 0f || h == 0f) return

        val cornerR = lerp(dp(COMPACT_HEIGHT_DP) / 2f, dp(EXPANDED_CORNER_DP), morph)
        pillRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(pillRect, cornerR, cornerR, pillPaint)

        val compactAlpha = (1f - morph / 0.5f).coerceIn(0f, 1f)
        val expandedAlpha = ((morph - 0.5f) / 0.5f).coerceIn(0f, 1f)

        if (compactAlpha > 0f) drawCompact(canvas, w, compactAlpha)
        if (expandedAlpha > 0f) drawExpanded(canvas, w, expandedAlpha)
    }

    private fun drawCompact(canvas: Canvas, w: Float, alpha: Float) {
        // Pinned to the top pill zone so the card appears to unfold beneath it.
        val centerY = dp(COMPACT_HEIGHT_DP) / 2f
        val centerX = w / 2f
        val halfGap = dp(CAMERA_GAP_DP) / 2f
        val a = (alpha * 255).toInt()

        val labelRegionLeft = dp(SIDE_PADDING_DP)
        val labelRegionRight = centerX - halfGap - dp(CONTENT_GAP_DP)
        if (labelRegionRight > labelRegionLeft) {
            val available = labelRegionRight - labelRegionLeft
            val shown = if (hasTranscript()) state.label else label
            val text = TextUtils.ellipsize(shown, labelPaint, available, TextUtils.TruncateAt.END)
                .toString()
            labelPaint.alpha = a
            val baseline = centerY - (labelPaint.descent() + labelPaint.ascent()) / 2f
            canvas.drawText(text, (labelRegionLeft + labelRegionRight) / 2f, baseline, labelPaint)
            labelPaint.alpha = 255
        }

        val indicatorWidth = indicatorWidthPx()
        val regionLeft = centerX + halfGap + dp(CONTENT_GAP_DP)
        val regionRight = w - dp(SIDE_PADDING_DP)
        if (regionRight - regionLeft >= indicatorWidth) {
            val start = (regionLeft + regionRight) / 2f - indicatorWidth / 2f
            barPaint.alpha = a
            if (state == IslandState.Thinking) {
                drawDots(canvas, start, centerY)
            } else {
                drawIndicator(canvas, start, centerY)
            }
            barPaint.alpha = 255
        }
    }

    private fun drawExpanded(canvas: Canvas, w: Float, alpha: Float) {
        val left = dp(EXPANDED_H_PAD_DP)
        var y = dp(EXPANDED_TOP_ZONE_DP)

        headerPaint.color = state.accent
        headerPaint.alpha = (alpha * 255).toInt()
        val headerBaseline = y - headerPaint.ascent()
        canvas.drawText(state.label.uppercase(), left, headerBaseline, headerPaint)
        headerPaint.alpha = 255
        y += headerPaint.fontSpacing + dp(8f)

        val layout = transcriptLayout(w)
        canvas.save()
        canvas.translate(left, y)
        val saved = bodyPaint.alpha
        bodyPaint.alpha = (alpha * 244).toInt()
        layout.draw(canvas)
        bodyPaint.alpha = saved
        canvas.restore()
    }

    private fun drawIndicator(canvas: Canvas, start: Float, centerY: Float) {
        val barWidth = dp(BAR_WIDTH_DP)
        val barSpacing = dp(BAR_SPACING_DP)
        val maxBar = dp(COMPACT_HEIGHT_DP) * 0.5f
        val minBar = dp(3f)
        for (i in 0 until INDICATOR_BAR_COUNT) {
            val phaseOffset = i * 0.22f
            val wave = 0.5f + 0.5f * sin(((phase + phaseOffset) * 2.0 * Math.PI)).toFloat()
            val barHeight = minBar + wave * (maxBar - minBar)
            val x = start + i * (barWidth + barSpacing)
            canvas.drawRoundRect(
                x,
                centerY - barHeight / 2f,
                x + barWidth,
                centerY + barHeight / 2f,
                barWidth / 2f,
                barWidth / 2f,
                barPaint,
            )
        }
    }

    private fun drawDots(canvas: Canvas, start: Float, centerY: Float) {
        val r = dp(DOT_RADIUS_DP)
        val step = r * 2f + dp(DOT_SPACING_DP)
        val baseAlpha = barPaint.alpha
        for (i in 0 until DOT_COUNT) {
            val phaseOffset = i / DOT_COUNT.toFloat()
            val wave = 0.5f + 0.5f * sin(((phase - phaseOffset) * 2.0 * Math.PI)).toFloat()
            val cx = start + r + i * step
            barPaint.alpha = (baseAlpha * (0.35f + 0.65f * wave)).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, centerY, r * (0.62f + 0.38f * wave), barPaint)
        }
        barPaint.alpha = baseAlpha
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        const val SIDE_PADDING_DP = 16f
        const val CONTENT_GAP_DP = 8f
        const val CAMERA_GAP_DP = 92f
        const val MIN_WIDTH_DP = 168f
        const val MAX_WIDTH_DP = 360f
        const val COMPACT_HEIGHT_DP = 38f
        const val INDICATOR_BAR_COUNT = 4
        const val DOT_COUNT = 3
        const val DOT_RADIUS_DP = 2.6f
        const val DOT_SPACING_DP = 4.5f
        const val BAR_WIDTH_DP = 2.4f
        const val BAR_SPACING_DP = 3.2f

        const val EXPANDED_EDGE_MARGIN_DP = 14f
        const val EXPANDED_MAX_WIDTH_DP = 400f
        const val EXPANDED_H_PAD_DP = 20f
        const val EXPANDED_TOP_ZONE_DP = 44f
        const val EXPANDED_BOTTOM_PAD_DP = 20f
        const val EXPANDED_MIN_HEIGHT_DP = 96f
        const val EXPANDED_CORNER_DP = 28f
        const val TRANSCRIPT_MAX_LINES = 5
    }
}
