package com.airswipe.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.util.Size
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.airswipe.app.MainActivity
import com.airswipe.app.R
import com.airswipe.app.data.AppPreferences
import com.airswipe.app.engine.EngineEvent
import com.airswipe.app.engine.GestureDetectorEngine
import com.airswipe.app.engine.HandLandmarkerHelper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class AirSwipeCameraService : LifecycleService() {

    companion object {
        private const val TAG = "AirSwipeCameraService"
        private const val CHANNEL_ID = "airswipe_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.airswipe.app.ACTION_START"
        const val ACTION_STOP = "com.airswipe.app.ACTION_STOP"
        const val ACTION_BANK_OFF = "com.airswipe.app.ACTION_BANK_OFF"
        const val ACTION_TOGGLE_PAUSE = "com.airswipe.app.ACTION_TOGGLE_PAUSE"
        const val ACTION_REFRESH_VOICE = "com.airswipe.app.ACTION_REFRESH_VOICE"
        private const val EXTRA_SKIP_A11Y_DISABLE = "skip_a11y_disable"

        fun start(context: Context) {
            val intent = Intent(context, AirSwipeCameraService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context, skipAccessibilityDisable: Boolean = false) {
            val intent = Intent(context, AirSwipeCameraService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_SKIP_A11Y_DISABLE, skipAccessibilityDisable)
            }
            context.startService(intent)
        }

        fun refreshVoice(context: Context) {
            if (!GestureBridge.isCameraRunning) return
            val intent = Intent(context, AirSwipeCameraService::class.java).apply {
                action = ACTION_REFRESH_VOICE
            }
            context.startService(intent)
        }
    }

    private lateinit var prefs: AppPreferences
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var pointerOverlay: PointerOverlayManager
    private lateinit var voiceManager: VoiceCommandManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private val gestureEngine = GestureDetectorEngine()

    private var handLandmarkerHelper: HandLandmarkerHelper? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var lastFrameProcessedMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        cameraExecutor = Executors.newSingleThreadExecutor()
        pointerOverlay = PointerOverlayManager(this)
        voiceManager = VoiceCommandManager(
            context = this,
            onStatusChanged = { st ->
                GestureBridge.voiceStatusText = st
                GestureBridge.notifyStateChanged()
            },
            onAction = { label, action ->
                if (prefs.vibrateEnabled) vibrateShort()
                val ok = GestureBridge.dispatchAction(label, action)
                if (prefs.showToastFeedback) {
                    val msg = if (ok) label else "$label (chưa bật Trợ năng)"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            },
            onClickText = { targetText ->
                if (prefs.vibrateEnabled) vibrateShort()
                val clicked = GestureBridge.dispatchClickByText(targetText)
                if (!clicked && (targetText == "tiep" || targetText == "truoc")) {
                    val fallbackAction = if (targetText == "tiep") {
                        com.airswipe.app.data.GestureAction.SWIPE_UP
                    } else {
                        com.airswipe.app.data.GestureAction.SWIPE_DOWN
                    }
                    val label = if (targetText == "tiep") "Giọng nói: Tiếp" else "Giọng nói: Trước"
                    val swiped = GestureBridge.dispatchAction(label, fallbackAction)
                    if (prefs.showToastFeedback) {
                        val msg = if (swiped) label else "$label (chưa bật Trợ năng)"
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                } else if (prefs.showToastFeedback) {
                    val msg = if (clicked) "Click: $targetText" else "Không tìm thấy nút \"$targetText\""
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        )
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                val skipA11y = intent.getBooleanExtra(EXTRA_SKIP_A11Y_DISABLE, false)
                stopSelfCleanly(
                    disableAccessibility = !skipA11y && prefs.disableAccessibilityOnStop,
                    showBankResumeNotif = false
                )
                return START_NOT_STICKY
            }
            ACTION_BANK_OFF -> {
                Toast.makeText(this, "🏦 Đã tắt Trợ năng — Mở Ngân hàng ngay!", Toast.LENGTH_SHORT).show()
                stopSelfCleanly(disableAccessibility = true, showBankResumeNotif = true)
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                togglePause()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_VOICE -> {
                startForegroundSafe()
                syncVoiceState()
                return START_NOT_STICKY
            }
            else -> {
                AccessibilityHelper.cancelBankingResumeNotification(this)
                startForegroundSafe()
                if (!GestureBridge.isCameraRunning) {
                    GestureBridge.isCameraRunning = true
                    GestureBridge.isPaused = false
                    GestureBridge.isGesturesLocked = false
                    GestureBridge.lastStatusText = "Đang bật — sẵn sàng nhận cử chỉ & giọng nói"
                    initHandLandmarkerAndCamera()
                    syncVoiceState()
                    updateNotification()
                    GestureBridge.notifyStateChanged()
                    AirSwipeTileService.requestTileUpdate(this)
                }
                return START_NOT_STICKY
            }
        }
    }

    private fun startForegroundSafe() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && prefs.voiceControlEnabled && hasMic) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun syncVoiceState() {
        if (GestureBridge.isCameraRunning && !GestureBridge.isPaused && prefs.voiceControlEnabled) {
            voiceManager.start()
        } else {
            voiceManager.stop()
        }
    }

    private fun initHandLandmarkerAndCamera() {
        if (handLandmarkerHelper == null) {
            handLandmarkerHelper = HandLandmarkerHelper(
                context = this,
                onResult = { result, timestampMs ->
                    val events = gestureEngine.process(
                        result = result,
                        timestampMs = timestampMs,
                        sensitivity = prefs.sensitivity,
                        cooldownMs = prefs.cooldownMs,
                        staticHoldMs = prefs.staticHoldMs,
                        pointerEnabled = prefs.pointerModeEnabled,
                        gesturesLocked = GestureBridge.isGesturesLocked
                    )
                    if (events.isNotEmpty()) {
                        mainHandler.post { handleEngineEvents(events) }
                    }
                },
                onError = { err ->
                    GestureBridge.lastStatusText = err
                    GestureBridge.notifyStateChanged()
                }
            )
            if (handLandmarkerHelper?.setup() != true) {
                stopSelfCleanly()
                return
            }
        }
        bindCamera()
    }

    private fun handleEngineEvents(events: List<EngineEvent>) {
        for (ev in events) {
            when (ev) {
                is EngineEvent.SwipeArmedChanged -> {
                    pointerOverlay.setSwipeArmed(ev.armed)
                    if (ev.armed && prefs.vibrateEnabled) vibrateShort(12L)
                }
                is EngineEvent.PointerMove -> {
                    pointerOverlay.updateNormalizedPosition(ev.normX, ev.normY)
                }
                is EngineEvent.PointerClick -> {
                    if (pointerOverlay.isShowing) {
                        pointerOverlay.flashClick()
                        if (prefs.vibrateEnabled) vibrateShort()
                        GestureBridge.dispatchTapAt(pointerOverlay.currentX, pointerOverlay.currentY)
                    }
                }
                is EngineEvent.PointerHide -> {
                    pointerOverlay.hide()
                }
                is EngineEvent.GestureTriggered -> {
                    val action = prefs.getActionFor(ev.gesture)
                    if (prefs.vibrateEnabled) vibrateShort()
                    val ok = GestureBridge.dispatch(ev.gesture, action)
                    if (prefs.showToastFeedback) {
                        val msg = if (action == com.airswipe.app.data.GestureAction.TOGGLE_LOCK) {
                            if (GestureBridge.isGesturesLocked) "🔒 Đã khóa cử chỉ tay" else "🔓 Đã mở khóa cử chỉ tay"
                        } else if (ok) {
                            ev.gesture.label
                        } else {
                            "${ev.gesture.label} (chưa bật Trợ năng)"
                        }
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(320, 240),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                    analyzeFrame(imageProxy)
                }

                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    imageAnalysis
                )
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e)
                GestureBridge.lastStatusText = "Không mở được camera trước (có thể app khác đang dùng)"
                GestureBridge.notifyStateChanged()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        try {
            if (GestureBridge.isPaused) return
            val now = SystemClock.uptimeMillis()
            val minIntervalMs = if (prefs.batterySaverMode) 90L else 42L
            if (now - lastFrameProcessedMs < minIntervalMs) return
            lastFrameProcessedMs = now

            val rawBitmap = imageProxy.toBitmap()
            val rotation = imageProxy.imageInfo.rotationDegrees.toFloat()

            val matrix = Matrix().apply {
                postRotate(rotation)
                postScale(-1f, 1f)
            }

            val oriented = Bitmap.createBitmap(
                rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, false
            )
            if (oriented !== rawBitmap) {
                rawBitmap.recycle()
            }

            handLandmarkerHelper?.detectAsync(oriented, now)
        } catch (e: Exception) {
            Log.e(TAG, "Frame analysis error", e)
        } finally {
            imageProxy.close()
        }
    }

    private fun togglePause() {
        if (!GestureBridge.isCameraRunning) return
        GestureBridge.isPaused = !GestureBridge.isPaused
        if (GestureBridge.isPaused) {
            cameraProvider?.unbindAll()
            pointerOverlay.hide()
            gestureEngine.reset()
            voiceManager.stop()
            GestureBridge.lastStatusText = "Đang tạm dừng (đã giải phóng camera & mic)"
        } else {
            startForegroundSafe()
            bindCamera()
            syncVoiceState()
            GestureBridge.lastStatusText = "Đang bật — sẵn sàng nhận cử chỉ & giọng nói"
        }
        updateNotification()
        GestureBridge.notifyStateChanged()
        AirSwipeTileService.requestTileUpdate(this)
    }

    private fun stopSelfCleanly(
        disableAccessibility: Boolean = false,
        showBankResumeNotif: Boolean = false
    ) {
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        pointerOverlay.hide()
        voiceManager.stop()
        handLandmarkerHelper?.close()
        handLandmarkerHelper = null
        gestureEngine.reset()
        GestureBridge.isCameraRunning = false
        GestureBridge.isPaused = false
        GestureBridge.isGesturesLocked = false
        GestureBridge.lastStatusText = if (disableAccessibility) {
            "🏦 Đã tắt & gỡ Trợ năng (Vào Ngân hàng OK)"
        } else {
            "Đang tắt"
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (disableAccessibility) {
            GestureBridge.disableAccessibilityNow(showResumeNotification = showBankResumeNotif)
        }
        GestureBridge.notifyStateChanged()
        AirSwipeTileService.requestTileUpdate(this)
        stopSelf()
    }

    override fun onDestroy() {
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        pointerOverlay.hide()
        voiceManager.stop()
        handLandmarkerHelper?.close()
        cameraExecutor.shutdown()
        GestureBridge.isCameraRunning = false
        GestureBridge.isPaused = false
        GestureBridge.notifyStateChanged()
        AirSwipeTileService.requestTileUpdate(this)
        super.onDestroy()
    }

    private fun vibrateShort(durationMs: Long = 25L) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(
                    VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AirSwipe Cử chỉ & Giọng nói",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Điều khiển bật/tắt nhanh nhận diện cử chỉ tay và giọng nói"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AirSwipeCameraService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val bankOffIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, AirSwipeCameraService::class.java).apply { action = ACTION_BANK_OFF },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, AirSwipeCameraService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = if (GestureBridge.isPaused) "AirSwipe đang tạm dừng" else "AirSwipe v3.6 đang bật"
        val text = if (GestureBridge.isPaused) {
            "Camera & Mic đã giải phóng. Bấm 🏦 Tắt dùng Bank để vào Ngân hàng."
        } else {
            "Cử chỉ + Giọng nói • Bấm \"🏦 Tắt dùng Bank\" để gỡ Trợ năng ngay"
        }
        val pauseLabel = if (GestureBridge.isPaused) "Tiếp tục" else "Tạm dừng"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hand_wave)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(0, pauseLabel, pauseIntent)
            .addAction(0, "🏦 Tắt dùng Bank", bankOffIntent)
            .addAction(0, "Tắt hẳn", stopIntent)
            .build()
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }
}
