package com.airswipe.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.airswipe.app.data.AppPreferences
import com.airswipe.app.data.GestureAction
import java.text.Normalizer

class AirSwipeAccessibilityService : AccessibilityService() {

    companion object {
        private val TIKTOK_PACKAGES = setOf(
            "com.ss.android.ugc.trill",
            "com.zhiliaoapp.musically",
            "com.zhiliaoapp.musically.go"
        )
        private val AD_WATCH_PACKAGES = TIKTOK_PACKAGES + setOf(
            "com.facebook.katana",
            "com.facebook.lite"
        )
        private val AD_BADGE_EXACT = setOf(
            "duoc tai tro",
            "sponsored",
            "quang cao",
            "tai tro",
            "paid partnership",
            "quan he doi tac tra phi"
        )
    }

    private lateinit var prefs: AppPreferences
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastAdScanMs: Long = 0L
    private var lastAutoSkipMs: Long = 0L
    private var currentPackageName: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = AppPreferences(this)
        GestureBridge.accessibilityService = this
        GestureBridge.notifyStateChanged()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (GestureBridge.accessibilityService === this) {
            GestureBridge.accessibilityService = null
            GestureBridge.notifyStateChanged()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (GestureBridge.accessibilityService === this) {
            GestureBridge.accessibilityService = null
            GestureBridge.notifyStateChanged()
        }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: ""
        if (pkg.isNotEmpty()) {
            currentPackageName = pkg
        }

        // Auto-skip sponsored ads only when AirSwipe is actively running & user enabled the feature
        if (!GestureBridge.isCameraRunning || GestureBridge.isPaused) return
        if (!::prefs.isInitialized || !prefs.autoSkipAdsEnabled) return
        if (currentPackageName !in AD_WATCH_PACKAGES) return

        val now = SystemClock.uptimeMillis()
        if (now - lastAdScanMs < 450L) return
        if (now - lastAutoSkipMs < 1800L) return
        lastAdScanMs = now

        val root = rootInActiveWindow ?: return
        val (screenW, screenH) = getScreenSize()
        if (screenW <= 0 || screenH <= 0) return

        if (containsVisibleAdBadge(root, screenW, screenH)) {
            lastAutoSkipMs = now
            mainHandler.postDelayed({
                if (GestureBridge.isCameraRunning && !GestureBridge.isPaused) {
                    val (w, h) = getScreenSize()
                    // Strictly vertical long swipe to jump cleanly past Sponsored ad + photo carousel
                    performSwipe(w * 0.42f, h * 0.76f, w * 0.42f, h * 0.18f, 220L)
                    GestureBridge.lastStatusText = "⏭️ Tự lướt qua quảng cáo"
                    GestureBridge.notifyStateChanged()
                    if (prefs.showToastFeedback) {
                        Toast.makeText(this, "⏭️ Tự lướt qua quảng cáo", Toast.LENGTH_SHORT).show()
                    }
                }
            }, 260L)
        }
    }

    override fun onInterrupt() {}

    fun executeAction(action: GestureAction): Boolean {
        if (action == GestureAction.NONE || action == GestureAction.TOGGLE_LOCK) return true
        if (action == GestureAction.BACK) {
            return performGlobalAction(GLOBAL_ACTION_BACK)
        }

        val (w, h) = getScreenSize()
        if (w <= 0 || h <= 0) return false

        // On TikTok, if user waves left/right on a multi-photo carousel post and enabled the option,
        // convert it into a clean vertical swipe so it skips the whole post instead of flipping photos!
        val effectiveAction = if (
            ::prefs.isInitialized &&
            prefs.tiktokForceVerticalOnPhotoPosts &&
            currentPackageName in TIKTOK_PACKAGES &&
            (action == GestureAction.SWIPE_LEFT || action == GestureAction.SWIPE_RIGHT)
        ) {
            GestureAction.SWIPE_UP
        } else {
            action
        }

        return when (effectiveAction) {
            // Strictly vertical long stroke along x=0.42w (avoids right-side like/comment buttons & bypasses TikTok photo carousels)
            GestureAction.SWIPE_UP -> performSwipe(w * 0.42f, h * 0.76f, w * 0.42f, h * 0.18f, 210L)
            GestureAction.SWIPE_DOWN -> performSwipe(w * 0.42f, h * 0.24f, w * 0.42f, h * 0.78f, 210L)
            GestureAction.SWIPE_LEFT -> performSwipe(w * 0.80f, h * 0.5f, w * 0.20f, h * 0.5f, 180L)
            GestureAction.SWIPE_RIGHT -> performSwipe(w * 0.20f, h * 0.5f, w * 0.80f, h * 0.5f, 180L)
            GestureAction.TAP_CENTER -> performTapAt(w * 0.5f, h * 0.5f)
            GestureAction.DOUBLE_TAP_CENTER -> performDoubleTap(w * 0.5f, h * 0.5f)
            GestureAction.BACK, GestureAction.NONE, GestureAction.TOGGLE_LOCK -> true
        }
    }

    fun performTapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 50L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun clickNodeByText(targetText: String): Boolean {
        val needle = normalize(targetText)
        if (needle.isEmpty()) return false

        val (screenW, screenH) = getScreenSize()
        val roots = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { roots.add(it) }
        try {
            for (win in windows) {
                win.root?.let { r ->
                    if (roots.none { it == r }) roots.add(r)
                }
            }
        } catch (_: Exception) {
        }

        var bestRect: Rect? = null
        var bestScore = -1

        for (root in roots) {
            searchNodes(root, needle, screenW, screenH) { rect, score ->
                if (score > bestScore) {
                    bestScore = score
                    bestRect = Rect(rect)
                }
            }
        }

        val target = bestRect ?: return false
        return performTapAt(target.exactCenterX(), target.exactCenterY())
    }

    private fun containsVisibleAdBadge(
        node: AccessibilityNodeInfo?,
        screenW: Int,
        screenH: Int
    ): Boolean {
        if (node == null) return false

        val rawText = node.text?.toString() ?: ""
        val rawDesc = node.contentDescription?.toString() ?: ""

        if (isAdLabel(rawText) || isAdLabel(rawDesc)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            // Must be visibly on screen (not off-screen preloaded next video in ViewPager!)
            val onScreen = rect.width() > 8 && rect.height() > 8 &&
                rect.centerX() in (screenW * 0.02f).toInt()..(screenW * 0.98f).toInt() &&
                rect.centerY() in (screenH * 0.10f).toInt()..(screenH * 0.92f).toInt()
            if (onScreen) return true
        }

        for (i in 0 until node.childCount) {
            if (containsVisibleAdBadge(node.getChild(i), screenW, screenH)) return true
        }
        return false
    }

    private fun isAdLabel(raw: String): Boolean {
        if (raw.isBlank() || raw.length > 30) return false
        val norm = normalize(raw)
        if (norm.isEmpty()) return false
        return norm in AD_BADGE_EXACT ||
            norm.startsWith("duoc tai tro") ||
            norm == "ad" ||
            norm == "ads"
    }

    private fun searchNodes(
        node: AccessibilityNodeInfo?,
        needle: String,
        screenW: Int,
        screenH: Int,
        onCandidate: (Rect, Int) -> Unit
    ) {
        if (node == null) return

        val textNorm = normalize(node.text?.toString() ?: "")
        val descNorm = normalize(node.contentDescription?.toString() ?: "")

        val matchScore = when {
            textNorm == needle || descNorm == needle -> 100
            textNorm.split(" ").contains(needle) || descNorm.split(" ").contains(needle) -> 80
            (textNorm.isNotEmpty() && textNorm.contains(needle)) ||
                (descNorm.isNotEmpty() && descNorm.contains(needle)) -> 50
            else -> 0
        }

        if (matchScore > 0) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() > 8 && rect.height() > 8 &&
                rect.centerX() in 0..screenW &&
                rect.centerY() in 0..screenH
            if (validBounds) {
                val labelLen = minOf(
                    if (textNorm.isEmpty()) 999 else textNorm.length,
                    if (descNorm.isEmpty()) 999 else descNorm.length
                )
                val clickableBonus = if (node.isClickable || node.parent?.isClickable == true) 25 else 0
                val lengthPenalty = (labelLen - needle.length).coerceAtLeast(0).coerceAtMost(40)
                onCandidate(rect, matchScore + clickableBonus - lengthPenalty)
            }
        }

        for (i in 0 until node.childCount) {
            searchNodes(node.getChild(i), needle, screenW, screenH, onCandidate)
        }
    }

    private fun normalize(text: String): String {
        if (text.isBlank()) return ""
        val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("đ", "d")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun performDoubleTap(x: Float, y: Float): Boolean {
        val path1 = Path().apply { moveTo(x, y) }
        val path2 = Path().apply { moveTo(x, y) }
        val stroke1 = GestureDescription.StrokeDescription(path1, 0L, 45L)
        val stroke2 = GestureDescription.StrokeDescription(path2, 120L, 45L)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke1)
            .addStroke(stroke2)
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun getScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }
}
