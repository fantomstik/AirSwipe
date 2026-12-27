package com.airswipe.app.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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

        private val CLICK_VERBS = setOf(
            "click", "clip", "kich", "clich", "lich", "tich",
            "bam", "nhan", "an", "chon", "mo", "chuyen"
        )
        private val CLICK_FILLERS = setOf(
            "vao", "nut", "muc", "o", "chu", "tab", "phan", "trang"
        )

        // Swipe verbs including common arm's-length Vietnamese ASR phonetic confusions
        private val SWIPE_VERBS = setOf(
            "luot", "vuot", "keo", "gat", "day", "truot", "muot", "luoc"
        )

        // Collocation prefixes before 1-word direction/action words in normal Vietnamese dialogue
        private val BLOCK_BEFORE_PHAI = setOf(
            "khong", "co", "chang", "cha", "dau", "can", "danh", "buoc", "vua", "le", "sai", "ung"
        )
        private val BLOCK_BEFORE_TRAI = setOf(
            "dep", "con", "anh", "em", "ban", "chang", "be", "quy", "hat", "cay"
        )
        private val BLOCK_BEFORE_LEN = setOf(
            "dung", "ngoi", "bay", "nhin", "hien", "vang", "lon", "tang", "moc", "treo", "ao", "day"
        )
        private val BLOCK_BEFORE_XUONG = setOf(
            "ngoi", "nam", "roi", "tut", "ha", "nhay", "buoc", "di", "dat", "de"
        )
        private val BLOCK_BEFORE_TIEP = setOf(
            "noi", "xem", "di", "lam", "nghe", "doc", "choi", "hoc", "ban", "truc", "lien", "gian"
        )
        private val BLOCK_BEFORE_TRUOC = setOf(
            "hom", "luc", "nam", "ngay", "tuan", "thang", "lan", "phia", "dang", "mat", "bua", "ki", "ky"
        )
    }

    private sealed class ParsedVoiceCommand(val signature: String) {
        data class ActionCmd(val label: String, val action: GestureAction) :
            ParsedVoiceCommand("act:${action.name}")

        data class ClickCmd(val targetText: String) :
            ParsedVoiceCommand("click:$targetText")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var active = false
    private var isListening = false

    // Session & watchdog tracking so SpeechRecognizer never hangs or goes deaf
    private var sessionStartedAtMs = 0L
    private var readyReceived = false
    private var endOfSpeechAtMs = 0L
    private var consecutiveErrors = 0

    // Streaming utterance token tracking (executes multiple commands in one stream with 0ms restart gap)
    private var consumedWordIndex = 0
    private var lastObservedWordCount = 0
    private var lastWordArrivalMs = 0L
    private var gapBeforeLatestWordMs = Long.MAX_VALUE

    // Anti-duplicate execution guard across ASR partial revisions
    private var lastExecutedMs = 0L
    private var lastExecutedSignature = ""

    // Fast debounce timers for isolated 1-word commands (260ms) and multi-word Click targets (340ms)
    private var pendingSingleWordCmd: ParsedVoiceCommand? = null
    private var pendingSingleWordTokenEnd: Int = 0
    private var pendingClickTarget: String? = null
    private var pendingClickTokenEnd: Int = 0

    private val restartRunnable = Runnable {
        if (active) startListeningNow()
    }

    private val singleWordConfirmRunnable = Runnable {
        val cmd = pendingSingleWordCmd ?: return@Runnable
        pendingSingleWordCmd = null
        if (!active) return@Runnable
        executeCommand(cmd, pendingSingleWordTokenEnd)
    }

    private val clickConfirmRunnable = Runnable {
        val target = pendingClickTarget ?: return@Runnable
        pendingClickTarget = null
        if (!active) return@Runnable
        executeCommand(ParsedVoiceCommand.ClickCmd(target), pendingClickTokenEnd)
    }

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            val now = SystemClock.uptimeMillis()

            if (isListening) {
                val stuckBeforeReady = !readyReceived && now - sessionStartedAtMs > 3800L
                val stuckAfterEndOfSpeech = endOfSpeechAtMs > 0L && now - endOfSpeechAtMs > 2600L
                val sessionTooOld = now - sessionStartedAtMs > 26_000L &&
                    pendingClickTarget == null && pendingSingleWordCmd == null

                if (stuckBeforeReady || stuckAfterEndOfSpeech || sessionTooOld) {
                    Log.w(TAG, "Watchdog recycling recognizer (ready=$readyReceived, eos=$endOfSpeechAtMs)")
                    destroyRecognizer()
                    scheduleRestart(180L)
                }
            } else if (now - sessionStartedAtMs > 2200L) {
                startListeningNow()
            }

            mainHandler.postDelayed(this, 2200L)
        }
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
            mainHandler.removeCallbacks(watchdogRunnable)
            mainHandler.postDelayed(watchdogRunnable, 2500L)
            ensureRecognizer()
            startListeningNow()
        }
    }

    fun stop() {
        active = false
        isListening = false
        clearPendingTimers()
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.post {
            destroyRecognizer()
            onStatusChanged("Đã tắt giọng nói")
        }
    }

    private fun clearPendingTimers() {
        pendingSingleWordCmd = null
        pendingClickTarget = null
        mainHandler.removeCallbacks(singleWordConfirmRunnable)
        mainHandler.removeCallbacks(clickConfirmRunnable)
    }

    private fun resetSessionStreamState() {
        consumedWordIndex = 0
        lastObservedWordCount = 0
        lastWordArrivalMs = 0L
        gapBeforeLatestWordMs = Long.MAX_VALUE
        clearPendingTimers()
    }

    private fun ensureRecognizer() {
        if (speechRecognizer != null) return
        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    readyReceived = true
                    endOfSpeechAtMs = 0L
                    consecutiveErrors = 0
                    onStatusChanged("🎙️ Đang nghe (Lên / Xuống / Trái / Phải / Tiếp / Bấm...)")
                }

                override fun onBeginningOfSpeech() {
                    readyReceived = true
                }

                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    // Keep isListening = true until onResults/onError so we don't trigger ERROR_RECOGNIZER_BUSY
                    endOfSpeechAtMs = SystemClock.uptimeMillis()
                }

                override fun onError(error: Int) {
                    isListening = false
                    readyReceived = false
                    endOfSpeechAtMs = 0L
                    if (!active) return

                    // Flush any pending click/single-word command that was waiting right before timeout
                    flushPendingCommandsOnSessionEnd()

                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                            consecutiveErrors = 0
                            scheduleRestart(160L)
                        }
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                            consecutiveErrors++
                            if (consecutiveErrors >= 2) {
                                destroyRecognizer()
                                scheduleRestart(500L)
                            } else {
                                try { speechRecognizer?.cancel() } catch (_: Exception) {}
                                scheduleRestart(350L)
                            }
                        }
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                            onStatusChanged("Thiếu quyền Micro (cấp quyền mục 4)")
                            scheduleRestart(1800L)
                        }
                        SpeechRecognizer.ERROR_CLIENT,
                        SpeechRecognizer.ERROR_AUDIO -> {
                            consecutiveErrors++
                            destroyRecognizer()
                            val delay = if (consecutiveErrors >= 3) 900L else 420L
                            scheduleRestart(delay)
                        }
                        else -> {
                            consecutiveErrors++
                            onStatusChanged("Mic: ${errorToText(error)}")
                            destroyRecognizer()
                            scheduleRestart(700L)
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    readyReceived = false
                    endOfSpeechAtMs = 0L
                    consecutiveErrors = 0

                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!matches.isNullOrEmpty()) {
                        processFinalCandidates(matches)
                    } else {
                        flushPendingCommandsOnSessionEnd()
                    }
                    resetSessionStreamState()
                    scheduleRestart(150L)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!matches.isNullOrEmpty()) {
                        processPartialCandidates(matches)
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
        clearPendingTimers()
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        isListening = false
        readyReceived = false
        endOfSpeechAtMs = 0L
    }

    private fun startListeningNow() {
        if (!active) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onStatusChanged("Chưa cấp quyền Micro")
            return
        }
        ensureRecognizer()
        val recognizer = speechRecognizer ?: run {
            scheduleRestart(900L)
            return
        }
        if (isListening) return

        try {
            resetSessionStreamState()
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }
            isListening = true
            readyReceived = false
            endOfSpeechAtMs = 0L
            sessionStartedAtMs = SystemClock.uptimeMillis()
            recognizer.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            destroyRecognizer()
            scheduleRestart(700L)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!active) return
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun processPartialCandidates(matches: List<String>) {
        val primaryRaw = matches[0]
        val primaryNorm = normalize(primaryRaw)
        if (primaryNorm.isEmpty()) return

        val words = primaryNorm.split(" ").filter { it.isNotEmpty() }
        if (words.isEmpty()) return

        val now = SystemClock.uptimeMillis()

        // Track inter-word pause so isolated 1-word commands ("Lên", "Xuống", "Tiếp", "Dừng") are distinguished from continuous video talk
        if (words.size != lastObservedWordCount) {
            // Cancel any pending 1-word confirmation because new words arrived!
            if (pendingSingleWordCmd != null) {
                pendingSingleWordCmd = null
                mainHandler.removeCallbacks(singleWordConfirmRunnable)
            }

            if (words.size > lastObservedWordCount) {
                val added = words.size - lastObservedWordCount
                gapBeforeLatestWordMs = when {
                    lastObservedWordCount == 0 -> Long.MAX_VALUE
                    added == 1 -> now - lastWordArrivalMs
                    else -> 0L
                }
                lastWordArrivalMs = now
            } else if (words.size < consumedWordIndex) {
                // Google ASR revised earlier tokens into fewer words right after a command
                if (now - lastExecutedMs < 1100L) {
                    consumedWordIndex = words.size
                    lastObservedWordCount = words.size
                    return
                }
                consumedWordIndex = words.size
            }
            lastObservedWordCount = words.size
        }

        if (words.size <= consumedWordIndex) return
        onStatusChanged("🎙️ Đang nghe: \"$primaryRaw\"")

        // 1. Check explicit multi-word instant commands across top partial hypotheses (0ms latency!)
        for (candidateRaw in matches.take(3)) {
            val candWords = normalize(candidateRaw).split(" ").filter { it.isNotEmpty() }
            if (candWords.size <= consumedWordIndex) continue
            val unconsumed = candWords.subList(consumedWordIndex, candWords.size)

            val instantCmd = findExplicitMultiWordCommand(unconsumed)
            if (instantCmd != null) {
                clearPendingTimers()
                executeCommand(instantCmd, words.size)
                return
            }
        }

        val unconsumedPrimary = words.subList(consumedWordIndex, words.size)

        // 2. Check open-ended "Click / Bấm / Nhấn / Chọn / Mở <tên nút>" with 340ms completion debounce
        // so multi-word buttons like "Đề xuất" or "Bình luận" are never cut off at the first syllable!
        val clickTarget = extractExplicitClickTarget(unconsumedPrimary)
        if (clickTarget != null) {
            if (clickTarget != pendingClickTarget) {
                pendingClickTarget = clickTarget
                pendingClickTokenEnd = words.size
                mainHandler.removeCallbacks(clickConfirmRunnable)
                mainHandler.postDelayed(clickConfirmRunnable, 340L)
            }
            return
        } else if (pendingClickTarget != null) {
            pendingClickTarget = null
            mainHandler.removeCallbacks(clickConfirmRunnable)
        }

        // 3. Fast 260ms silence-confirmed 1-word commands ("Lên", "Xuống", "Trái", "Phải", "Tiếp", "Trước", "Dừng", "Tim")
        val prevWord = if (words.size >= 2) words[words.size - 2] else null
        val isolatedEnough = words.size == 1 || gapBeforeLatestWordMs >= 420L
        val singleCmd = if (isolatedEnough) matchSingleWordCommand(words.last(), prevWord) else null
        if (singleCmd != null) {
            if (pendingSingleWordCmd?.signature != singleCmd.signature) {
                pendingSingleWordCmd = singleCmd
                pendingSingleWordTokenEnd = words.size
                mainHandler.removeCallbacks(singleWordConfirmRunnable)
                mainHandler.postDelayed(singleWordConfirmRunnable, 260L)
            }
        } else if (pendingSingleWordCmd != null) {
            pendingSingleWordCmd = null
            mainHandler.removeCallbacks(singleWordConfirmRunnable)
        }
    }

    private fun processFinalCandidates(matches: List<String>) {
        // Cancel pending timers and resolve immediately using final high-accuracy hypotheses
        val hadPendingClick = pendingClickTarget
        val hadPendingSingle = pendingSingleWordCmd
        clearPendingTimers()

        for (raw in matches) {
            val norm = normalize(raw)
            if (norm.isEmpty()) continue
            val words = norm.split(" ").filter { it.isNotEmpty() }
            if (words.size <= consumedWordIndex) continue

            val unconsumed = words.subList(consumedWordIndex, words.size)

            // 1. Explicit multi-word command
            val multi = findExplicitMultiWordCommand(unconsumed)
            if (multi != null) {
                onStatusChanged("🎙️ Nghe: \"$raw\"")
                executeCommand(multi, words.size)
                return
            }

            // 2. Explicit "Click / Bấm <target>"
            val clickTarget = extractExplicitClickTarget(unconsumed)
            if (clickTarget != null) {
                onStatusChanged("🎙️ Nghe: \"$raw\"")
                executeCommand(ParsedVoiceCommand.ClickCmd(clickTarget), words.size)
                return
            }

            // 3. Single-word command (standalone utterance or pause-separated final token)
            val prevWord = if (words.size >= 2) words[words.size - 2] else null
            val isolatedEnough = unconsumed.size == 1 && (words.size == 1 || gapBeforeLatestWordMs >= 380L)
            if (isolatedEnough) {
                val single = matchSingleWordCommand(unconsumed.last(), prevWord)
                if (single != null) {
                    onStatusChanged("🎙️ Nghe: \"$raw\"")
                    executeCommand(single, words.size)
                    return
                }
            }
        }

        // Fallback if partial had already locked onto a valid target right before session close
        if (hadPendingClick != null) {
            executeCommand(ParsedVoiceCommand.ClickCmd(hadPendingClick), lastObservedWordCount)
        } else if (hadPendingSingle != null) {
            executeCommand(hadPendingSingle, lastObservedWordCount)
        } else {
            onStatusChanged("🎙️ Nghe: \"${matches[0]}\"")
        }
    }

    private fun flushPendingCommandsOnSessionEnd() {
        val click = pendingClickTarget
        val single = pendingSingleWordCmd
        clearPendingTimers()
        if (click != null) {
            executeCommand(ParsedVoiceCommand.ClickCmd(click), lastObservedWordCount)
        } else if (single != null) {
            executeCommand(single, lastObservedWordCount)
        }
    }

    private fun executeCommand(cmd: ParsedVoiceCommand, newConsumedIndex: Int) {
        val now = SystemClock.uptimeMillis()
        val minGap = if (cmd.signature == lastExecutedSignature) 750L else 450L
        if (now - lastExecutedMs < minGap) {
            consumedWordIndex = maxOf(consumedWordIndex, newConsumedIndex)
            return
        }

        lastExecutedMs = now
        lastExecutedSignature = cmd.signature
        consumedWordIndex = maxOf(consumedWordIndex, newConsumedIndex)

        when (cmd) {
            is ParsedVoiceCommand.ActionCmd -> {
                onStatusChanged("⚡ Lệnh: ${cmd.label}")
                onAction("Giọng nói: ${cmd.label}", cmd.action)
            }
            is ParsedVoiceCommand.ClickCmd -> {
                onStatusChanged("⚡ Bấm: \"${cmd.targetText}\"")
                onClickText(cmd.targetText)
            }
        }

        // Keep session streaming with zero restart gap, unless transcript buffer has grown long
        if (consumedWordIndex >= 18 && isListening && endOfSpeechAtMs == 0L) {
            endOfSpeechAtMs = now
            try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        }
    }

    /**
     * Scans unconsumed words for unambiguous multi-word voice commands so commands fire
     * in 0ms even if ambient background speech occurred earlier or 1 syllable trailed after.
     */
    private fun findExplicitMultiWordCommand(words: List<String>): ParsedVoiceCommand? {
        if (words.size < 2) return null

        // Scan from newest bigram backwards so the user's latest command wins
        for (i in words.size - 2 downTo 0) {
            val w1 = words[i]
            val w2 = words[i + 1]
            val pair = "$w1 $w2"

            // Swipe UP (next video / scroll down)
            if ((w1 in SWIPE_VERBS && (w2 == "len" || w2 == "nen")) ||
                pair == "cuon xuong" || pair == "len di" || pair == "len tiep" ||
                pair == "bai tiep" || pair == "video tiep" || pair == "clip tiep" ||
                pair == "qua bai" || pair == "bai ke" || pair == "tiep theo"
            ) {
                return ParsedVoiceCommand.ActionCmd("Lướt lên", GestureAction.SWIPE_UP)
            }

            // Swipe DOWN (previous video / scroll up)
            if ((w1 in SWIPE_VERBS && (w2 == "xuong" || w2 == "suong")) ||
                pair == "cuon len" || pair == "xuong di" || pair == "xuong duoi" ||
                pair == "bai truoc" || pair == "video truoc" || pair == "clip truoc" ||
                pair == "lui lai"
            ) {
                return ParsedVoiceCommand.ActionCmd("Lướt xuống", GestureAction.SWIPE_DOWN)
            }

            // Swipe LEFT (switch to right tab e.g. Đề xuất / next page)
            if (((w1 in SWIPE_VERBS || w1 == "sang" || w1 == "qua" || w1 == "ben" || w1 == "ve") &&
                    (w2 == "trai" || w2 == "chai"))
            ) {
                return ParsedVoiceCommand.ActionCmd("Lướt trái", GestureAction.SWIPE_LEFT)
            }

            // Swipe RIGHT (switch to left tab e.g. Đã follow / prev page)
            if ((w1 in SWIPE_VERBS || w1 == "sang" || w1 == "qua" || w1 == "ben" || w1 == "ve") &&
                w2 == "phai"
            ) {
                return ParsedVoiceCommand.ActionCmd("Lướt phải", GestureAction.SWIPE_RIGHT)
            }

            // Direct TikTok tab voice shortcuts ("về đề xuất", "qua đề xuất")
            if ((w1 == "ve" || w1 == "qua" || w1 == "sang") && w2 == "de" &&
                i + 2 < words.size && words[i + 2] == "xuat"
            ) {
                return ParsedVoiceCommand.ClickCmd("de xuat")
            }

            // Reading shortcuts ("chương tiếp", "trang tiếp", "chương trước", "trang trước")
            if (pair == "chuong tiep" || pair == "chuong sau" || pair == "trang tiep" || pair == "trang sau") {
                return ParsedVoiceCommand.ClickCmd("tiep")
            }
            if (pair == "chuong truoc" || pair == "trang truoc") {
                return ParsedVoiceCommand.ClickCmd("truoc")
            }

            // Like / Double tap
            if (pair == "tha tim" || pair == "tha tiem" || pair == "ha tim" ||
                pair == "bam tim" || pair == "nhan tim" || pair == "cho tim" ||
                pair == "tha like" || pair == "bam like"
            ) {
                return ParsedVoiceCommand.ActionCmd("Thả tim", GestureAction.DOUBLE_TAP_CENTER)
            }

            // Pause / Play (Tap center)
            if (pair == "tam dung" || pair == "dung lai" || pair == "dung video" ||
                pair == "tiep tuc" || pair == "phat tiep" || pair == "chay tiep" || pair == "mo tiep"
            ) {
                return ParsedVoiceCommand.ActionCmd("Chạm giữa", GestureAction.TAP_CENTER)
            }

            // Back
            if (pair == "quay lai" || pair == "tro lai" || pair == "quay ve" || pair == "thoat ra") {
                return ParsedVoiceCommand.ActionCmd("Quay lại", GestureAction.BACK)
            }
        }
        return null
    }

    private fun extractExplicitClickTarget(words: List<String>): String? {
        if (words.size < 2) return null
        val verbIdx = words.indexOfLast { it in CLICK_VERBS }
        if (verbIdx < 0 || verbIdx >= words.lastIndex) return null

        var start = verbIdx + 1
        while (start < words.size && words[start] in CLICK_FILLERS) {
            start++
        }
        if (start >= words.size) return null

        val targetWords = words.subList(start, minOf(words.size, start + 4))
        val target = targetWords.joinToString(" ").trim()
        return if (target.length >= 2) target else null
    }

    private fun matchSingleWordCommand(word: String, prevWord: String?): ParsedVoiceCommand? {
        return when (word) {
            "len", "next" -> {
                if (prevWord != null && prevWord in BLOCK_BEFORE_LEN) null
                else ParsedVoiceCommand.ActionCmd("Lướt lên", GestureAction.SWIPE_UP)
            }
            "xuong" -> {
                if (prevWord != null && prevWord in BLOCK_BEFORE_XUONG) null
                else ParsedVoiceCommand.ActionCmd("Lướt xuống", GestureAction.SWIPE_DOWN)
            }
            "trai" -> {
                if (prevWord != null && prevWord in BLOCK_BEFORE_TRAI) null
                else ParsedVoiceCommand.ActionCmd("Lướt trái", GestureAction.SWIPE_LEFT)
            }
            "phai" -> {
                if (prevWord != null && prevWord in BLOCK_BEFORE_PHAI) null
                else ParsedVoiceCommand.ActionCmd("Lướt phải", GestureAction.SWIPE_RIGHT)
            }
            "tiep" -> {
                if (prevWord != null && prevWord in BLOCK_BEFORE_TIEP) null
                else ParsedVoiceCommand.ClickCmd("tiep")
            }
            "truoc" -> {
                if (prevWord != null && prevWord in BLOCK_BEFORE_TRUOC) null
                else ParsedVoiceCommand.ClickCmd("truoc")
            }
            "dung", "pause", "stop", "phat", "play" ->
                ParsedVoiceCommand.ActionCmd("Chạm giữa", GestureAction.TAP_CENTER)
            "tim", "like" ->
                ParsedVoiceCommand.ActionCmd("Thả tim", GestureAction.DOUBLE_TAP_CENTER)
            "back" ->
                ParsedVoiceCommand.ActionCmd("Quay lại", GestureAction.BACK)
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
