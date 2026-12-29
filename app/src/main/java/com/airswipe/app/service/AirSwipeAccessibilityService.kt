package com.airswipe.app.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.core.content.ContextCompat
import com.airswipe.app.TileTrampolineActivity
import com.airswipe.app.data.AppPreferences
import com.airswipe.app.data.GestureAction
import java.text.Normalizer
import kotlin.math.abs

class AirSwipeAccessibilityService : AccessibilityService() {

    companion object {
        private val TIKTOK_PACKAGES = setOf(
            "com.ss.android.ugc.trill",
            "com.ss.android.ugc.trill.go",
            "com.zhiliaoapp.musically",
            "com.zhiliaoapp.musically.go",
            "com.tiktok.lite.go",
            "com.ss.android.ugc.aweme"
        )
        private val AD_WATCH_PACKAGES = TIKTOK_PACKAGES + setOf(
            "com.facebook.katana",
            "com.facebook.lite"
        )
        private val SHORT_VIDEO_PACKAGES = TIKTOK_PACKAGES + setOf(
            "com.google.android.youtube",
            "com.instagram.android",
            "com.facebook.katana",
            "com.facebook.lite"
        )
        private val WEB_BROWSER_PACKAGES = setOf(
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
            "com.coccoc.trinhduyet",
            "com.coccoc.trinhduyet.beta",
            "com.sec.android.app.sbrowser",
            "com.sec.android.app.sbrowser.beta",
            "com.microsoft.emmx",
            "com.microsoft.emmx.beta",
            "com.brave.browser",
            "com.brave.browser_beta",
            "org.mozilla.firefox",
            "org.mozilla.firefox_beta",
            "org.mozilla.fenix",
            "org.mozilla.focus",
            "com.opera.browser",
            "com.opera.mini.native",
            "com.opera.gx",
            "com.kiwibrowser.browser",
            "com.vivaldi.browser",
            "com.duckduckgo.mobile.android",
            "mark.via.gp",
            "mark.via",
            "com.mycompany.app.soulbrowser",
            "com.UCMobile.intl",
            "com.android.browser",
            "com.mi.globalbrowser",
            "com.heytap.browser",
            "com.coloros.browser",
            "com.vivo.browser",
            "com.huawei.browser",
            "com.asus.browser"
        )
        private val AD_BADGE_EXACT = setOf(
            "duoc tai tro",
            "tai tro",
            "quang cao",
            "quang ba",
            "noi dung duoc tai tro",
            "bai dang duoc tai tro",
            "bai viet duoc tai tro",
            "quan he doi tac tra phi",
            "khuyen mai tra phi",
            "khuyen mai co tra phi",
            "co noi dung quang cao",
            "sponsored",
            "promoted",
            "paid partnership",
            "paid promotion",
            "sponsored content",
            "advertisement",
            "ad",
            "ads"
        )
        private val AD_BADGE_CONTAINS = listOf(
            "duoc tai tro",
            "quan he doi tac tra phi",
            "noi dung duoc tai tro",
            "khuyen mai co tra phi",
            "khuyen mai tra phi",
            "co noi dung quang cao",
            "paid partnership",
            "paid promotion",
            "sponsored content"
        )
        private val TIKTOK_AD_CTA_EXACT = setOf(
            "tim hieu them",
            "cai dat ngay",
            "tai ngay",
            "tai xuong ngay",
            "tai ve ngay",
            "dang ky ngay",
            "choi ngay",
            "lien he ngay",
            "dat ngay",
            "dat hang ngay",
            "nhan uu dai",
            "truy cap trang web",
            "ap dung ngay",
            "nhan bao gia",
            "mua sam ngay",
            "xem chi tiet",
            "learn more",
            "install now",
            "download now",
            "sign up",
            "play now",
            "contact us",
            "book now",
            "order now",
            "get offer",
            "apply now",
            "visit website",
            "shop now",
            "get quote"
        )
        private val TOPVIEW_SKIP_REGEX = Regex("^(bo qua|skip)(\\s+quang cao|\\s+ad|\\s*\\d+s?)?$")

        private val TIKTOK_FOR_YOU_TABS = setOf("de xuat", "for you")
        private val TIKTOK_FOLLOWING_TABS = setOf("da follow", "dang follow", "following")
        private val TIKTOK_FRIENDS_TABS = setOf("ban be", "friends")
        private val TIKTOK_ANCHOR_TABS = TIKTOK_FOR_YOU_TABS + TIKTOK_FOLLOWING_TABS + TIKTOK_FRIENDS_TABS
        private val TIKTOK_KNOWN_FEED_TABS = TIKTOK_ANCHOR_TABS + setOf(
            "kham pha", "explore", "stem", "cua hang", "shop",
            "cung thanh pho", "nearby", "am nhac", "music",
            "tro choi", "gaming", "the thao", "sports", "thoi trang"
        )
        private val PHOTO_CAROUSEL_REGEX = Regex("^(\\d{1,2})\\s*/\\s*(\\d{1,2})$")
        private val PHOTO_MODE_BADGES = setOf("anh", "photo", "photos", "che do anh", "photo mode")
        private val TIKTOK_BOTTOM_NAV_LABELS = setOf(
            "trang chu", "cua hang", "hop thu", "ho so", "home", "shop", "inbox", "profile"
        )
    }

    private sealed class AdMatch {
        data class TapSkip(val rect: Rect) : AdMatch()
        object SwipeSkip : AdMatch()
    }

    private data class TikTokTopTab(
        val norm: String,
        val rect: Rect,
        val isSelected: Boolean
    )

    private data class PhotoCarouselState(
        val current: Int,
        val total: Int
    )

    private data class PhotoPostAnchor(
        val signature: String,
        val anchorY: Int
    )

    private lateinit var prefs: AppPreferences
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastAutoSkipMs: Long = 0L
    private var lastUserGestureMs: Long = 0L
    private var currentPackageName: String = ""
    private var lastKnownTikTokFeedTab: String? = null
    private var lastKnownTikTokTabUpdatedMs: Long = 0L

    private val adScanRunnable = Runnable { runAdScanNow() }
    private val adFollowupRunnable1 = Runnable { runAdScanNow() }
    private val adFollowupRunnable2 = Runnable { runAdScanNow() }

    private fun rememberTikTokTab(norm: String) {
        lastKnownTikTokFeedTab = norm
        lastKnownTikTokTabUpdatedMs = SystemClock.uptimeMillis()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = AppPreferences(this)
        GestureBridge.accessibilityService = this
        AccessibilityHelper.cancelBankingResumeNotification(this)
        GestureBridge.notifyStateChanged()
        AirSwipeTileService.requestTileUpdate(this)

        val now = SystemClock.uptimeMillis()
        val isPendingQuickResume = GestureBridge.pendingQuickResumeMs > 0L &&
            (now - GestureBridge.pendingQuickResumeMs) < 45_000L
        val shouldAutoExit = isPendingQuickResume && GestureBridge.pendingAutoExitSettings
        GestureBridge.pendingQuickResumeMs = 0L
        GestureBridge.pendingAutoExitSettings = false

        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (hasCamera && !GestureBridge.isCameraRunning &&
            (isPendingQuickResume || prefs.autoStartOnAccessibilityConnected)
        ) {
            try {
                AirSwipeCameraService.start(this)
            } catch (_: Exception) {
                try {
                    startActivity(Intent(this, TileTrampolineActivity::class.java).apply {
                        action = TileTrampolineActivity.ACTION_START_CAMERA_ONLY
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                } catch (_: Exception) {
                }
            }
        }

        if (shouldAutoExit) {
            exitSettingsBackToPreviousApp()
        }
    }

    private fun exitSettingsBackToPreviousApp() {
        mainHandler.postDelayed({
            val fgPkg = rootInActiveWindow?.packageName?.toString().orEmpty()
            if (fgPkg.contains("settings", ignoreCase = true)) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                mainHandler.postDelayed({
                    val fgPkg2 = rootInActiveWindow?.packageName?.toString().orEmpty()
                    if (fgPkg2.contains("settings", ignoreCase = true)) {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                }, 320L)
            }
        }, 300L)
    }

    fun disableAccessibilityCleanly(showResumeNotification: Boolean, autoByBank: Boolean = false) {
        mainHandler.removeCallbacksAndMessages(null)
        if (GestureBridge.isCameraRunning) {
            AirSwipeCameraService.stop(this, skipAccessibilityDisable = true)
        }
        if (GestureBridge.accessibilityService === this) {
            GestureBridge.accessibilityService = null
        }
        GestureBridge.lastStatusText = if (autoByBank) {
            "🏦 Đã tự tắt Trợ năng để dùng Ngân hàng"
        } else {
            "🏦 Đã tắt Trợ năng (Sẵn sàng dùng Ngân hàng)"
        }
        GestureBridge.notifyStateChanged()
        AirSwipeTileService.requestTileUpdate(this)
        if (showResumeNotification) {
            AccessibilityHelper.postBankingResumeNotification(this, autoByBank)
        }
        disableSelf()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (GestureBridge.accessibilityService === this) {
            GestureBridge.accessibilityService = null
            GestureBridge.notifyStateChanged()
        }
        AirSwipeTileService.requestTileUpdate(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (GestureBridge.accessibilityService === this) {
            GestureBridge.accessibilityService = null
            GestureBridge.notifyStateChanged()
        }
        AirSwipeTileService.requestTileUpdate(this)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: ""
        if (pkg.isNotEmpty() && pkg != packageName && pkg != "com.android.systemui") {
            currentPackageName = pkg
        }

        // Instant auto-disable when opening Vietnamese Banking Apps / VNeID so the user is never blocked
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            ::prefs.isInitialized &&
            prefs.autoDisableOnBankingApps &&
            pkg in AccessibilityHelper.VIETNAM_BANKING_PACKAGES
        ) {
            Toast.makeText(
                this,
                "🏦 AirSwipe: Đã tự tắt Trợ năng để dùng Ngân hàng",
                Toast.LENGTH_SHORT
            ).show()
            disableAccessibilityCleanly(showResumeNotification = true, autoByBank = true)
            return
        }

        // Track manual finger taps / selections on TikTok top feed tabs
        if (currentPackageName in TIKTOK_PACKAGES &&
            (event.eventType == AccessibilityEvent.TYPE_VIEW_SELECTED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED)
        ) {
            trackTikTokTabFromEvent(event)
        }

        // Auto-skip sponsored ads on TikTok / Facebook with trailing + multi-pass scan
        // (catches ads whose "Được tài trợ" / "Tìm hiểu thêm" badge animates in 0.4-1.4s after scroll!)
        if (!GestureBridge.isCameraRunning || GestureBridge.isPaused) return
        if (!::prefs.isInitialized || !prefs.autoSkipAdsEnabled) return

        val isWatchApp = currentPackageName in AD_WATCH_PACKAGES || pkg in AD_WATCH_PACKAGES
        if (!isWatchApp) return

        val isScrollOrWindowChange = event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        scheduleMultiPassAdScan(includeDelayedFollowups = isScrollOrWindowChange)
    }

    private fun scheduleMultiPassAdScan(includeDelayedFollowups: Boolean) {
        mainHandler.removeCallbacks(adScanRunnable)
        mainHandler.postDelayed(adScanRunnable, 220L)
        if (includeDelayedFollowups) {
            mainHandler.removeCallbacks(adFollowupRunnable1)
            mainHandler.removeCallbacks(adFollowupRunnable2)
            mainHandler.postDelayed(adFollowupRunnable1, 750L)
            mainHandler.postDelayed(adFollowupRunnable2, 1450L)
        }
    }

    private fun runAdScanNow() {
        if (!GestureBridge.isCameraRunning || GestureBridge.isPaused) return
        if (!::prefs.isInitialized || !prefs.autoSkipAdsEnabled) return

        val now = SystemClock.uptimeMillis()
        val sinceUserGesture = now - lastUserGestureMs
        if (sinceUserGesture < 550L) {
            mainHandler.removeCallbacks(adScanRunnable)
            mainHandler.postDelayed(adScanRunnable, (550L - sinceUserGesture).coerceAtLeast(120L))
            return
        }
        if (now - lastAutoSkipMs < 1300L) return

        val roots = collectWindowRoots()
        val watchedRoots = roots.filter { it.packageName?.toString() in AD_WATCH_PACKAGES }
        if (watchedRoots.isEmpty()) return

        val watchedPkg = watchedRoots.first().packageName?.toString() ?: ""
        val isTikTok = watchedPkg in TIKTOK_PACKAGES

        val (screenW, screenH) = getScreenSize()
        if (screenW <= 0 || screenH <= 0) return

        // Never auto-swipe if user is typing in Search / Comments or has an EditText open
        if (hasVisibleTextInput(watchedRoots, screenW, screenH)) return

        val match = detectAdOnScreen(watchedRoots, isTikTok, screenW, screenH) ?: return

        lastAutoSkipMs = now
        mainHandler.removeCallbacks(adScanRunnable)
        mainHandler.removeCallbacks(adFollowupRunnable1)
        mainHandler.removeCallbacks(adFollowupRunnable2)

        when (match) {
            is AdMatch.TapSkip -> {
                performTapAt(match.rect.exactCenterX(), match.rect.exactCenterY())
                GestureBridge.lastStatusText = "⏭️ Đã bấm Bỏ qua quảng cáo"
                GestureBridge.notifyStateChanged()
                if (prefs.showToastFeedback) {
                    Toast.makeText(this, "⏭️ Bỏ qua quảng cáo", Toast.LENGTH_SHORT).show()
                }
                scheduleMultiPassAdScan(includeDelayedFollowups = true)
            }
            is AdMatch.SwipeSkip -> {
                // Use safe vertical corridor that clears TikTok photo carousel dot scrubber & bottom badges
                dispatchVerticalFeedSwipe(isTikTok = isTikTok, swipeUp = true, w = screenW, h = screenH)
                GestureBridge.lastStatusText = "⏭️ Tự lướt qua quảng cáo"
                GestureBridge.notifyStateChanged()
                if (prefs.showToastFeedback) {
                    Toast.makeText(this, "⏭️ Tự lướt qua quảng cáo", Toast.LENGTH_SHORT).show()
                }
                // Re-check after transition in case TikTok serves two ads back-to-back
                mainHandler.postDelayed(adFollowupRunnable1, 900L)
                mainHandler.postDelayed(adFollowupRunnable2, 1650L)
            }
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

        val activePkg = rootInActiveWindow?.packageName?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: currentPackageName
        if (activePkg.isNotEmpty()) {
            currentPackageName = activePkg
        }

        val isTikTok = activePkg in TIKTOK_PACKAGES

        // Optional setting: force left/right waves on TikTok into vertical next-video scroll
        val effectiveAction = if (
            ::prefs.isInitialized &&
            prefs.tiktokForceVerticalOnPhotoPosts &&
            isTikTok &&
            (action == GestureAction.SWIPE_LEFT || action == GestureAction.SWIPE_RIGHT)
        ) {
            GestureAction.SWIPE_UP
        } else {
            action
        }

        if (isTikTok && (effectiveAction == GestureAction.SWIPE_LEFT || effectiveAction == GestureAction.SWIPE_RIGHT)) {
            return handleTikTokHorizontalAction(effectiveAction, w, h)
        }

        if ((effectiveAction == GestureAction.SWIPE_UP || effectiveAction == GestureAction.SWIPE_DOWN) &&
            isWebReadingScreen(activePkg, h)
        ) {
            // Precision zero-fling drag (~0.595h travel minus ~0.01h touch slop ≈ 0.585h net scroll)
            // Leaves 1-2 lines of the previous viewport visible at top/bottom with zero momentum overshoot!
            return if (effectiveAction == GestureAction.SWIPE_UP) {
                performZeroFlingDrag(w * 0.50f, h * 0.76f, h * 0.165f)
            } else {
                performZeroFlingDrag(w * 0.50f, h * 0.20f, h * 0.795f)
            }
        }

        lastUserGestureMs = SystemClock.uptimeMillis()
        val dispatched = when (effectiveAction) {
            // Safe vertical corridor along x=0.28w (clears TikTok photo carousel dot scrubber, bottom badges & right action rail)
            GestureAction.SWIPE_UP -> dispatchVerticalFeedSwipe(isTikTok = isTikTok, swipeUp = true, w = w, h = h)
            GestureAction.SWIPE_DOWN -> dispatchVerticalFeedSwipe(isTikTok = isTikTok, swipeUp = false, w = w, h = h)
            // Safe horizontal coordinates away from right-edge floating action rails
            GestureAction.SWIPE_LEFT -> performSmoothHorizontalSwipe(w * 0.75f, w * 0.20f, h * 0.42f, 210L)
            GestureAction.SWIPE_RIGHT -> performSmoothHorizontalSwipe(w * 0.20f, w * 0.75f, h * 0.42f, 210L)
            GestureAction.TAP_CENTER -> performTapAt(w * 0.5f, h * 0.5f)
            GestureAction.DOUBLE_TAP_CENTER -> performDoubleTap(w * 0.5f, h * 0.5f)
            GestureAction.BACK, GestureAction.NONE, GestureAction.TOGGLE_LOCK -> true
        }

        if (dispatched &&
            (effectiveAction == GestureAction.SWIPE_UP || effectiveAction == GestureAction.SWIPE_DOWN) &&
            activePkg in AD_WATCH_PACKAGES &&
            ::prefs.isInitialized &&
            prefs.autoSkipAdsEnabled
        ) {
            scheduleMultiPassAdScan(includeDelayedFollowups = true)
        }
        return dispatched
    }

    /**
     * Handles horizontal navigation on TikTok so swiping right to "Đã follow" / "Bạn bè"
     * and swiping left back to "Đề xuất" switches top tabs cleanly instead of accidentally
     * hitting the creator avatar or opening the Creator Profile drawer.
     */
    private fun handleTikTokHorizontalAction(action: GestureAction, w: Int, h: Int): Boolean {
        val roots = collectWindowRoots()
        val carousel = roots.firstNotNullOfOrNull { findPhotoCarouselState(it, w, h) }

        // 1. If viewing a multi-photo slideshow post (e.g. "1/5"), flip photos in the safe upper-center zone
        if (carousel != null) {
            if (action == GestureAction.SWIPE_LEFT && carousel.current < carousel.total) {
                return performSmoothHorizontalSwipe(w * 0.68f, w * 0.18f, h * 0.33f, 220L)
            }
            if (action == GestureAction.SWIPE_RIGHT && carousel.current > 1) {
                return performSmoothHorizontalSwipe(w * 0.18f, w * 0.68f, h * 0.33f, 220L)
            }
        }

        // 2. Check if TikTok Home Feed top-tab bar (Bạn bè | Đã follow | Đề xuất) is visible
        val tabs = findTikTokTopTabs(roots, w, h)
        if (tabs.size >= 2) {
            val activeIdx = resolveActiveTikTokTabIndex(tabs, roots, w, h)

            if (action == GestureAction.SWIPE_RIGHT) {
                // Move one tab to the LEFT (e.g. Đề xuất -> Đã follow -> Bạn bè)
                val fromIdx = if (activeIdx >= 0) {
                    activeIdx
                } else {
                    tabs.indexOfLast { it.norm in TIKTOK_FOR_YOU_TABS }.takeIf { it >= 0 } ?: tabs.lastIndex
                }
                if (fromIdx > 0) {
                    val target = tabs[fromIdx - 1]
                    rememberTikTokTab(target.norm)
                    return performTapAt(target.rect.exactCenterX(), target.rect.exactCenterY())
                }
                return performSmoothHorizontalSwipe(w * 0.18f, w * 0.74f, h * 0.32f, 220L)
            } else {
                // action == SWIPE_LEFT: Move one tab to the RIGHT (e.g. Bạn bè -> Đã follow -> Đề xuất)
                // Tapping the tab directly guarantees TikTok switches back to "Đề xuất" and NEVER opens Creator Profile!
                if (activeIdx in 0 until tabs.lastIndex) {
                    val target = tabs[activeIdx + 1]
                    rememberTikTokTab(target.norm)
                    return performTapAt(target.rect.exactCenterX(), target.rect.exactCenterY())
                }
                if (activeIdx == -1) {
                    val forYouTab = tabs.firstOrNull { it.norm in TIKTOK_FOR_YOU_TABS } ?: tabs.last()
                    rememberTikTokTab(forYouTab.norm)
                    return performTapAt(forYouTab.rect.exactCenterX(), forYouTab.rect.exactCenterY())
                }
                // Already confirmed on the rightmost tab ("Đề xuất"): swipe in safe upper-left-center zone away from avatar
                return performSmoothHorizontalSwipe(w * 0.66f, w * 0.18f, h * 0.32f, 220L)
            }
        }

        // 3. Not on Home Feed (e.g. inside a Creator Profile page): swipe cleanly at y=0.33h away from right-side buttons
        return if (action == GestureAction.SWIPE_RIGHT) {
            performSmoothHorizontalSwipe(w * 0.14f, w * 0.80f, h * 0.33f, 220L)
        } else {
            performSmoothHorizontalSwipe(w * 0.68f, w * 0.18f, h * 0.33f, 220L)
        }
    }

    private fun trackTikTokTabFromEvent(event: AccessibilityEvent) {
        val texts = mutableListOf<String>()
        event.text?.forEach { if (it != null) texts.add(it.toString()) }
        event.contentDescription?.let { texts.add(it.toString()) }

        for (raw in texts) {
            val norm = normalize(raw)
            if (norm in TIKTOK_KNOWN_FEED_TABS) {
                val src = try { event.source } catch (_: Exception) { null }
                if (src != null) {
                    val r = Rect()
                    src.getBoundsInScreen(r)
                    val (_, h) = getScreenSize()
                    if (h > 0 && r.centerY() !in (h * 0.03f).toInt()..(h * 0.16f).toInt()) {
                        continue
                    }
                }
                rememberTikTokTab(norm)
                return
            }
        }
    }

    private fun collectWindowRoots(): List<AccessibilityNodeInfo> {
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
        return roots
    }

    private fun findTikTokTopTabs(
        roots: List<AccessibilityNodeInfo>,
        w: Int,
        h: Int
    ): List<TikTokTopTab> {
        val rawCandidates = mutableListOf<TikTokTopTab>()
        val minX = (w * 0.13f).toInt()
        val maxX = (w * 0.87f).toInt()
        val minY = (h * 0.035f).toInt()
        val maxY = (h * 0.138f).toInt()

        var visitedNodes = 0
        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || visitedNodes >= 260) return
            visitedNodes++
            val label = (node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() })?.trim()
            if (label != null && label.length in 2..22) {
                val norm = normalize(label)
                if (norm.length in 2..22 && norm.any { it in 'a'..'z' }) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (rect.width() in (w * 0.05f).toInt()..(w * 0.42f).toInt() &&
                        rect.height() in (h * 0.014f).toInt()..(h * 0.10f).toInt() &&
                        rect.centerX() in minX..maxX &&
                        rect.centerY() in minY..maxY
                    ) {
                        rawCandidates.add(
                            TikTokTopTab(
                                norm = norm,
                                rect = Rect(rect),
                                isSelected = isNodeOrTabHierarchySelected(node, w)
                            )
                        )
                    }
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
            }
        }

        roots.forEach { scan(it) }
        if (rawCandidates.isEmpty()) return emptyList()

        // Must contain at least one known TikTok Home Feed anchor tab ("Đề xuất" / "Đã follow" / "Bạn bè")
        val anchor = rawCandidates.firstOrNull { it.norm in TIKTOK_FOR_YOU_TABS }
            ?: rawCandidates.firstOrNull { it.norm in TIKTOK_FOLLOWING_TABS }
            ?: rawCandidates.firstOrNull { it.norm in TIKTOK_FRIENDS_TABS }
            ?: return emptyList()

        val rowY = anchor.rect.centerY()
        val maxRowDeltaY = (h * 0.025f).toInt().coerceAtLeast(18)
        val sameRow = rawCandidates
            .filter { abs(it.rect.centerY() - rowY) <= maxRowDeltaY }
            .sortedBy { it.rect.centerX() }

        // Deduplicate parent/child nodes representing the same tab
        val merged = mutableListOf<TikTokTopTab>()
        val minTabSpacingX = (w * 0.065f).toInt().coerceAtLeast(24)
        for (cand in sameRow) {
            val existingIdx = merged.indexOfFirst {
                it.norm == cand.norm || abs(it.rect.centerX() - cand.rect.centerX()) < minTabSpacingX
            }
            if (existingIdx < 0) {
                merged.add(cand)
            } else {
                val prev = merged[existingIdx]
                val preferCand = (cand.norm in TIKTOK_KNOWN_FEED_TABS && prev.norm !in TIKTOK_KNOWN_FEED_TABS) ||
                    (cand.rect.width() < prev.rect.width() && cand.norm == prev.norm)
                merged[existingIdx] = TikTokTopTab(
                    norm = if (preferCand) cand.norm else prev.norm,
                    rect = if (preferCand) cand.rect else prev.rect,
                    isSelected = prev.isSelected || cand.isSelected
                )
            }
        }
        return merged.sortedBy { it.rect.centerX() }
    }

    private fun resolveActiveTikTokTabIndex(
        tabs: List<TikTokTopTab>,
        roots: List<AccessibilityNodeInfo>,
        w: Int,
        h: Int
    ): Int {
        // 1. Direct Accessibility selection state
        val selectedIndices = tabs.indices.filter { tabs[it].isSelected }
        if (selectedIndices.size == 1) {
            val idx = selectedIndices[0]
            rememberTikTokTab(tabs[idx].norm)
            return idx
        }

        // 2. Thin underline indicator bar directly beneath active tab
        val rowBottom = tabs.maxOf { it.rect.bottom }
        val rowCenterY = tabs.map { it.rect.centerY() }.average().toInt()
        val indicatorX = findUnderlineIndicatorCenterX(roots, w, h, rowCenterY, rowBottom)
        if (indicatorX != null) {
            val idx = tabs.indices.minByOrNull { abs(tabs[it].rect.centerX() - indicatorX) } ?: -1
            if (idx >= 0 && abs(tabs[idx].rect.centerX() - indicatorX) <= (w * 0.09f).toInt()) {
                rememberTikTokTab(tabs[idx].norm)
                return idx
            }
        }

        // 3. "Nhật ký" / "Stories" pill below top bar only appears on Following / Friends tabs, never on "Đề xuất"
        if (hasStoriesDropdownPill(roots, w, h)) {
            val memIdx = lastKnownTikTokFeedTab?.let { mem ->
                tabs.indexOfFirst { it.norm == mem && it.norm !in TIKTOK_FOR_YOU_TABS }
            } ?: -1
            if (memIdx >= 0) return memIdx

            val followIdx = tabs.indexOfFirst { it.norm in TIKTOK_FOLLOWING_TABS }
            if (followIdx >= 0) {
                rememberTikTokTab(tabs[followIdx].norm)
                return followIdx
            }
        }

        // 4. Tracked tab memory from previous swipes / tab selection events
        val remembered = lastKnownTikTokFeedTab
        if (remembered != null) {
            val ageMs = SystemClock.uptimeMillis() - lastKnownTikTokTabUpdatedMs
            val stillFresh = remembered !in TIKTOK_FOR_YOU_TABS || ageMs <= 15_000L
            if (stillFresh) {
                val memIdx = tabs.indexOfFirst { it.norm == remembered }
                if (memIdx >= 0) return memIdx
            }
        }

        return -1
    }

    private fun isNodeOrTabHierarchySelected(node: AccessibilityNodeInfo, screenW: Int): Boolean {
        fun checkSingle(n: AccessibilityNodeInfo?): Boolean {
            if (n == null) return false
            if (n.isSelected || n.isChecked) return true
            if (n.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_SELECTION.id }) {
                return true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sd = normalize(n.stateDescription?.toString() ?: "")
                if (sd.contains("select") || sd.contains("da chon")) return true
            }
            return false
        }

        if (checkSingle(node)) return true
        for (i in 0 until node.childCount) {
            if (checkSingle(node.getChild(i))) return true
        }
        var p = node.parent
        var depth = 0
        while (p != null && depth < 2) {
            val pr = Rect()
            p.getBoundsInScreen(pr)
            if (pr.width() > (screenW * 0.45f).toInt()) break
            if (checkSingle(p)) return true
            p = p.parent
            depth++
        }
        return false
    }

    private fun findUnderlineIndicatorCenterX(
        roots: List<AccessibilityNodeInfo>,
        w: Int,
        h: Int,
        rowCenterY: Int,
        rowBottom: Int
    ): Int? {
        var foundX: Int? = null
        val minW = (w * 0.03f).toInt().coerceAtLeast(12)
        val maxW = (w * 0.20f).toInt()
        val maxH = (h * 0.015f).toInt().coerceAtLeast(14)
        val minTop = rowCenterY
        val maxBottom = rowBottom + (h * 0.035f).toInt()

        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || foundX != null) return
            val hasText = !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
            if (!hasText && node.childCount == 0) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.width() in minW..maxW &&
                    r.height() in 1..maxH &&
                    r.top >= minTop &&
                    r.bottom <= maxBottom &&
                    r.centerX() in (w * 0.14f).toInt()..(w * 0.86f).toInt()
                ) {
                    foundX = r.centerX()
                    return
                }
            }
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
            }
        }

        roots.forEach { scan(it) }
        return foundX
    }

    private fun hasStoriesDropdownPill(
        roots: List<AccessibilityNodeInfo>,
        w: Int,
        h: Int
    ): Boolean {
        fun scan(node: AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            val norm = normalize(node.text?.toString() ?: node.contentDescription?.toString() ?: "")
            if (norm == "nhat ky" || norm == "stories") {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.centerY() in (h * 0.10f).toInt()..(h * 0.21f).toInt() &&
                    r.centerX() in (w * 0.20f).toInt()..(w * 0.80f).toInt()
                ) {
                    return true
                }
            }
            for (i in 0 until node.childCount) {
                if (scan(node.getChild(i))) return true
            }
            return false
        }
        return roots.any { scan(it) }
    }

    private fun findPhotoCarouselState(
        node: AccessibilityNodeInfo?,
        w: Int,
        h: Int
    ): PhotoCarouselState? {
        if (node == null) return null
        val raw = node.text?.toString()?.trim() ?: ""
        if (raw.length in 3..7) {
            val m = PHOTO_CAROUSEL_REGEX.matchEntire(raw)
            if (m != null) {
                val cur = m.groupValues[1].toIntOrNull() ?: 0
                val tot = m.groupValues[2].toIntOrNull() ?: 0
                if (tot in 2..35 && cur in 1..tot) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (r.width() > 8 && r.height() > 8 &&
                        r.centerX() in (w * 0.04f).toInt()..(w * 0.96f).toInt() &&
                        r.centerY() in (h * 0.14f).toInt()..(h * 0.86f).toInt()
                    ) {
                        return PhotoCarouselState(cur, tot)
                    }
                }
            }
        }
        for (i in 0 until node.childCount) {
            findPhotoCarouselState(node.getChild(i), w, h)?.let { return it }
        }
        return null
    }

    fun performTapAt(x: Float, y: Float): Boolean {
        lastUserGestureMs = SystemClock.uptimeMillis()
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 50L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun clickNodeByText(targetText: String): Boolean {
        val needle = normalize(targetText)
        if (needle.isEmpty()) return false

        val (screenW, screenH) = getScreenSize()
        val roots = collectWindowRoots()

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

    private fun hasVisibleTextInput(
        roots: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int
    ): Boolean {
        fun scan(node: AccessibilityNodeInfo?, visited: IntArray): Boolean {
            if (node == null || visited[0] >= 180) return false
            visited[0]++
            if (node.isVisibleToUser && node.isEditable) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.width() > 24 && r.height() > 16 &&
                    r.centerX() in 0..screenW &&
                    r.centerY() in 0..screenH
                ) {
                    return true
                }
            }
            for (i in 0 until node.childCount) {
                if (scan(node.getChild(i), visited)) return true
            }
            return false
        }
        val visited = intArrayOf(0)
        return roots.any { scan(it, visited) }
    }

    private fun detectAdOnScreen(
        roots: List<AccessibilityNodeInfo>,
        isTikTok: Boolean,
        screenW: Int,
        screenH: Int
    ): AdMatch? {
        var swipeMatch = false
        var topViewSkipRect: Rect? = null

        // On TikTok, verify we are actually on a feed video screen (top tabs visible) before swiping on CTA buttons,
        // so we never falsely swipe inside Shop, Inbox, Profile, or Settings screens.
        val onTikTokHomeFeed = if (isTikTok) findTikTokTopTabs(roots, screenW, screenH).size >= 2 else false

        var visitedNodes = 0
        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || topViewSkipRect != null || visitedNodes >= 260) return
            visitedNodes++

            if (node.isVisibleToUser) {
                val rawText = node.text?.toString()?.trim() ?: ""
                val rawDesc = node.contentDescription?.toString()?.trim() ?: ""
                val viewId = node.viewIdResourceName?.lowercase() ?: ""

                if (rawText.isNotEmpty() || rawDesc.isNotEmpty() || viewId.isNotEmpty()) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    val onScreen = rect.width() > 8 && rect.height() > 8 &&
                        rect.centerX() in (screenW * 0.01f).toInt()..(screenW * 0.99f).toInt() &&
                        rect.centerY() in (screenH * 0.03f).toInt()..(screenH * 0.96f).toInt()

                    if (onScreen) {
                        // 1. TikTok TopView full-screen splash ad "Bỏ qua" / "Skip" button in top-right
                        if (isTikTok &&
                            rect.centerX() >= (screenW * 0.62f).toInt() &&
                            rect.centerY() in (screenH * 0.03f).toInt()..(screenH * 0.19f).toInt() &&
                            (isTopViewSkipLabel(rawText) || isTopViewSkipLabel(rawDesc))
                        ) {
                            topViewSkipRect = Rect(rect)
                            return
                        }

                        // 2. Explicit Sponsored / Ad disclosure badge (works on TikTok feed, full-screen ads & Facebook feed)
                        val inFeedZone = rect.centerY() in (screenH * 0.08f).toInt()..(screenH * 0.96f).toInt()
                        if (inFeedZone) {
                            if (isAdDisclosureLabel(rawText, isTikTok, rect, screenH) ||
                                isAdDisclosureLabel(rawDesc, isTikTok, rect, screenH) ||
                                (isTikTok && isTikTokAdViewId(viewId))
                            ) {
                                swipeMatch = true
                            }
                        }

                        // 3. TikTok wide colored Ad CTA bar ("Tìm hiểu thêm", "Cài đặt ngay", "Tải ngay", etc.)
                        if (!swipeMatch && isTikTok && onTikTokHomeFeed &&
                            rect.width() >= (screenW * 0.25f).toInt() &&
                            rect.height() in (screenH * 0.024f).toInt()..(screenH * 0.115f).toInt() &&
                            rect.centerX() in (screenW * 0.02f).toInt()..(screenW * 0.85f).toInt() &&
                            rect.centerY() in (screenH * 0.56f).toInt()..(screenH * 0.95f).toInt() &&
                            (isTikTokAdCta(rawText) || isTikTokAdCta(rawDesc))
                        ) {
                            swipeMatch = true
                        }
                    }
                }
            }

            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
            }
        }

        roots.forEach { scan(it) }
        topViewSkipRect?.let { return AdMatch.TapSkip(it) }
        return if (swipeMatch) AdMatch.SwipeSkip else null
    }

    private fun isTopViewSkipLabel(raw: String): Boolean {
        if (raw.isBlank() || raw.length > 22) return false
        val norm = normalize(raw)
        return norm.isNotEmpty() && TOPVIEW_SKIP_REGEX.matches(norm)
    }

    private fun isTikTokAdCta(raw: String): Boolean {
        if (raw.isBlank() || raw.length > 32) return false
        val norm = normalize(raw)
        return norm in TIKTOK_AD_CTA_EXACT
    }

    private fun isTikTokAdViewId(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        return viewId.contains("ad_tag") ||
            viewId.contains("ad_label") ||
            viewId.contains("sponsored_label") ||
            viewId.contains("ad_cta")
    }

    private fun isAdDisclosureLabel(
        raw: String,
        isTikTok: Boolean,
        rect: Rect,
        screenH: Int
    ): Boolean {
        if (raw.isBlank() || raw.length > 120) return false
        val norm = normalize(raw)
        if (norm.isEmpty()) return false

        // Exact short badge match anywhere in feed zone
        if (norm in AD_BADGE_EXACT) return true

        // Combined SpannableString / separator badge (e.g. "Được tài trợ · Shopee", "Quảng cáo · 2 giờ")
        if (norm.startsWith("duoc tai tro") ||
            norm.startsWith("sponsored") ||
            norm.startsWith("quang cao ") ||
            norm.startsWith("tai tro ") ||
            norm.startsWith("promoted ") ||
            norm.startsWith("paid partnership")
        ) {
            return true
        }

        // Unambiguous disclosure phrases inside lower TikTok metadata area or upper Facebook post header
        val inMetadataBand = if (isTikTok) {
            rect.centerY() >= (screenH * 0.52f).toInt()
        } else {
            rect.centerY() <= (screenH * 0.45f).toInt()
        }
        if (inMetadataBand && AD_BADGE_CONTAINS.any { norm.contains(it) }) {
            return true
        }
        return false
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
        val needleWords = needle.split(" ").filter { it.isNotEmpty() }

        fun scoreField(field: String): Pair<Int, Int> {
            if (field.isEmpty()) return 0 to 999
            if (field == needle) return 100 to field.length
            // Reject long paragraph captions/comments so "Tiếp"/"Trước" never clicks a video description
            val maxAllowedLen = (needle.length + 22).coerceAtLeast(28)
            if (field.length > maxAllowedLen) return 0 to field.length

            val fieldWords = field.split(" ")
            val allWordsMatch = needleWords.isNotEmpty() && needleWords.all { fieldWords.contains(it) }
            if (allWordsMatch) return 85 to field.length
            if (field.contains(needle)) return 55 to field.length
            return 0 to field.length
        }

        val (tScore, tLen) = scoreField(textNorm)
        val (dScore, dLen) = scoreField(descNorm)
        val (matchScore, labelLen) = if (tScore >= dScore) tScore to tLen else dScore to dLen

        if (matchScore > 0 && node.isVisibleToUser) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() > 8 && rect.height() > 8 &&
                rect.centerX() in 0..screenW &&
                rect.centerY() in 0..screenH
            if (validBounds) {
                val clickableBonus = if (node.isClickable || node.parent?.isClickable == true) 25 else 0
                val lengthPenalty = (labelLen - needle.length).coerceAtLeast(0).coerceAtMost(35)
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

    private fun isWebReadingScreen(pkg: String, screenH: Int): Boolean {
        if (pkg in SHORT_VIDEO_PACKAGES) return false
        val lower = pkg.lowercase()
        if (lower in WEB_BROWSER_PACKAGES ||
            lower.contains("browser") ||
            lower.contains("trinhduyet") ||
            lower.contains("chrome") ||
            lower.contains("firefox") ||
            lower.contains("opera") ||
            lower.contains("webview")
        ) {
            return true
        }
        val root = rootInActiveWindow ?: return false
        return hasLargeWebView(root, screenH, intArrayOf(0))
    }

    private fun hasLargeWebView(
        node: AccessibilityNodeInfo?,
        screenH: Int,
        visited: IntArray
    ): Boolean {
        if (node == null || visited[0] >= 120) return false
        visited[0]++
        val cls = node.className?.toString() ?: ""
        if (cls.contains("WebView", ignoreCase = true) && node.isVisibleToUser) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.height() >= (screenH * 0.45f).toInt()) return true
        }
        for (i in 0 until node.childCount) {
            if (hasLargeWebView(node.getChild(i), screenH, visited)) return true
        }
        return false
    }

    private fun dispatchVerticalFeedSwipe(
        isTikTok: Boolean,
        swipeUp: Boolean,
        w: Int,
        h: Int
    ): Boolean {
        val x = w * 0.28f
        val y1 = if (swipeUp) h * 0.62f else h * 0.22f
        val y2 = if (swipeUp) h * 0.14f else h * 0.70f
        val beforeAnchor = if (isTikTok) captureTikTokPhotoPostAnchor(collectWindowRoots(), w, h) else null

        if (beforeAnchor == null) {
            return performSwipe(x, y1, x, y2, 180L)
        }

        return performSwipe(
            x, y1, x, y2, 180L,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.postDelayed({
                        if (!GestureBridge.isCameraRunning || GestureBridge.isPaused) return@postDelayed
                        val afterAnchor = captureTikTokPhotoPostAnchor(collectWindowRoots(), w, h)
                        if (afterAnchor != null &&
                            afterAnchor.signature == beforeAnchor.signature &&
                            abs(afterAnchor.anchorY - beforeAnchor.anchorY) <= (h * 0.03f).toInt()
                        ) {
                            // Inner horizontal PhotoViewPager swallowed stroke #1 to abort settling; fire one recovery swipe
                            lastUserGestureMs = SystemClock.uptimeMillis()
                            if (swipeUp) {
                                performSwipe(w * 0.28f, h * 0.56f, w * 0.28f, h * 0.12f, 170L)
                            } else {
                                performSwipe(w * 0.28f, h * 0.24f, w * 0.28f, h * 0.68f, 170L)
                            }
                        }
                    }, 95L)
                }
            }
        )
    }

    private fun captureTikTokPhotoPostAnchor(
        roots: List<AccessibilityNodeInfo>,
        w: Int,
        h: Int
    ): PhotoPostAnchor? {
        var hasPhotoIndicator = false
        var badgeFallbackAnchor: PhotoPostAnchor? = null
        var metaAnchor: PhotoPostAnchor? = null
        var visited = 0

        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null || visited >= 220) return
            visited++

            if (node.isVisibleToUser) {
                val rawText = node.text?.toString()?.trim() ?: ""
                val rawDesc = node.contentDescription?.toString()?.trim() ?: ""
                val viewId = node.viewIdResourceName?.lowercase() ?: ""

                if (rawText.isNotEmpty() || rawDesc.isNotEmpty() || viewId.isNotEmpty()) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (rect.width() > 8 && rect.height() > 8) {
                        val isCounter = rawText.length in 3..7 && PHOTO_CAROUSEL_REGEX.matches(rawText)
                        val normText = if (rawText.isNotEmpty()) normalize(rawText) else ""
                        val normDesc = if (rawDesc.isNotEmpty()) normalize(rawDesc) else ""

                        val matchedCounter = isCounter &&
                            rect.centerY() in (h * 0.12f).toInt()..(h * 0.86f).toInt()
                        val matchedBadge = (normText in PHOTO_MODE_BADGES || normDesc in PHOTO_MODE_BADGES) &&
                            rect.width() <= (w * 0.30f).toInt() &&
                            rect.height() <= (h * 0.07f).toInt() &&
                            rect.centerY() in (h * 0.52f).toInt()..(h * 0.92f).toInt()
                        val matchedViewId = viewId.contains("photo_mode") ||
                            viewId.contains("post_mode") ||
                            viewId.contains("photo_view_pager") ||
                            viewId.contains("image_pager") ||
                            viewId.contains("photo_dot")

                        if (matchedCounter || matchedBadge || matchedViewId) {
                            hasPhotoIndicator = true
                            if (badgeFallbackAnchor == null) {
                                val sig = when {
                                    matchedBadge -> "photo_badge"
                                    matchedViewId -> viewId.substringAfterLast('/')
                                    else -> "photo_counter"
                                }
                                badgeFallbackAnchor = PhotoPostAnchor(sig, rect.centerY())
                            }
                        }

                        if (metaAnchor == null &&
                            !isCounter &&
                            normText.length >= 3 &&
                            normText !in PHOTO_MODE_BADGES &&
                            normText !in TIKTOK_BOTTOM_NAV_LABELS &&
                            rect.centerY() in (h * 0.66f).toInt()..(h * 0.90f).toInt() &&
                            rect.centerX() < (w * 0.78f).toInt()
                        ) {
                            metaAnchor = PhotoPostAnchor(normText.take(32), rect.centerY())
                        }
                    }
                }
            }

            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
            }
        }

        roots.forEach { scan(it) }
        return if (hasPhotoIndicator) (metaAnchor ?: badgeFallbackAnchor) else null
    }

    private fun performSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        callback: GestureResultCallback? = null
    ): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, callback, null)
    }

    /**
     * Drags crisply from y1 to y2 (195ms), then holds/brakes with a 1px micro-step over 115ms (>100ms
     * VelocityTracker horizon) before lifting so fling momentum is 0 px/s without sluggish delay.
     */
    private fun performZeroFlingDrag(
        x: Float,
        y1: Float,
        y2: Float,
        dragDurationMs: Long = 195L,
        brakeDurationMs: Long = 115L
    ): Boolean {
        val dragPath = Path().apply {
            moveTo(x, y1)
            lineTo(x, y2)
        }
        val dragStroke = GestureDescription.StrokeDescription(dragPath, 0L, dragDurationMs, true)
        val dragGesture = GestureDescription.Builder().addStroke(dragStroke).build()
        val endDriftY = y2 + if (y2 < y1) -1f else 1f

        return dispatchGesture(
            dragGesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    val brakePath = Path().apply {
                        moveTo(x, y2)
                        lineTo(x, endDriftY)
                    }
                    val brakeStroke = dragStroke.continueStroke(brakePath, 0L, brakeDurationMs, false)
                    val brakeGesture = GestureDescription.Builder().addStroke(brakeStroke).build()
                    dispatchGesture(brakeGesture, null, null)
                }
            },
            null
        )
    }

    private fun performSmoothHorizontalSwipe(
        x1: Float,
        x2: Float,
        y: Float,
        durationMs: Long
    ): Boolean {
        val dx = x2 - x1
        val path = Path().apply {
            moveTo(x1, y)
            lineTo(x1 + dx * 0.12f, y)
            lineTo(x1 + dx * 0.55f, y)
            lineTo(x2, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun performDoubleTap(x: Float, y: Float): Boolean {
        lastUserGestureMs = SystemClock.uptimeMillis()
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
