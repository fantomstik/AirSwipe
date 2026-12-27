package com.airswipe.app.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

class PointerOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var cursorView: CursorView? = null
    private var params: WindowManager.LayoutParams? = null
    private var armedBadgeView: TextView? = null

    private var smoothX: Float = -1f
    private var smoothY: Float = -1f
    private val density = context.resources.displayMetrics.density
    private val cursorSizePx = (38 * density).toInt()

    var currentX: Float = 0f
        private set
    var currentY: Float = 0f
        private set
    var isShowing: Boolean = false
        private set

    fun setSwipeArmed(armed: Boolean) {
        if (!Settings.canDrawOverlays(context)) return
        if (armed) {
            if (armedBadgeView != null) return
            val tv = TextView(context).apply {
                text = "✋ Sẵn sàng vẫy"
                textSize = 13f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#CC2563EB"))
                val padH = (14 * density).toInt()
                val padV = (6 * density).toInt()
                setPadding(padH, padV, padH, padV)
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (42 * density).toInt()
            }
            try {
                windowManager.addView(tv, lp)
                armedBadgeView = tv
            } catch (_: Exception) {
            }
        } else {
            armedBadgeView?.let {
                try { windowManager.removeView(it) } catch (_: Exception) {}
            }
            armedBadgeView = null
        }
    }

    fun updateNormalizedPosition(normX: Float, normY: Float) {
        if (!Settings.canDrawOverlays(context)) return

        val (screenW, screenH) = getScreenSize()
        val mappedX = ((normX - 0.16f) / 0.68f).coerceIn(0.02f, 0.98f) * screenW
        val mappedY = ((normY - 0.16f) / 0.68f).coerceIn(0.02f, 0.98f) * screenH

        if (smoothX < 0f) {
            smoothX = mappedX
            smoothY = mappedY
        } else {
            val alpha = 0.38f
            smoothX += alpha * (mappedX - smoothX)
            smoothY += alpha * (mappedY - smoothY)
        }

        currentX = smoothX
        currentY = smoothY

        if (!isShowing) {
            showOverlay()
        } else {
            params?.let { p ->
                p.x = (currentX - cursorSizePx / 2f).toInt()
                p.y = (currentY - cursorSizePx / 2f).toInt()
                try {
                    windowManager.updateViewLayout(cursorView, p)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun flashClick() {
        cursorView?.flashClick()
    }

    fun hide() {
        setSwipeArmed(false)
        if (!isShowing) return
        try {
            cursorView?.let { windowManager.removeView(it) }
        } catch (_: Exception) {
        }
        cursorView = null
        params = null
        isShowing = false
        smoothX = -1f
        smoothY = -1f
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(context)) return
        val view = CursorView(context)
        val lp = WindowManager.LayoutParams(
            cursorSizePx,
            cursorSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (currentX - cursorSizePx / 2f).toInt()
            y = (currentY - cursorSizePx / 2f).toInt()
        }
        try {
            windowManager.addView(view, lp)
            cursorView = view
            params = lp
            isShowing = true
        } catch (_: Exception) {
        }
    }

    private fun getScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private class CursorView(context: Context) : View(context) {
        private var clicked = false
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
            color = Color.parseColor("#2563EB")
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#552563EB")
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }

        fun flashClick() {
            clicked = true
            invalidate()
            postDelayed({
                clicked = false
                invalidate()
            }, 220L)
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) - 5f
            ringPaint.color = if (clicked) Color.parseColor("#16A34A") else Color.parseColor("#2563EB")
            fillPaint.color = if (clicked) Color.parseColor("#8816A34A") else Color.parseColor("#552563EB")
            canvas.drawCircle(cx, cy, r, fillPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)
            canvas.drawCircle(cx, cy, r * 0.28f, dotPaint)
        }
    }
}
