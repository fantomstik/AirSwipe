package com.airswipe.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.airswipe.app.service.AccessibilityHelper
import com.airswipe.app.service.AirSwipeCameraService
import com.airswipe.app.service.GestureBridge

class TileTrampolineActivity : AppCompatActivity() {

    companion object {
        const val ACTION_QUICK_RESUME = "com.airswipe.app.ACTION_QUICK_RESUME"
        const val ACTION_START_CAMERA_ONLY = "com.airswipe.app.ACTION_START_CAMERA_ONLY"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCamera) {
            Toast.makeText(
                this,
                "Vui lòng cấp quyền Camera cho AirSwipe trước",
                Toast.LENGTH_SHORT
            ).show()
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            finish()
            return
        }

        if (intent?.action == ACTION_START_CAMERA_ONLY || GestureBridge.accessibilityService != null) {
            AccessibilityHelper.cancelBankingResumeNotification(this)
            AirSwipeCameraService.start(this)
            Toast.makeText(this, "⚡ Đã bật AirSwipe", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Try 0-screen instant enable if WRITE_SECURE_SETTINGS was granted via ADB/Shizuku
        GestureBridge.pendingQuickResumeMs = SystemClock.uptimeMillis()
        GestureBridge.pendingAutoExitSettings = true
        if (AccessibilityHelper.tryEnableViaSecureSettingsIfGranted(this)) {
            GestureBridge.pendingAutoExitSettings = false
            Toast.makeText(this, "⚡ Đã bật lại Trợ năng & AirSwipe!", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Otherwise jump directly to Accessibility Settings with AirSwipe highlighted;
        // once user flips switch ON, onServiceConnected auto-starts AirSwipe & auto-exits Settings!
        Toast.makeText(
            this,
            "Gạt bật AirSwipe — sẽ tự chạy & quay lại ngay!",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(AccessibilityHelper.createHighlightedAccessibilityIntent(this))
        } catch (_: Exception) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }

        finish()
    }
}
