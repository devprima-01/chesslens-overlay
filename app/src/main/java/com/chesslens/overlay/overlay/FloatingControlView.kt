package com.chesslens.overlay.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Compact draggable floating control pill that sits above Chrome/Brave so the user can
 * see live status, trigger 1-tap scan, switch Auto/Manual mode, flip orientation, hide arrows, or stop.
 */
@SuppressLint("ViewConstructor")
class FloatingControlView(
    context: Context,
    private val windowManager: WindowManager,
    private val layoutParams: WindowManager.LayoutParams,
    private val onScanClick: () -> Unit,
    private val onToggleAutoClick: () -> Unit,
    private val onFlipClick: () -> Unit,
    private val onToggleVisibleClick: () -> Unit,
    private val onCloseClick: () -> Unit
) : LinearLayout(context) {

    private val statusDot: View
    private val statusText: TextView
    private val modeBtn: TextView
    private val visBtn: TextView

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = dp(10)
        val padV = dp(7)
        setPadding(padH, padV, padH, padV)

        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(Color.argb(235, 18, 22, 30))
            setStroke(dp(1), Color.argb(140, 0, 230, 118))
        }
        elevation = dp(8).toFloat()

        statusDot = View(context).apply {
            layoutParams = LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(6) }
            background = makeDot(Color.rgb(255, 193, 7))
        }
        addView(statusDot)

        statusText = TextView(context).apply {
            text = "Memantau..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, dp(8), 0)
        }
        addView(statusText)

        addView(makeActionChip("⟳", Color.rgb(0, 230, 118)) { onScanClick() })

        modeBtn = makeActionChip("AUTO", Color.rgb(41, 182, 246)) { onToggleAutoClick() }
        addView(modeBtn)

        addView(makeActionChip("⇅", Color.rgb(200, 210, 225)) { onFlipClick() })

        visBtn = makeActionChip("👁", Color.rgb(200, 210, 225)) { onToggleVisibleClick() }
        addView(visBtn)

        addView(makeActionChip("✕", Color.rgb(255, 82, 82)) { onCloseClick() })

        enableDragging()
    }

    fun updateStatus(label: String, boardLocked: Boolean, autoMode: Boolean, visible: Boolean) {
        post {
            statusText.text = label
            statusDot.background = makeDot(
                when {
                    !visible -> Color.GRAY
                    boardLocked -> Color.rgb(0, 230, 118)
                    else -> Color.rgb(255, 193, 7)
                }
            )
            modeBtn.text = if (autoMode) "AUTO" else "1-TAP"
            modeBtn.setTextColor(if (autoMode) Color.rgb(41, 182, 246) else Color.rgb(255, 183, 77))
            visBtn.alpha = if (visible) 1f else 0.45f
        }
    }

    private fun makeActionChip(label: String, textColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(45, 255, 255, 255))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeDot(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun enableDragging() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragging = false

        setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) dragging = true
                    if (dragging) {
                        layoutParams.x = initialX + dx
                        layoutParams.y = initialY + dy
                        try {
                            windowManager.updateViewLayout(this, layoutParams)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
