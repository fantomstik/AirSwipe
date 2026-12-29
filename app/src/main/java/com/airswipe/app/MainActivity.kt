package com.airswipe.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.airswipe.app.data.AppPreferences
import com.airswipe.app.data.GestureAction
import com.airswipe.app.data.GestureType
import com.airswipe.app.service.AccessibilityHelper
import com.airswipe.app.service.AirSwipeCameraService
import com.airswipe.app.service.GestureBridge
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: AppPreferences

    private lateinit var tvStatus: TextView
    private lateinit var tvLastEvent: TextView
    private lateinit var tvVoiceStatus: TextView
    private lateinit var btnToggleService: Button
    private lateinit var tvBankModeStatus: TextView
    private lateinit var btnBankFastToggle: Button
    private lateinit var tvCameraPerm: TextView
    private lateinit var tvMicPerm: TextView
    private lateinit var tvOverlayPerm: TextView
    private lateinit var tvAccessPerm: TextView
    private lateinit var tvBatteryPerm: TextView
    private val mappingValueViews = mutableMapOf<GestureType, TextView>()

    private val stateListener: () -> Unit = {
        runOnUiThread { refreshUiState() }
    }

    private val requestPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshUiState()
        if (GestureBridge.isCameraRunning && hasMicPermission()) {
            AirSwipeCameraService.refreshVoice(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AppPreferences(this)
        setContentView(buildContentView())
        requestNeededRuntimePermissions()
    }

    override fun onStart() {
        super.onStart()
        GestureBridge.addStateListener(stateListener)
        refreshUiState()
    }

    override fun onStop() {
        GestureBridge.removeStateListener(stateListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshUiState()
    }

    private fun requestNeededRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (!hasCameraPermission()) needed.add(Manifest.permission.CAMERA)
        if (!hasMicPermission()) needed.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            requestPermissionsLauncher.launch(needed.toTypedArray())
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this)

    private fun isBatteryOptimizationIgnored(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun refreshUiState() {
        val running = GestureBridge.isCameraRunning
        val paused = GestureBridge.isPaused

        tvStatus.text = when {
            running && paused -> "Trạng thái: Đang tạm dừng"
            running && GestureBridge.isGesturesLocked -> "Trạng thái: Đang bật (🔒 Đã khóa cử chỉ tay)"
            running -> "Trạng thái: Đang bật"
            else -> "Trạng thái: Đang tắt"
        }
        tvStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (running && !paused) R.color.status_on else R.color.status_off
            )
        )
        tvLastEvent.text = "Gần nhất: ${GestureBridge.lastStatusText}"
        tvVoiceStatus.text = "Giọng nói: ${GestureBridge.voiceStatusText}"
        btnToggleService.text = if (running) "Tắt AirSwipe" else "Bật AirSwipe"

        tvCameraPerm.text = if (hasCameraPermission()) "Đã cấp" else "Chưa cấp (bấm để cấp)"
        tvCameraPerm.setTextColor(ContextCompat.getColor(this, if (hasCameraPermission()) R.color.status_on else R.color.danger))

        tvMicPerm.text = if (hasMicPermission()) "Đã cấp (dùng điều khiển giọng nói)" else "Chưa cấp (bấm để cấp Micro)"
        tvMicPerm.setTextColor(ContextCompat.getColor(this, if (hasMicPermission()) R.color.status_on else R.color.text_secondary))

        tvOverlayPerm.text = if (hasOverlayPermission()) "Đã bật (dùng Con trỏ & báo ✋)" else "Chưa bật (bấm để bật Hiển thị trên app khác)"
        tvOverlayPerm.setTextColor(ContextCompat.getColor(this, if (hasOverlayPermission()) R.color.status_on else R.color.text_secondary))

        val hasAccess = GestureBridge.accessibilityService != null
        tvAccessPerm.text = if (hasAccess) "Đã bật (bấm nếu muốn cài thêm Phím tắt Âm lượng)" else "Đang tắt — Dùng Ngân hàng OK (bấm để bật nhanh)"
        tvAccessPerm.setTextColor(ContextCompat.getColor(this, if (hasAccess) R.color.status_on else R.color.danger))

        if (hasAccess) {
            tvBankModeStatus.text = "⚠️ Quyền Trợ năng đang BẬT — Bấm nút dưới để gỡ ngay trong 0.1 giây khi cần mở Ngân hàng / VNeID."
            tvBankModeStatus.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            btnBankFastToggle.text = "🏦 Tắt ngay Trợ năng (Vào App Ngân hàng)"
        } else {
            tvBankModeStatus.text = "✅ Quyền Trợ năng đang TẮT — Mọi app Ngân hàng / VNeID dùng hoàn toàn bình thường!"
            tvBankModeStatus.setTextColor(ContextCompat.getColor(this, R.color.status_on))
            btnBankFastToggle.text = "⚡ Bật nhanh Trợ năng & Chạy AirSwipe"
        }

        val batteryOk = isBatteryOptimizationIgnored()
        tvBatteryPerm.text = if (batteryOk) "Đã tối ưu cho chạy nền" else "Nên tắt giới hạn pin (bấm)"
        tvBatteryPerm.setTextColor(ContextCompat.getColor(this, if (batteryOk) R.color.status_on else R.color.text_secondary))

        for (type in GestureType.entries) {
            mappingValueViews[type]?.text = prefs.getActionFor(type).label
        }
    }

    private fun buildContentView(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.surface))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(36))
        }

        root.addView(TextView(this).apply {
            text = "AirSwipe v3.8"
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        root.addView(TextView(this).apply {
            text = "Tự bỏ qua quảng cáo TikTok đa tầng • Chế độ Ngân hàng 1 chạm • Vẫy ✋ mượt"
            textSize = 13.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(2), 0, dp(14))
        })

        // 1. Control Card
        root.addView(makeCard { card ->
            tvStatus = TextView(this).apply {
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            }
            card.addView(tvStatus)

            tvLastEvent = TextView(this).apply {
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(4), 0, dp(2))
            }
            card.addView(tvLastEvent)

            tvVoiceStatus = TextView(this).apply {
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.primary))
                setPadding(0, 0, 0, dp(12))
            }
            card.addView(tvVoiceStatus)

            btnToggleService = Button(this).apply {
                text = "Bật AirSwipe"
                setOnClickListener { onToggleServiceClicked() }
            }
            card.addView(btnToggleService)

            card.addView(TextView(this).apply {
                text = "Điểm mới v3.8:\n" +
                    "• Sửa triệt để lỗi vẫy lên không qua bài mới khi gặp chuỗi ảnh TikTok: dời luồng vuốt sang hành lang sạch (0.28w, 0.62h → 0.14h) né hoàn toàn thanh chấm trượt ảnh, tự bù nhịp nếu chuỗi ảnh đang tự lướt ngang & khóa quét quảng cáo khi đang vuốt.\n" +
                    "• Tự động bỏ qua quảng cáo TikTok siêu chuẩn: quét đa nhịp sau mỗi lần lướt, tự bấm \"Bỏ qua\" quảng cáo mở app và tự vuốt qua quảng cáo.\n" +
                    "• Chế độ Ngân hàng 1 chạm & cuộn web đúng 1 trang (giữ lại 1–2 dòng cuối trang cũ)."
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(10), 0, 0)
            })
        })

        // 2. Banking Mode & Instant Accessibility Toggle Card
        root.addView(makeSectionTitle("🏦 Chế độ Ngân hàng — Tắt/Bật Trợ năng siêu tốc"))
        root.addView(makeCard { card ->
            tvBankModeStatus = TextView(this).apply {
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(10))
            }
            card.addView(tvBankModeStatus)

            btnBankFastToggle = Button(this).apply {
                setOnClickListener { onBankFastToggleClicked() }
            }
            card.addView(btnBankFastToggle)

            addDivider(card)
            card.addView(makeSwitchRow("Tắt AirSwipe là gỡ luôn Trợ năng (vào Ngân hàng ngay)", prefs.disableAccessibilityOnStop) {
                prefs.disableAccessibilityOnStop = it
            })
            addDivider(card)
            card.addView(makeSwitchRow("Tự động gỡ Trợ năng ngay khi mở App Ngân hàng / VNeID", prefs.autoDisableOnBankingApps) {
                prefs.autoDisableOnBankingApps = it
            })
            addDivider(card)
            card.addView(makeSwitchRow("Tự chạy AirSwipe & thoát Cài đặt ngay khi vừa gạt bật Trợ năng", prefs.autoStartOnAccessibilityConnected) {
                prefs.autoStartOnAccessibilityConnected = it
            })

            card.addView(TextView(this).apply {
                text = "💡 Mẹo bật lại trong 1 giây không cần vào Cài đặt:\n" +
                    "Khi mở mục Trợ năng của AirSwipe, hãy gạt bật thêm dòng \"Phím tắt AirSwipe\" (Giữ 2 nút Âm lượng 3 giây hoặc Nút nổi). Từ đó bạn bật/tắt Trợ năng ở bất cứ đâu chỉ mất 1 giây!"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.primary))
                setPadding(0, dp(8), 0, 0)
            })
        })

        // 3. Smart Features Card
        root.addView(makeSectionTitle("Tính năng thông minh"))
        root.addView(makeCard { card ->
            card.addView(makeSwitchRow("Con trỏ Pointer (Trỏ ☝️ di chuột, Nắm ✊ click)", prefs.pointerModeEnabled) {
                prefs.pointerModeEnabled = it
            })
            addDivider(card)
            card.addView(makeSwitchRow("Giọng nói tức thì (Lướt & Click chữ)", prefs.voiceControlEnabled) {
                prefs.voiceControlEnabled = it
                AirSwipeCameraService.refreshVoice(this)
            })
            addDivider(card)
            card.addView(makeSwitchRow("Tự bỏ qua quảng cáo TikTok / Facebook (Được tài trợ / Bỏ qua / CTA)", prefs.autoSkipAdsEnabled) {
                prefs.autoSkipAdsEnabled = it
            })
            addDivider(card)
            card.addView(makeSwitchRow("TikTok: Vẫy bất kỳ hướng nào cũng qua bài mới (không lật ảnh)", prefs.tiktokForceVerticalOnPhotoPosts) {
                prefs.tiktokForceVerticalOnPhotoPosts = it
            })
        })

        // 4. Permissions Card
        root.addView(makeSectionTitle("Quyền cần thiết"))
        root.addView(makeCard { card ->
            tvCameraPerm = addClickableRow(card, "1. Quyền Camera trước") {
                requestNeededRuntimePermissions()
            }
            addDivider(card)
            tvAccessPerm = addClickableRow(card, "2. Quyền Trợ năng & Phím tắt bật nhanh") {
                openFastAccessibilitySettings(autoExitOnConnect = false)
            }
            addDivider(card)
            tvOverlayPerm = addClickableRow(card, "3. Hiển thị trên ứng dụng khác (Con trỏ & báo ✋)") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            addDivider(card)
            tvMicPerm = addClickableRow(card, "4. Quyền Micro (cho Giọng nói)") {
                requestNeededRuntimePermissions()
            }
            addDivider(card)
            tvBatteryPerm = addClickableRow(card, "5. Chạy nền không bị tắt ngầm") {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        })

        // 4. Gesture Mapping Card
        root.addView(makeSectionTitle("Tùy chỉnh hành động cho từng cử chỉ"))
        root.addView(makeCard { card ->
            GestureType.entries.forEachIndexed { idx, type ->
                if (idx > 0) addDivider(card)
                val valueTv = addClickableRow(card, type.label) {
                    showActionPicker(type)
                }
                mappingValueViews[type] = valueTv
            }
        })

        // 5. Tuning Card
        root.addView(makeSectionTitle("Tinh chỉnh độ nhạy & pin"))
        root.addView(makeCard { card ->
            val tvSens = TextView(this).apply {
                text = "Độ nhạy vẫy tay ✋: ${prefs.sensitivity}/10"
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            }
            card.addView(tvSens)
            card.addView(SeekBar(this).apply {
                max = 9
                progress = prefs.sensitivity - 1
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        val v = p + 1
                        prefs.sensitivity = v
                        tvSens.text = "Độ nhạy vẫy tay ✋: $v/10"
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })

            val tvCooldown = TextView(this).apply {
                text = "Thời gian nghỉ sau mỗi lần vẫy: ${prefs.cooldownMs} ms"
                textSize = 14f
                setPadding(0, dp(10), 0, 0)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            }
            card.addView(tvCooldown)
            card.addView(SeekBar(this).apply {
                max = 29 // 350..1800 step 50
                progress = ((prefs.cooldownMs - 350) / 50).coerceIn(0, 29)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        val ms = 350 + p * 50
                        prefs.cooldownMs = ms
                        tvCooldown.text = "Thời gian nghỉ sau mỗi lần vẫy: $ms ms"
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })

            val tvHold = TextView(this).apply {
                text = "Giữ yên cử chỉ tĩnh (👍 / ✌️ / 🤟): ${prefs.staticHoldMs} ms"
                textSize = 14f
                setPadding(0, dp(10), 0, 0)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            }
            card.addView(tvHold)
            card.addView(SeekBar(this).apply {
                max = 23 // 350..1500 step 50
                progress = ((prefs.staticHoldMs - 350) / 50).coerceIn(0, 23)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        val ms = 350 + p * 50
                        prefs.staticHoldMs = ms
                        tvHold.text = "Giữ yên cử chỉ tĩnh (👍 / ✌️ / 🤟): $ms ms"
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })

            addDivider(card)
            card.addView(makeSwitchRow("Hiện tên cử chỉ / lệnh giọng nói (Toast)", prefs.showToastFeedback) {
                prefs.showToastFeedback = it
            })
            addDivider(card)
            card.addView(makeSwitchRow("Rung nhẹ khi nhận lệnh", prefs.vibrateEnabled) {
                prefs.vibrateEnabled = it
            })
            addDivider(card)
            card.addView(makeSwitchRow("Tiết kiệm pin (giảm FPS camera)", prefs.batterySaverMode) {
                prefs.batterySaverMode = it
            })
        })

        scroll.addView(root)
        return scroll
    }

    private fun onToggleServiceClicked() {
        if (GestureBridge.isCameraRunning) {
            AirSwipeCameraService.stop(this)
            return
        }
        if (!hasCameraPermission()) {
            requestNeededRuntimePermissions()
            Toast.makeText(this, "Cần cấp quyền Camera trước", Toast.LENGTH_SHORT).show()
            return
        }
        if (GestureBridge.accessibilityService == null) {
            openFastAccessibilitySettings(autoExitOnConnect = true)
            return
        }
        if (prefs.voiceControlEnabled && !hasMicPermission()) {
            requestNeededRuntimePermissions()
            Toast.makeText(this, "Hãy cấp thêm quyền Micro để dùng điều khiển giọng nói", Toast.LENGTH_LONG).show()
        }
        AirSwipeCameraService.start(this)
    }

    private fun onBankFastToggleClicked() {
        if (GestureBridge.accessibilityService != null) {
            GestureBridge.disableAccessibilityNow(showResumeNotification = true)
            Toast.makeText(this, "🏦 Đã tắt Trợ năng ngay — Mở Ngân hàng bình thường!", Toast.LENGTH_SHORT).show()
            refreshUiState()
        } else {
            if (!hasCameraPermission()) {
                requestNeededRuntimePermissions()
                Toast.makeText(this, "Cần cấp quyền Camera trước", Toast.LENGTH_SHORT).show()
                return
            }
            openFastAccessibilitySettings(autoExitOnConnect = true)
        }
    }

    private fun openFastAccessibilitySettings(autoExitOnConnect: Boolean) {
        GestureBridge.pendingQuickResumeMs = SystemClock.uptimeMillis()
        GestureBridge.pendingAutoExitSettings = autoExitOnConnect
        if (AccessibilityHelper.tryEnableViaSecureSettingsIfGranted(this)) {
            GestureBridge.pendingAutoExitSettings = false
            Toast.makeText(this, "⚡ Đã bật Trợ năng & khởi động AirSwipe!", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(
            this,
            if (autoExitOnConnect) "Gạt bật AirSwipe — sẽ tự chạy & quay lại ngay!" else "Chọn AirSwipe để bật hoặc gạt thêm Phím tắt Âm lượng",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(AccessibilityHelper.createHighlightedAccessibilityIntent(this))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    private fun showActionPicker(type: GestureType) {
        val actions = GestureAction.entries
        val labels = actions.map { it.label }.toTypedArray()
        val currentIdx = actions.indexOf(prefs.getActionFor(type)).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(type.label)
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                prefs.setActionFor(type, actions[which])
                refreshUiState()
                dialog.dismiss()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun makeSectionTitle(title: String): TextView {
        return TextView(this).apply {
            text = title
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(dp(4), dp(14), dp(4), dp(6))
        }
    }

    private fun makeCard(builder: (LinearLayout) -> Unit): MaterialCardView {
        val card = MaterialCardView(this).apply {
            radius = dp(14).toFloat()
            cardElevation = dp(1).toFloat()
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_bg))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(4)
            }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        builder(inner)
        card.addView(inner)
        return card
    }

    private fun addClickableRow(
        parent: LinearLayout,
        title: String,
        onClick: () -> Unit
    ): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        val valueTv = TextView(this).apply {
            textSize = 13.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(2), 0, 0)
        }
        row.addView(valueTv)
        parent.addView(row)
        return valueTv
    }

    private fun makeSwitchRow(
        label: String,
        checked: Boolean,
        onChanged: (Boolean) -> Unit
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            addView(TextView(context).apply {
                text = label
                textSize = 14.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(MaterialSwitch(context).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
            })
        }
    }

    private fun addDivider(parent: LinearLayout) {
        parent.addView(View(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.divider))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                1
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
