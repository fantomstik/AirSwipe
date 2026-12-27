package com.airswipe.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult

class HandLandmarkerHelper(
    private val context: Context,
    private val onResult: (HandLandmarkerResult, Long) -> Unit,
    private val onError: (String) -> Unit
) {
    private var handLandmarker: HandLandmarker? = null

    fun setup(): Boolean {
        return try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .setDelegate(Delegate.CPU)
                .build()

            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.58f)
                .setMinHandPresenceConfidence(0.58f)
                .setMinTrackingConfidence(0.55f)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setResultListener { result, _ ->
                    onResult(result, result.timestampMs())
                }
                .setErrorListener { error ->
                    Log.e("HandLandmarkerHelper", "MediaPipe error", error)
                    onError(error.message ?: "Lỗi nhận diện bàn tay")
                }
                .build()

            handLandmarker = HandLandmarker.createFromOptions(context, options)
            true
        } catch (e: Exception) {
            Log.e("HandLandmarkerHelper", "Failed to initialize HandLandmarker", e)
            onError("Không thể khởi tạo AI nhận diện tay: ${e.message}")
            false
        }
    }

    fun detectAsync(bitmap: Bitmap, timestampMs: Long) {
        val landmarker = handLandmarker ?: return
        try {
            val mpImage = BitmapImageBuilder(bitmap).build()
            landmarker.detectAsync(mpImage, timestampMs)
        } catch (e: Exception) {
            Log.e("HandLandmarkerHelper", "detectAsync error", e)
        }
    }

    fun close() {
        try {
            handLandmarker?.close()
        } catch (_: Exception) {
        } finally {
            handLandmarker = null
        }
    }
}
