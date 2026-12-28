package com.airswipe.app.service

import com.airswipe.app.data.GestureAction
import com.airswipe.app.data.GestureType

object GestureBridge {
    @Volatile
    var accessibilityService: AirSwipeAccessibilityService? = null

    @Volatile
    var isCameraRunning: Boolean = false

    @Volatile
    var isPaused: Boolean = false

    @Volatile
    var isGesturesLocked: Boolean = false

    @Volatile
    var lastStatusText: String = "Đang tắt"

    @Volatile
    var voiceStatusText: String = "Chưa bật"

    @Volatile
    var pendingQuickResumeMs: Long = 0L

    @Volatile
    var pendingAutoExitSettings: Boolean = false

    fun disableAccessibilityNow(showResumeNotification: Boolean = true, autoByBank: Boolean = false): Boolean {
        val service = accessibilityService ?: return false
        service.disableAccessibilityCleanly(showResumeNotification, autoByBank)
        return true
    }

    private val listeners = mutableSetOf<() -> Unit>()

    fun addStateListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.add(listener) }
    }

    fun removeStateListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    fun notifyStateChanged() {
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { it.invoke() }
    }

    fun dispatchAction(sourceLabel: String, action: GestureAction): Boolean {
        if (action == GestureAction.TOGGLE_LOCK) {
            isGesturesLocked = !isGesturesLocked
            lastStatusText = if (isGesturesLocked) "Đã KHÓA cử chỉ tay (🤟 để mở)" else "Đã MỞ KHÓA cử chỉ tay"
            notifyStateChanged()
            return true
        }
        lastStatusText = "$sourceLabel → ${action.label}"
        notifyStateChanged()
        val service = accessibilityService ?: return false
        return service.executeAction(action)
    }

    fun dispatch(gesture: GestureType, action: GestureAction): Boolean {
        return dispatchAction(gesture.label, action)
    }

    fun dispatchTapAt(x: Float, y: Float): Boolean {
        lastStatusText = "Con trỏ → Click (${x.toInt()}, ${y.toInt()})"
        notifyStateChanged()
        val service = accessibilityService ?: return false
        return service.performTapAt(x, y)
    }

    fun dispatchClickByText(targetText: String): Boolean {
        val service = accessibilityService ?: return false
        val ok = service.clickNodeByText(targetText)
        lastStatusText = if (ok) "Giọng nói → Click \"$targetText\"" else "Không thấy nút \"$targetText\" trên màn hình"
        notifyStateChanged()
        return ok
    }
}
