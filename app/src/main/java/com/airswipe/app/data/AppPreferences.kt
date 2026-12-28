package com.airswipe.app.data

import android.content.Context

class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("airswipe_prefs_v3", Context.MODE_PRIVATE)

    var sensitivity: Int
        get() = prefs.getInt("sensitivity", 7).coerceIn(1, 10)
        set(value) = prefs.edit().putInt("sensitivity", value.coerceIn(1, 10)).apply()

    var cooldownMs: Int
        get() = prefs.getInt("cooldown_ms", 650).coerceIn(350, 1800)
        set(value) = prefs.edit().putInt("cooldown_ms", value.coerceIn(350, 1800)).apply()

    var staticHoldMs: Int
        get() = prefs.getInt("static_hold_ms", 550).coerceIn(350, 1500)
        set(value) = prefs.edit().putInt("static_hold_ms", value.coerceIn(350, 1500)).apply()

    var pointerModeEnabled: Boolean
        get() = prefs.getBoolean("pointer_mode_enabled", true)
        set(value) = prefs.edit().putBoolean("pointer_mode_enabled", value).apply()

    var voiceControlEnabled: Boolean
        get() = prefs.getBoolean("voice_control_enabled", true)
        set(value) = prefs.edit().putBoolean("voice_control_enabled", value).apply()

    var autoSkipAdsEnabled: Boolean
        get() = prefs.getBoolean("auto_skip_ads_enabled", true)
        set(value) = prefs.edit().putBoolean("auto_skip_ads_enabled", value).apply()

    var tiktokForceVerticalOnPhotoPosts: Boolean
        get() = prefs.getBoolean("tiktok_force_vertical_photo", false)
        set(value) = prefs.edit().putBoolean("tiktok_force_vertical_photo", value).apply()

    var showToastFeedback: Boolean
        get() = prefs.getBoolean("show_toast_feedback", true)
        set(value) = prefs.edit().putBoolean("show_toast_feedback", value).apply()

    var vibrateEnabled: Boolean
        get() = prefs.getBoolean("vibrate_enabled", true)
        set(value) = prefs.edit().putBoolean("vibrate_enabled", value).apply()

    var batterySaverMode: Boolean
        get() = prefs.getBoolean("battery_saver_mode", false)
        set(value) = prefs.edit().putBoolean("battery_saver_mode", value).apply()

    var disableAccessibilityOnStop: Boolean
        get() = prefs.getBoolean("disable_a11y_on_stop", true)
        set(value) = prefs.edit().putBoolean("disable_a11y_on_stop", value).apply()

    var autoDisableOnBankingApps: Boolean
        get() = prefs.getBoolean("auto_disable_on_banking", true)
        set(value) = prefs.edit().putBoolean("auto_disable_on_banking", value).apply()

    var autoStartOnAccessibilityConnected: Boolean
        get() = prefs.getBoolean("auto_start_on_a11y_connected", true)
        set(value) = prefs.edit().putBoolean("auto_start_on_a11y_connected", value).apply()

    fun getActionFor(type: GestureType): GestureAction {
        val defaultAction = when (type) {
            GestureType.WAVE_UP -> GestureAction.SWIPE_UP
            GestureType.WAVE_DOWN -> GestureAction.SWIPE_DOWN
            GestureType.WAVE_LEFT -> GestureAction.SWIPE_LEFT
            GestureType.WAVE_RIGHT -> GestureAction.SWIPE_RIGHT
            GestureType.THUMB_UP -> GestureAction.DOUBLE_TAP_CENTER
            GestureType.VICTORY -> GestureAction.TAP_CENTER
            GestureType.I_LOVE_YOU -> GestureAction.TOGGLE_LOCK
        }
        return GestureAction.fromNameOrDefault(prefs.getString("action_${type.key}", null), defaultAction)
    }

    fun setActionFor(type: GestureType, action: GestureAction) {
        prefs.edit().putString("action_${type.key}", action.name).apply()
    }
}
