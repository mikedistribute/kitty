package com.kitty.agent.core.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dynamic-island overlay window.
 *
 * Centering: fixed-size window with `gravity = TOP | CENTER_HORIZONTAL`; the camera
 * punch-hole is centered on the device, so the pill lands over it — no cutout math.
 *
 * Z-order: `TYPE_ACCESSIBILITY_OVERLAY` via the bound accessibility service (renders
 * above the status bar). Falls back to `TYPE_APPLICATION_OVERLAY` otherwise.
 *
 * Expand: while listening with a live transcript the window animates from the compact
 * pill into a larger card sized to the wrapped text, and back. The window is resized
 * each animation frame via `updateViewLayout` while the view cross-fades its content.
 */
@Singleton
class ListeningOverlayWindow @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val accessibilityOverlayContext: AccessibilityOverlayContext,
) {
    private val main = Handler(Looper.getMainLooper())
    private var view: ListeningOverlayView? = null
    private var hostWindowManager: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null

    private var morphAnimator: ValueAnimator? = null
    private var currentMorph: Float = 0f

    private var tapListener: (() -> Unit)? = null

    private var inputView: View? = null
    private var inputEditText: EditText? = null
    private var inputWindowManager: WindowManager? = null

    fun show(state: IslandState = IslandState.Listening, label: String = state.label): Boolean {
        return onMain { showOnMain(state, label) }
    }

    /** Forward island taps to the host (used to switch into typed-command mode). */
    fun setOnTap(listener: (() -> Unit)?) {
        onMain {
            tapListener = listener
            view?.onTap = listener
        }
    }

    fun hide() {
        onMain {
            hideOnMain()
            hideInputOnMain()
        }
    }

    fun setState(state: IslandState, label: String? = null) {
        onMain {
            view?.setState(state, label)
            retarget()
        }
    }

    fun update(label: String) {
        onMain {
            view?.setLabel(label)
            retarget()
        }
    }

    fun isShowing(): Boolean = view != null

    /**
     * Replace the island with a focusable typed-command field docked under the notch.
     * Requires draw-overlay permission (uses TYPE_APPLICATION_OVERLAY so it can host the
     * soft keyboard — an accessibility overlay can't). [onSubmit] fires with the trimmed
     * text on send; [onCancel] fires if the user dismisses without sending.
     */
    fun showInput(onSubmit: (String) -> Unit, onCancel: () -> Unit): Boolean {
        return onMain { showInputOnMain(onSubmit, onCancel) }
    }

    fun hideInput() {
        onMain { hideInputOnMain() }
    }

    private fun showInputOnMain(onSubmit: (String) -> Unit, onCancel: () -> Unit): Boolean {
        hideOnMain()
        if (inputView != null) hideInputOnMain()

        if (!Settings.canDrawOverlays(appContext)) {
            Log.w(TAG, "Cannot show typed-command field without draw-overlay permission.")
            onCancel()
            return false
        }
        val wm = appContext.getSystemService<WindowManager>() ?: run {
            onCancel()
            return false
        }

        var submitted = false
        val editText = EditText(appContext).apply {
            hint = "Type a task…"
            setHintTextColor(Color.argb(140, 234, 241, 240))
            setTextColor(Color.rgb(234, 241, 240))
            setBackgroundColor(Color.TRANSPARENT)
            textSize = 16f
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val sendButton = TextView(appContext).apply {
            text = "Send"
            setTextColor(Color.rgb(38, 232, 224))
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dpPx(14), dpPx(8), dpPx(2), dpPx(8))
        }

        val container = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpPx(18), dpPx(10), dpPx(12), dpPx(10))
            background = GradientDrawable().apply {
                cornerRadius = dpPx(26).toFloat()
                setColor(Color.rgb(1, 3, 3))
                setStroke(dpPx(1), Color.argb(72, 38, 232, 224))
            }
            addView(
                editText,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                sendButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        fun finishWith(text: String) {
            if (submitted) return
            submitted = true
            hideKeyboard(editText)
            hideInputOnMain()
            onSubmit(text.trim())
        }

        sendButton.setOnClickListener { finishWith(editText.text.toString()) }
        editText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                finishWith(editText.text.toString())
                true
            } else {
                false
            }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        val lp = WindowManager.LayoutParams(
            (resourcesWidthPx() - 2 * dpPx(14)).coerceAtMost(dpPx(400)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            // Focusable so the soft keyboard attaches; touchable so the field accepts taps.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dpPx(8)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        return runCatching {
            wm.addView(container, lp)
            inputView = container
            inputEditText = editText
            inputWindowManager = wm
            editText.requestFocus()
            main.postDelayed({ showKeyboard(editText) }, 80L)
            Log.i(TAG, "Typed-command field shown.")
            true
        }.getOrElse { error ->
            Log.w(TAG, "Could not add typed-command field.", error)
            onCancel()
            false
        }
    }

    private fun hideInputOnMain() {
        val current = inputView ?: return
        inputEditText?.let { hideKeyboard(it) }
        runCatching { inputWindowManager?.removeViewImmediate(current) }
        inputView = null
        inputEditText = null
        inputWindowManager = null
    }

    private fun showKeyboard(editText: EditText) {
        val imm = appContext.getSystemService<InputMethodManager>() ?: return
        imm.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard(editText: EditText) {
        val imm = appContext.getSystemService<InputMethodManager>() ?: return
        imm.hideSoftInputFromWindow(editText.windowToken, 0)
    }

    private fun resourcesWidthPx(): Int = appContext.resources.displayMetrics.widthPixels

    private fun dpPx(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            appContext.resources.displayMetrics,
        ).toInt()

    private fun showOnMain(state: IslandState, label: String): Boolean {
        if (view != null) {
            view?.setState(state, label)
            retarget()
            return true
        }

        val a11yContext = accessibilityOverlayContext.get()
        val useAccessibilityOverlay = a11yContext != null
        val windowContext = a11yContext ?: appContext
        val wm = windowContext.getSystemService<WindowManager>() ?: return false

        if (!useAccessibilityOverlay && !Settings.canDrawOverlays(appContext)) {
            Log.w(TAG, "No accessibility service and overlay permission missing; cannot show island.")
            return false
        }

        val overlayView = ListeningOverlayView(windowContext, initialState = state, initialLabel = label)
        overlayView.onTap = tapListener
        val type = when {
            useAccessibilityOverlay ->
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else ->
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

        val initial = overlayView.compactSize()
        currentMorph = 0f
        overlayView.onMorph(0f)

        val lp = WindowManager.LayoutParams(
            initial[0],
            initial[1],
            type,
            // Touchable (so the island can receive a tap) but not focusable — it must
            // not steal input focus while only showing listening/thinking visuals.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        return runCatching {
            wm.addView(overlayView, lp)
            view = overlayView
            params = lp
            hostWindowManager = wm
            Log.i(TAG, "Island shown type=${if (useAccessibilityOverlay) "a11y" else "app"} w=${lp.width}")
            true
        }.getOrElse { error ->
            Log.w(TAG, "Could not add island overlay.", error)
            false
        }
    }

    /** Animate the window to the size the current state/label wants (compact or card). */
    private fun retarget() {
        val v = view ?: return
        val lp = params ?: return
        val wm = hostWindowManager ?: return

        val expanded = v.hasTranscript()
        val target = if (expanded) v.expandedSize() else v.compactSize()
        val targetMorph = if (expanded) 1f else 0f

        val startW = lp.width
        val startH = lp.height
        val startMorph = currentMorph
        if (startW == target[0] && startH == target[1] && startMorph == targetMorph) return

        morphAnimator?.cancel()
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                lp.width = (startW + (target[0] - startW) * f).toInt()
                lp.height = (startH + (target[1] - startH) * f).toInt()
                currentMorph = startMorph + (targetMorph - startMorph) * f
                v.onMorph(currentMorph)
                runCatching { wm.updateViewLayout(v, lp) }
                    .onFailure { Log.w(TAG, "updateViewLayout failed", it) }
            }
        }
        morphAnimator?.start()
    }

    private fun hideOnMain() {
        morphAnimator?.cancel()
        morphAnimator = null
        val current = view ?: return
        val wm = hostWindowManager
        runCatching { wm?.removeViewImmediate(current) }
        view = null
        params = null
        hostWindowManager = null
        currentMorph = 0f
    }

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: T? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        main.post {
            result = block()
            latch.countDown()
        }
        latch.await()
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private companion object {
        const val TAG = "ListeningOverlayWindow"
        const val ANIM_MS = 240L
    }
}
