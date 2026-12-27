package com.airswipe.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.airswipe.app.service.AirSwipeCameraService
import com.airswipe.app.service.GestureBridge

class TileTrampolineActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val hasCamera = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCamera || GestureBridge.accessibilityService == null) {
            Toast.makeText(
                this,
                "Vui lòng cấp quyền Camera và Trợ năng cho AirSwipe",
                Toast.LENGTH_SHORT
            ).show()
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } else {
            AirSwipeCameraService.start(this)
            Toast.makeText(this, "Đã bật AirSwipe", Toast.LENGTH_SHORT).show()
        }

        finish()
    }
}
