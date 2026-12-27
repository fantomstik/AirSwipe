package com.airswipe.app.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.airswipe.app.data.GestureAction
import java.text.Normalizer

class VoiceCommandManager(
    private val context: Context,
    private val onStatusChanged: (String) -> Unit,
    private val onAction: (label: String, action: GestureAction) -> Unit,
    private val onClickText: (targetText: String) -> Unit
) {
    companion object {
        private const val TAG = "VoiceCommandManager"
        private val CLICK_REGEX = Regex(
            "(?:^|\\s)(?:click|clip|kich|clich|lich|tich|bam|nhan|an|chon|mo)\\s+([a-z0-9]+(?:\\s+[a-z0-9]+)?)$"
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var active = false
    private var isListening = false
    private var lastCommandMs = 0L

    private val restartRunnable = Runnable {
        if (active) startListeningNow()
    }

    fun start() {
        if (active) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onStatusChanged("Chưa cấp quyền Micro")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStatusChanged("Máy chưa có Dịch vụ giọng nói Google")
            return
        }
        active = true
        mainHandler.post {
            ensureRecognizer()
            startListeningNow()
        }
    }

    fun stop() {
        active = false
        isListening = false
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.post {
            destroyRecognizer()
            onStatusChanged("Đã tắt giọng nói")
        }
    }

    private fun ensureRecognizer() {
        if (speechRecognizer != null) return
        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    onStatusChanged("🎙️ Đang nghe (hô Lên / Xuống / Tiếp / Click...)")
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    isListening = false
                }

                override fun onError(error: Int) {
                    isListening = false
                    if (!active) return

                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                            scheduleRestart(100L)
                        }
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                            try { speechRecognizer?.cancel() } catch (_: Exception) {}
                            scheduleRestart(400L)
                        }
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                            onStatusChanged("Thiếu quyền Micro (9)")
                            scheduleRestart(1500L)
                        }
                        else -> {
                            onStatusChanged("Mic: ${errorToText(error)}")
                            destroyRecognizer()
                            scheduleRestart(800L)
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!matches.isNullOrEmpty()) {
                        onStatusChanged("🎙️ Nghe: \"${matches[0]}\"")
                        handleSpokenCandidates(matches)
                    }
                    scheduleRestart(120L)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!matches.isNullOrEmpty()) {
                        val heard = matches[0]
                        val norm = normalize(heard)
                        if (norm.isNotEmpty()) {
                            onStatusChanged("🎙️ Đang nghe: \"$heard\"")
                        }
                        if (tryInstantCommand(norm, isFinal = false)) {
                            isListening = false
                            try { speechRecognizer?.cancel() } catch (_: Exception) {}
                            onStatusChanged("⚡ Nhận ngay: \"$heard\"")
                            scheduleRestart(220L)
                        }
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            speechRecognizer = recognizer
        } catch (e: Exception) {
            Log.e(TAG, "createSpeechRecognizer failed", e)
            onStatusChanged("Lỗi khởi tạo Mic: ${e.message}")
            speechRecognizer = null
        }
    }

    private fun destroyRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        isListening = false
    }

    private fun startListeningNow() {
        if (!active) return
        ensureRecognizer()
        val recognizer = speechRecognizer ?: run {
            scheduleRestart(1000L)
            return
        }
        if (isListening) return

        try {
            // Do NOT set aggressive silence extras — let Google ASR's native VAD run while partial results trigger instantly!
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }
            isListening = true
            recognizer.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            destroyRecognizer()
            scheduleRestart(800L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!active) return
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun tryInstantCommand(norm: String, isFinal: Boolean): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastCommandMs < 550L) return false

        // 1. Click command (explicit "click/bấm <x>", "chương tiếp/trước", or standalone "tiếp"/"trước" on final)
        val clickTarget = extractClickTarget(norm, isFinal)
        if (clickTarget != null) {
            lastCommandMs = now
            onClickText(clickTarget)
            return true
        }

        // 2. Direction command (explicit phrases instant; standalone 1-word only on final utterance)
        val dir = matchDirectionCommand(norm, isFinal)
        if (dir != null) {
            lastCommandMs = now
            onAction("Giọng nói: ${dir.first}", dir.second)
            return true
        }

        // 3. Back / Like
        if (norm.endsWith("quay lai") || norm.endsWith("tro lai")) {
            lastCommandMs = now
            onAction("Giọng nói: Quay lại", GestureAction.BACK)
            return true
        }
        if (norm.endsWith("tha tim")) {
            lastCommandMs = now
            onAction("Giọng nói: Thả tim", GestureAction.DOUBLE_TAP_CENTER)
            return true
        }

        return false
    }

    private fun handleSpokenCandidates(candidates: List<String>) {
        val now = System.currentTimeMillis()
        if (now - lastCommandMs < 500L) return

        for (raw in candidates) {
            val norm = normalize(raw)
            if (norm.isEmpty()) continue

            if (tryInstantCommand(norm, isFinal = true)) return

            if (norm == "dung" || norm == "tam dung" || norm == "phat" || norm == "tiep tuc") {
                lastCommandMs = now
                onAction("Giọng nói: Chạm giữa", GestureAction.TAP_CENTER)
                return
            }
            if (norm == "back") {
                lastCommandMs = now
                onAction("Giọng nói: Quay lại", GestureAction.BACK)
                return
            }
        }
    }

    private fun extractClickTarget(norm: String, isFinal: Boolean): String? {
        val words = norm.split(" ").filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val last = words.last()
        val lastTwo = if (words.size >= 2) "${words[words.size - 2]} $last" else ""

        if (lastTwo == "chuong tiep" || lastTwo == "trang tiep" || lastTwo == "bai tiep" ||
            (isFinal && words.size == 1 && last == "tiep")
        ) {
            return "tiep"
        }
        if (lastTwo == "chuong truoc" || lastTwo == "trang truoc" || lastTwo == "bai truoc" ||
            (isFinal && words.size == 1 && last == "truoc")
        ) {
            return "truoc"
        }

        val m = CLICK_REGEX.find(norm) ?: return null
        val target = m.groupValues[1].trim()
        return if (target.length >= 2) target else null
    }

    private fun matchDirectionCommand(norm: String, isFinal: Boolean): Pair<String, GestureAction>? {
        val words = norm.split(" ").filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val last = words.last()
        val lastTwo = if (words.size >= 2) "${words[words.size - 2]} $last" else ""
        val singleFinal = isFinal && words.size == 1

        return when {
            lastTwo == "luot len" || lastTwo == "vuot len" || lastTwo == "keo len" ||
                lastTwo == "cuon xuong" || lastTwo == "len di" || (singleFinal && last == "len") ->
                "Lướt lên" to GestureAction.SWIPE_UP

            lastTwo == "luot xuong" || lastTwo == "vuot xuong" || lastTwo == "keo xuong" ||
                lastTwo == "cuon len" || lastTwo == "xuong di" || (singleFinal && last == "xuong") ->
                "Lướt xuống" to GestureAction.SWIPE_DOWN

            lastTwo == "luot trai" || lastTwo == "vuot trai" || lastTwo == "qua trai" ||
                lastTwo == "sang trai" || (singleFinal && last == "trai") ->
                "Lướt trái" to GestureAction.SWIPE_LEFT

            lastTwo == "luot phai" || lastTwo == "vuot phai" || lastTwo == "qua phai" ||
                lastTwo == "sang phai" || (singleFinal && last == "phai") ->
                "Lướt phải" to GestureAction.SWIPE_RIGHT

            else -> null
        }
    }

    private fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("đ", "d")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun errorToText(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Lỗi Micro (1)"
        SpeechRecognizer.ERROR_CLIENT -> "Lỗi Client (5)"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Thiếu quyền Micro (9)"
        SpeechRecognizer.ERROR_NETWORK -> "Cần mạng Internet (2)"
        SpeechRecognizer.ERROR_NO_MATCH -> "Không nghe rõ (7)"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Mic đang bận (8)"
        SpeechRecognizer.ERROR_SERVER -> "Lỗi Google (4)"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Chờ giọng nói (6)"
        else -> "Mã lỗi $code"
    }
}
