package com.kitty.agent.core.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.hypot

internal class TouchVisualizationOverlayView(
    context: Context,
) : View(context) {
    private val activeGestures = mutableListOf<GestureVisual>()
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(62, 166, 255)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.argb(230, 220, 244, 255)
    }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = FRAME_ANIMATOR_DURATION_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            pruneFinishedGestures()
            invalidate()
        }
    }

    fun addTap(x: Float, y: Float) {
        activeGestures += GestureVisual(
            startX = x,
            startY = y,
            endX = x,
            endY = y,
            startedAtMs = SystemClock.uptimeMillis(),
            durationMs = TAP_DURATION_MS,
            fadeMs = TAP_FADE_MS,
            mode = GestureMode.Tap,
        )
        ensureAnimator()
        invalidate()
    }

    fun addLongPress(x: Float, y: Float) {
        activeGestures += GestureVisual(
            startX = x,
            startY = y,
            endX = x,
            endY = y,
            startedAtMs = SystemClock.uptimeMillis(),
            durationMs = LONG_PRESS_DURATION_MS,
            fadeMs = TAP_FADE_MS,
            mode = GestureMode.LongPress,
        )
        ensureAnimator()
        invalidate()
    }

    fun addSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
        activeGestures += GestureVisual(
            startX = startX,
            startY = startY,
            endX = endX,
            endY = endY,
            startedAtMs = SystemClock.uptimeMillis(),
            durationMs = durationMs.coerceAtLeast(1L),
            fadeMs = SWIPE_FADE_MS,
            mode = GestureMode.Swipe,
        )
        ensureAnimator()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureAnimator()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        activeGestures.clear()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        activeGestures.forEach { gesture ->
            when (gesture.mode) {
                GestureMode.Swipe -> drawSwipe(canvas, gesture, now)
                GestureMode.Tap,
                GestureMode.LongPress,
                -> drawTap(canvas, gesture, now)
            }
        }
    }

    private fun drawTap(canvas: Canvas, gesture: GestureVisual, now: Long) {
        val elapsed = (now - gesture.startedAtMs).coerceAtLeast(0L)
        val progress = (elapsed.toFloat() / gesture.durationMs).coerceIn(0f, 1f)
        val fade = gesture.fadeAlpha(now)
        val radius = if (gesture.mode == GestureMode.LongPress) {
            dp(19f + 5f * progress)
        } else {
            dp(13f + 9f * progress)
        }
        val pulseRadius = radius + dp(18f * progress)

        drawGlow(canvas, gesture.startX, gesture.startY, radius * 2.4f, fade)
        ringPaint.alpha = (170 * fade * (1f - progress * 0.55f)).toInt().coerceIn(0, 180)
        ringPaint.strokeWidth = dp(2f)
        canvas.drawCircle(gesture.startX, gesture.startY, pulseRadius, ringPaint)
        dotPaint.alpha = (235 * fade).toInt().coerceIn(0, 255)
        canvas.drawCircle(gesture.startX, gesture.startY, radius, dotPaint)
    }

    private fun drawSwipe(canvas: Canvas, gesture: GestureVisual, now: Long) {
        val elapsed = (now - gesture.startedAtMs).coerceAtLeast(0L)
        val progress = (elapsed.toFloat() / gesture.durationMs).coerceIn(0f, 1f)
        val fade = gesture.fadeAlpha(now)
        val headX = lerp(gesture.startX, gesture.endX, progress)
        val headY = lerp(gesture.startY, gesture.endY, progress)
        val distance = hypot((gesture.endX - gesture.startX).toDouble(), (gesture.endY - gesture.startY).toDouble()).toFloat()
        val tailLengthFraction = if (distance <= 1f) 0f else (dp(170f) / distance).coerceIn(0.16f, 0.42f)

        repeat(TRAIL_SEGMENTS) { index ->
            val segmentEnd = progress - tailLengthFraction * index / TRAIL_SEGMENTS
            val segmentStart = progress - tailLengthFraction * (index + 1) / TRAIL_SEGMENTS
            if (segmentEnd <= 0f) return@repeat
            val from = segmentStart.coerceIn(0f, 1f)
            val to = segmentEnd.coerceIn(0f, 1f)
            if (to <= from) return@repeat

            val alpha = (180 * fade * (1f - index / TRAIL_SEGMENTS.toFloat())).toInt().coerceIn(0, 180)
            trailPaint.color = Color.argb(alpha, 68, 172, 255)
            trailPaint.strokeWidth = dp(17f - index * 1.6f).coerceAtLeast(dp(5f))
            canvas.drawLine(
                lerp(gesture.startX, gesture.endX, from),
                lerp(gesture.startY, gesture.endY, from),
                lerp(gesture.startX, gesture.endX, to),
                lerp(gesture.startY, gesture.endY, to),
                trailPaint,
            )
        }

        drawGlow(canvas, headX, headY, dp(42f), fade)
        ringPaint.alpha = (210 * fade).toInt().coerceIn(0, 230)
        ringPaint.strokeWidth = dp(2f)
        canvas.drawCircle(headX, headY, dp(17f), ringPaint)
        dotPaint.alpha = (245 * fade).toInt().coerceIn(0, 255)
        canvas.drawCircle(headX, headY, dp(10f), dotPaint)
    }

    private fun drawGlow(canvas: Canvas, x: Float, y: Float, radius: Float, alpha: Float) {
        glowPaint.shader = RadialGradient(
            x,
            y,
            radius,
            intArrayOf(
                Color.argb((120 * alpha).toInt().coerceIn(0, 120), 0, 135, 255),
                Color.argb((42 * alpha).toInt().coerceIn(0, 42), 70, 210, 255),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(x, y, radius, glowPaint)
        glowPaint.shader = null
    }

    private fun pruneFinishedGestures() {
        val now = SystemClock.uptimeMillis()
        activeGestures.removeAll { now - it.startedAtMs > it.durationMs + it.fadeMs }
        if (activeGestures.isEmpty()) animator.cancel()
    }

    private fun ensureAnimator() {
        if (isAttachedToWindow && !animator.isStarted) animator.start()
    }

    private fun GestureVisual.fadeAlpha(now: Long): Float {
        val elapsed = (now - startedAtMs).coerceAtLeast(0L)
        if (elapsed <= durationMs) return 1f
        return (1f - (elapsed - durationMs).toFloat() / fadeMs).coerceIn(0f, 1f)
    }

    private fun lerp(start: Float, end: Float, progress: Float): Float =
        start + (end - start) * progress

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private data class GestureVisual(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val startedAtMs: Long,
        val durationMs: Long,
        val fadeMs: Long,
        val mode: GestureMode,
    )

    private enum class GestureMode {
        Tap,
        LongPress,
        Swipe,
    }

    private companion object {
        private const val FRAME_ANIMATOR_DURATION_MS = 16L
        private const val TAP_DURATION_MS = 260L
        private const val LONG_PRESS_DURATION_MS = 680L
        private const val TAP_FADE_MS = 360L
        private const val SWIPE_FADE_MS = 420L
        private const val TRAIL_SEGMENTS = 9
    }
}
