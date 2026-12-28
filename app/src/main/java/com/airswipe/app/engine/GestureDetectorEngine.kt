package com.airswipe.app.engine

import com.airswipe.app.data.GestureType
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import kotlin.math.abs
import kotlin.math.hypot

sealed class EngineEvent {
    data class GestureTriggered(val gesture: GestureType) : EngineEvent()
    data class SwipeArmedChanged(val armed: Boolean) : EngineEvent()
    data class PointerMove(val normX: Float, val normY: Float) : EngineEvent()
    object PointerClick : EngineEvent()
    object PointerHide : EngineEvent()
}

class GestureDetectorEngine {

    private data class HandSample(
        val timeMs: Long,
        val palmX: Float,
        val palmY: Float,
        val tipX: Float,
        val tipY: Float,
        val relTipY: Float, // tipY - wristY: positive = fingers below wrist, negative = fingers above wrist
        val palmSize: Float,
        val wasOpenPalm: Boolean
    )

    private enum class HandPose {
        UNKNOWN,
        FIST,        // ✊ Click in Pointer Mode
        THUMB_UP,    // 👍 Double Click (Like)
        OPEN_PALM,   // ✋ Upright open palm
        POINTING_UP, // ☝️ Move Pointer
        VICTORY,     // ✌️ Click
        I_LOVE_YOU   // 🤟 Lock / Unlock
    }

    private var lastHandSeenMs: Long = 0L
    private var lastTriggerTimeMs: Long = 0L
    private var lastSwipeGesture: GestureType? = null
    private var lastSwipeTimeMs: Long = 0L

    // Light EMA landmark smoothing to eliminate 320x240 pixel jitter without adding lag
    private var hasSmoothed: Boolean = false
    private var smoothPalmX: Float = 0f
    private var smoothPalmY: Float = 0f
    private var smoothTipX: Float = 0f
    private var smoothTipY: Float = 0f

    // In-frame Wrist-Flick UP history
    private val flickSamples = ArrayDeque<HandSample>()

    // Direct continuous Open-Palm sweep history (allows natural wave without freezing still first)
    private val directPalmSamples = ArrayDeque<HandSample>()
    private var openPalmStreak: Int = 0
    private var palmBridgeDropped: Int = 0

    // Armed Palm Swipe state machine (✋ hold ~165ms -> effortless 4-way micro-wave)
    private var palmHoldStartMs: Long = 0L
    private var palmAnchorX: Float = 0f
    private var palmAnchorY: Float = 0f
    private var swipeArmed: Boolean = false
    private var swipeArmedAtMs: Long = 0L
    private var armedDisarmStreak: Int = 0
    private var waitingSwipeSettle: Boolean = false
    private val swipeSamples = ArrayDeque<HandSample>()

    // Pointer Mode state machine (☝️ hold 320ms to show & move, ✊/pinch to click, ✋ to hide)
    private var pointerActive: Boolean = false
    private var pointHoldStartMs: Long = 0L
    private var pointGraceUntilMs: Long = 0L
    private var pointAnchorX: Float = 0f
    private var pointAnchorY: Float = 0f
    private var pointerClickArmed: Boolean = true
    private var pointerLastClickMs: Long = 0L
    private var pointerExitPalmStreak: Int = 0

    // Static pose state machine with glitch-grace hysteresis & anti-repeat lock (👍, ✌️, 🤟)
    private var currentStaticPose: HandPose = HandPose.UNKNOWN
    private var staticPoseStartMs: Long = 0L
    private var staticPoseLastSeenMs: Long = 0L
    private var staticAnchorX: Float = 0f
    private var staticAnchorY: Float = 0f
    private var consumedStaticPose: HandPose = HandPose.UNKNOWN
    private var consumedPoseReleasedSinceMs: Long = 0L

    fun reset() {
        hasSmoothed = false
        flickSamples.clear()
        directPalmSamples.clear()
        openPalmStreak = 0
        palmBridgeDropped = 0
        palmHoldStartMs = 0L
        swipeArmed = false
        armedDisarmStreak = 0
        waitingSwipeSettle = false
        swipeSamples.clear()
        pointerActive = false
        pointHoldStartMs = 0L
        pointGraceUntilMs = 0L
        pointerClickArmed = true
        pointerExitPalmStreak = 0
        lastSwipeGesture = null
        consumedStaticPose = HandPose.UNKNOWN
        consumedPoseReleasedSinceMs = 0L
        resetStaticPose()
    }

    fun process(
        result: HandLandmarkerResult,
        timestampMs: Long,
        sensitivity: Int,
        cooldownMs: Int,
        staticHoldMs: Int,
        pointerEnabled: Boolean,
        gesturesLocked: Boolean
    ): List<EngineEvent> {
        val events = mutableListOf<EngineEvent>()
        val hands = result.landmarks()

        if (hands.isEmpty()) {
            val missingMs = timestampMs - lastHandSeenMs
            if (missingMs > 220L) {
                hasSmoothed = false
                if (swipeArmed) {
                    swipeArmed = false
                    events.add(EngineEvent.SwipeArmedChanged(false))
                }
                flickSamples.clear()
                directPalmSamples.clear()
                openPalmStreak = 0
                palmBridgeDropped = 0
                palmHoldStartMs = 0L
                waitingSwipeSettle = false
                swipeSamples.clear()
                pointHoldStartMs = 0L
                consumedStaticPose = HandPose.UNKNOWN
                resetStaticPose()
            }
            if (pointerActive && missingMs > 1100L) {
                pointerActive = false
                events.add(EngineEvent.PointerHide)
            }
            return events
        }

        val lm = hands[0]
        if (lm.size < 21) return events

        val wrist = lm[0]
        val palmSize = dist(wrist, lm[9])
        val rawPalmX = (lm[0].x() + lm[5].x() + lm[9].x() + lm[17].x()) / 4f
        val rawPalmY = (lm[0].y() + lm[5].y() + lm[9].y() + lm[17].y()) / 4f
        val rawTipX = (lm[8].x() + lm[12].x() + lm[16].x() + lm[20].x()) / 4f
        val rawTipY = (lm[8].y() + lm[12].y() + lm[16].y() + lm[20].y()) / 4f

        // Ignore tiny far-background noise while allowing comfortable desk-stand distance (~60-70cm)
        val isActiveSession = swipeArmed || pointerActive || openPalmStreak >= 2
        if (!isActiveSession && (palmSize < 0.072f || rawPalmX !in 0.04f..0.96f || rawPalmY !in 0.04f..0.96f)) {
            palmHoldStartMs = 0L
            pointHoldStartMs = 0L
            openPalmStreak = 0
            directPalmSamples.clear()
            flickSamples.clear()
            resetStaticPose()
            return events
        }

        if (!hasSmoothed || timestampMs - lastHandSeenMs > 180L) {
            smoothPalmX = rawPalmX
            smoothPalmY = rawPalmY
            smoothTipX = rawTipX
            smoothTipY = rawTipY
            hasSmoothed = true
        } else {
            // Velocity-adaptive smoothing: strong stabilization (0.45) when holding still,
            // near-zero lag (0.92) during fast waves so full wave amplitude is preserved!
            val rawMove = maxOf(
                hypot(rawPalmX - smoothPalmX, rawPalmY - smoothPalmY),
                hypot(rawTipX - smoothTipX, rawTipY - smoothTipY)
            )
            val t = ((rawMove - 0.018f) / 0.042f).coerceIn(0f, 1f)
            val alpha = 0.45f + t * 0.47f
            smoothPalmX += alpha * (rawPalmX - smoothPalmX)
            smoothPalmY += alpha * (rawPalmY - smoothPalmY)
            smoothTipX += alpha * (rawTipX - smoothTipX)
            smoothTipY += alpha * (rawTipY - smoothTipY)
        }

        lastHandSeenMs = timestampMs
        val palmX = smoothPalmX
        val palmY = smoothPalmY
        val tipX = smoothTipX
        val tipY = smoothTipY
        val relTipY = tipY - wrist.y()

        // Distance-adaptive scale: prevents twitchy false triggers when hand is very close
        // while making waves effortless when phone sits farther away on a stand.
        val distanceScale = (palmSize / 0.16f).coerceIn(0.66f, 1.45f)

        val allowTiltedPalm = swipeArmed || openPalmStreak >= 2
        val pose = classifyPose(lm, palmSize, allowTiltedPalm)
        val sample = HandSample(
            timestampMs,
            palmX,
            palmY,
            tipX,
            tipY,
            relTipY,
            palmSize,
            pose == HandPose.OPEN_PALM
        )

        // Track release of previously consumed static pose so holding a pose longer never double-fires
        if (consumedStaticPose != HandPose.UNKNOWN) {
            if (pose != consumedStaticPose) {
                if (consumedPoseReleasedSinceMs == 0L) {
                    consumedPoseReleasedSinceMs = timestampMs
                } else if (timestampMs - consumedPoseReleasedSinceMs >= 240L) {
                    consumedStaticPose = HandPose.UNKNOWN
                    consumedPoseReleasedSinceMs = 0L
                }
            } else {
                consumedPoseReleasedSinceMs = 0L
            }
        }

        // Locked via 🤟 -> only listen for 🤟 to unlock
        if (gesturesLocked) {
            if (pointerActive) {
                pointerActive = false
                events.add(EngineEvent.PointerHide)
            }
            if (swipeArmed) {
                swipeArmed = false
                events.add(EngineEvent.SwipeArmedChanged(false))
            }
            val unlockTarget = if (pose == HandPose.I_LOVE_YOU) HandPose.I_LOVE_YOU else HandPose.UNKNOWN
            if (updateStaticHold(pose, unlockTarget, palmX, palmY, timestampMs, staticHoldMs + 100, cooldownMs, distanceScale) == HandPose.I_LOVE_YOU) {
                events.add(EngineEvent.GestureTriggered(GestureType.I_LOVE_YOU))
            }
            return events
        }

        // ==================== 1. POINTER MODE (☝️ Move, ✊/Pinch Click, ✋ Hide) ====================
        if (pointerEnabled) {
            if (pointerActive) {
                flickSamples.clear()
                directPalmSamples.clear()
                openPalmStreak = 0

                val safePalm = palmSize.coerceAtLeast(0.001f)
                val indexStraight = fingerStraightness(lm, 5, 6, 8)
                val middleCurled = isFingerCurled(lm, 9, 10, 12)
                val ringCurled = isFingerCurled(lm, 13, 14, 16)
                val isPinch = dist(lm[4], lm[8]) < safePalm * 0.33f && middleCurled && ringCurled
                val isClickPose = pose == HandPose.FIST || pose == HandPose.THUMB_UP || isPinch

                when {
                    pose == HandPose.OPEN_PALM -> {
                        pointerExitPalmStreak++
                        if (pointerExitPalmStreak >= 2) {
                            pointerActive = false
                            pointHoldStartMs = 0L
                            pointerExitPalmStreak = 0
                            events.add(EngineEvent.PointerHide)
                        }
                        return events
                    }
                    isClickPose -> {
                        pointerExitPalmStreak = 0
                        if (pointerClickArmed && timestampMs - pointerLastClickMs > 460L) {
                            pointerClickArmed = false
                            pointerLastClickMs = timestampMs
                            events.add(EngineEvent.PointerClick)
                        }
                        return events
                    }
                    pose == HandPose.POINTING_UP -> {
                        pointerExitPalmStreak = 0
                        // Freeze cursor position when index finger starts curling to click so cursor never dives off button!
                        if (indexStraight >= 0.85f) {
                            pointerClickArmed = true
                            val px = lm[5].x() * 0.72f + lm[8].x() * 0.28f
                            val py = lm[5].y() * 0.72f + lm[8].y() * 0.28f
                            events.add(EngineEvent.PointerMove(px, py))
                        }
                        return events
                    }
                    else -> {
                        pointerExitPalmStreak = 0
                        return events
                    }
                }
            } else if (!swipeArmed) {
                if (pose == HandPose.POINTING_UP) {
                    palmHoldStartMs = 0L
                    openPalmStreak = 0
                    directPalmSamples.clear()
                    flickSamples.clear()
                    resetStaticPose()
                    pointGraceUntilMs = timestampMs + 130L

                    if (pointHoldStartMs == 0L) {
                        pointHoldStartMs = timestampMs
                        pointAnchorX = palmX
                        pointAnchorY = palmY
                    } else if (hypot(palmX - pointAnchorX, palmY - pointAnchorY) > 0.095f * distanceScale) {
                        pointHoldStartMs = timestampMs
                        pointAnchorX = palmX
                        pointAnchorY = palmY
                    } else if (timestampMs - pointHoldStartMs >= 320L) {
                        pointerActive = true
                        pointerClickArmed = true
                        pointerExitPalmStreak = 0
                        val px = lm[5].x() * 0.72f + lm[8].x() * 0.28f
                        val py = lm[5].y() * 0.72f + lm[8].y() * 0.28f
                        events.add(EngineEvent.PointerMove(px, py))
                    }
                    return events
                } else if (pose == HandPose.UNKNOWN && pointHoldStartMs > 0L && timestampMs <= pointGraceUntilMs) {
                    // Brief 1-2 frame MediaPipe tracking glitch during pointer activation hold
                    return events
                } else {
                    pointHoldStartMs = 0L
                }
            }
        }

        // Clear post-swipe settle quickly so consecutive same-direction waves have zero extra delay
        // (opposite return swings remain protected by isBlockedOppositeRebound)
        if (waitingSwipeSettle && timestampMs - lastTriggerTimeMs >= minOf(cooldownMs.toLong(), 360L)) {
            waitingSwipeSettle = false
        }

        // Maintain open-palm streak with up to 2 motion-blur / downward-tilt bridge frames
        if (pose == HandPose.OPEN_PALM) {
            openPalmStreak++
            palmBridgeDropped = 0
        } else if (pose == HandPose.UNKNOWN && openPalmStreak >= 2 && palmBridgeDropped < 2) {
            palmBridgeDropped++
        } else {
            openPalmStreak = 0
            palmBridgeDropped = 0
            directPalmSamples.clear()
        }

        // ==================== 2. IN-FRAME WRIST-FLICK UP & DOWN (hất cổ tay Lên / gập vẫy Xuống) ====================
        flickSamples.addLast(sample)
        while (flickSamples.isNotEmpty() && timestampMs - flickSamples.first().timeMs > 420L) {
            flickSamples.removeFirst()
        }

        val canTriggerNewGesture = timestampMs - lastTriggerTimeMs >= cooldownMs
        if (canTriggerNewGesture && !waitingSwipeSettle) {
            // 2A. Wrist-Flick UP: fingers curled inside frame -> flip crisply UP into ✋
            if (pose == HandPose.OPEN_PALM &&
                openPalmStreak >= 2 &&
                relTipY < -palmSize * 0.58f &&
                !isBlockedOppositeRebound(GestureType.WAVE_UP, timestampMs, cooldownMs)
            ) {
                val flickUpThreshold = (0.27f - sensitivity * 0.011f).coerceIn(0.14f, 0.26f) * distanceScale
                var triggeredUp = false
                for (s in flickSamples) {
                    val dt = timestampMs - s.timeMs
                    if (dt in 60L..320L) {
                        val wasInFrame = s.palmY in 0.12f..0.82f && s.palmX in 0.07f..0.93f
                        val wasCurledDown = s.relTipY > -s.palmSize * 0.14f
                        val wristSteady = abs(palmY - s.palmY) <= 0.16f * distanceScale &&
                            abs(palmX - s.palmX) <= 0.11f * distanceScale
                        val relDeltaUp = s.relTipY - relTipY
                        val absTipUp = s.tipY - tipY
                        if (wasInFrame && wasCurledDown && wristSteady &&
                            relDeltaUp >= flickUpThreshold && absTipUp >= flickUpThreshold * 0.74f
                        ) {
                            triggeredUp = true
                            break
                        }
                    }
                }
                if (triggeredUp) {
                    triggerSwipe(GestureType.WAVE_UP, timestampMs, events)
                    return events
                }
            }

            // 2B. Wrist-Flick DOWN: upright ✋ inside frame -> flap/fold fingers crisply DOWNWARD
            val notStaticShape = pose != HandPose.POINTING_UP && pose != HandPose.VICTORY &&
                pose != HandPose.I_LOVE_YOU && pose != HandPose.THUMB_UP
            if (notStaticShape &&
                relTipY > -palmSize * 0.34f &&
                !isBlockedOppositeRebound(GestureType.WAVE_DOWN, timestampMs, cooldownMs)
            ) {
                val flickDownThreshold = (0.25f - sensitivity * 0.011f).coerceIn(0.13f, 0.24f) * distanceScale
                var triggeredDown = false
                for (s in flickSamples) {
                    val dt = timestampMs - s.timeMs
                    if (dt in 55L..300L && s.wasOpenPalm) {
                        val wasInFrame = s.palmY in 0.08f..0.78f && s.palmX in 0.07f..0.93f
                        val wasUprightPalm = s.relTipY < -s.palmSize * 0.50f
                        val wristSteady = abs(palmY - s.palmY) <= 0.18f * distanceScale &&
                            abs(palmX - s.palmX) <= 0.12f * distanceScale
                        val relDeltaDown = relTipY - s.relTipY
                        val absTipDown = tipY - s.tipY
                        if (wasInFrame && wasUprightPalm && wristSteady &&
                            relDeltaDown >= flickDownThreshold && absTipDown >= flickDownThreshold * 0.68f
                        ) {
                            triggeredDown = true
                            break
                        }
                    }
                }
                if (triggeredDown) {
                    triggerSwipe(GestureType.WAVE_DOWN, timestampMs, events)
                    return events
                }
            }
        }

        // ==================== 3. ARMED PALM SWIPE (✋ hold ~155ms -> effortless 4-way wave) ====================
        val baseWave = (0.185f - sensitivity * 0.010f).coerceIn(0.075f, 0.175f) * distanceScale

        if (swipeArmed) {
            if (timestampMs - swipeArmedAtMs > 2300L) {
                swipeArmed = false
                swipeSamples.clear()
                events.add(EngineEvent.SwipeArmedChanged(false))
                return events
            }

            val isCancelPose = pose == HandPose.FIST || pose == HandPose.POINTING_UP ||
                pose == HandPose.THUMB_UP || pose == HandPose.I_LOVE_YOU
            if (isCancelPose) {
                armedDisarmStreak++
                if (armedDisarmStreak >= 2) {
                    swipeArmed = false
                    armedDisarmStreak = 0
                    swipeSamples.clear()
                    events.add(EngineEvent.SwipeArmedChanged(false))
                }
            } else {
                armedDisarmStreak = 0
                swipeSamples.addLast(sample)
                while (swipeSamples.isNotEmpty() && timestampMs - swipeSamples.first().timeMs > 460L) {
                    swipeSamples.removeFirst()
                }

                val detected = detectDirectionalWave(
                    samples = swipeSamples,
                    threshold = baseWave,
                    axisRatio = 1.25f,
                    minSpeed = 0.28f * distanceScale,
                    minDtMs = 35L,
                    maxDtMs = 460L,
                    maxDownStartY = 0.80f,
                    downThresholdFactor = 1.0f
                )
                if (detected != null) {
                    triggerSwipe(detected, timestampMs, events)
                    return events
                }
            }
        }

        // ==================== 4. DIRECT CONTINUOUS OPEN-PALM WAVE (vẫy thẳng bàn tay ✋ không cần dừng chờ) ====================
        if (!swipeArmed && (pose == HandPose.OPEN_PALM || palmBridgeDropped in 1..2)) {
            directPalmSamples.addLast(sample)
            while (directPalmSamples.isNotEmpty() && timestampMs - directPalmSamples.first().timeMs > 400L) {
                directPalmSamples.removeFirst()
            }

            if (openPalmStreak >= 2 && directPalmSamples.size >= 3 && canTriggerNewGesture && !waitingSwipeSettle) {
                val directThreshold = baseWave * 1.18f
                val candidate = detectDirectionalWave(
                    samples = directPalmSamples,
                    threshold = directThreshold,
                    axisRatio = 1.34f,
                    minSpeed = 0.48f * distanceScale,
                    minDtMs = 60L,
                    maxDtMs = 390L,
                    maxDownStartY = 0.74f,
                    maxUpStartY = 0.84f,
                    downThresholdFactor = 1.04f
                )
                if (candidate != null && !isBlockedOppositeRebound(candidate, timestampMs, cooldownMs)) {
                    triggerSwipe(candidate, timestampMs, events)
                    return events
                }
            }
        }

        // ==================== 5. ARMING HOLD FOR ✋ OPEN PALM ====================
        if (pose == HandPose.OPEN_PALM && relTipY < -palmSize * 0.24f) {
            resetStaticPose()
            if (!canTriggerNewGesture) return events

            if (!swipeArmed) {
                if (palmHoldStartMs == 0L) {
                    palmHoldStartMs = timestampMs
                    palmAnchorX = palmX
                    palmAnchorY = palmY
                } else if (hypot(palmX - palmAnchorX, palmY - palmAnchorY) > 0.088f * distanceScale) {
                    palmHoldStartMs = timestampMs
                    palmAnchorX = palmX
                    palmAnchorY = palmY
                } else if (timestampMs - palmHoldStartMs >= 155L) {
                    waitingSwipeSettle = false
                    armPalmSwipe(timestampMs, sample, events)
                }
            }
            return events
        } else if (palmBridgeDropped == 0) {
            palmHoldStartMs = 0L
        }

        // ==================== 6. STATIC GESTURES (👍 Double Click, ✌️ Click, 🤟 Lock) ====================
        val targetStatic = when (pose) {
            HandPose.THUMB_UP, HandPose.VICTORY, HandPose.I_LOVE_YOU -> pose
            else -> HandPose.UNKNOWN
        }
        val holdReq = if (currentStaticPose == HandPose.I_LOVE_YOU || targetStatic == HandPose.I_LOVE_YOU) {
            staticHoldMs + 120
        } else {
            staticHoldMs
        }

        val triggeredStatic = updateStaticHold(pose, targetStatic, palmX, palmY, timestampMs, holdReq, cooldownMs, distanceScale)
        if (triggeredStatic != null) {
            val g = when (triggeredStatic) {
                HandPose.THUMB_UP -> GestureType.THUMB_UP
                HandPose.VICTORY -> GestureType.VICTORY
                HandPose.I_LOVE_YOU -> GestureType.I_LOVE_YOU
                else -> null
            }
            if (g != null) {
                events.add(EngineEvent.GestureTriggered(g))
            }
        }

        return events
    }

    private fun armPalmSwipe(timestampMs: Long, sample: HandSample, events: MutableList<EngineEvent>) {
        swipeArmed = true
        swipeArmedAtMs = timestampMs
        armedDisarmStreak = 0
        swipeSamples.clear()
        swipeSamples.addLast(sample)
        events.add(EngineEvent.SwipeArmedChanged(true))
    }

    private fun triggerSwipe(
        gesture: GestureType,
        timestampMs: Long,
        events: MutableList<EngineEvent>
    ) {
        lastTriggerTimeMs = timestampMs
        lastSwipeGesture = gesture
        lastSwipeTimeMs = timestampMs
        val wasArmed = swipeArmed
        swipeArmed = false
        armedDisarmStreak = 0
        waitingSwipeSettle = true
        openPalmStreak = 0
        palmBridgeDropped = 0
        palmHoldStartMs = 0L
        swipeSamples.clear()
        directPalmSamples.clear()
        flickSamples.clear()
        resetStaticPose()
        if (wasArmed) {
            events.add(EngineEvent.SwipeArmedChanged(false))
        }
        events.add(EngineEvent.GestureTriggered(gesture))
    }

    private fun isBlockedOppositeRebound(
        candidate: GestureType,
        timestampMs: Long,
        cooldownMs: Int
    ): Boolean {
        val prev = lastSwipeGesture ?: return false
        if (timestampMs - lastSwipeTimeMs > cooldownMs + 650L) return false
        return (prev == GestureType.WAVE_LEFT && candidate == GestureType.WAVE_RIGHT) ||
            (prev == GestureType.WAVE_RIGHT && candidate == GestureType.WAVE_LEFT) ||
            (prev == GestureType.WAVE_UP && candidate == GestureType.WAVE_DOWN) ||
            (prev == GestureType.WAVE_DOWN && candidate == GestureType.WAVE_UP)
    }

    private fun detectDirectionalWave(
        samples: ArrayDeque<HandSample>,
        threshold: Float,
        axisRatio: Float,
        minSpeed: Float,
        minDtMs: Long,
        maxDtMs: Long,
        maxDownStartY: Float,
        maxUpStartY: Float = 0.94f,
        downThresholdFactor: Float = 1.0f
    ): GestureType? {
        if (samples.size < 2) return null
        val latest = samples.last()
        val latestX = latest.tipX * 0.55f + latest.palmX * 0.45f
        val latestY = latest.tipY * 0.55f + latest.palmY * 0.45f

        var bestDx = 0f
        var bestDy = 0f
        var bestDist = 0f
        var bestSpeed = 0f
        var bestStartPalmY = 0.5f

        for (s in samples) {
            val dt = latest.timeMs - s.timeMs
            if (dt in minDtMs..maxDtMs) {
                val sx = s.tipX * 0.55f + s.palmX * 0.45f
                val sy = s.tipY * 0.55f + s.palmY * 0.45f
                val dx = latestX - sx
                val dy = latestY - sy
                val d = hypot(dx, dy)
                val speed = d / (dt / 1000f)
                if (d > bestDist && speed >= minSpeed) {
                    bestDist = d
                    bestDx = dx
                    bestDy = dy
                    bestSpeed = speed
                    bestStartPalmY = s.palmY
                }
            }
        }

        if (bestDist < threshold || bestSpeed < minSpeed) return null

        val absX = abs(bestDx)
        val absY = abs(bestDy)
        return when {
            absY >= threshold && absY > absX * axisRatio -> {
                if (bestDy < 0f) {
                    if (bestStartPalmY <= maxUpStartY) GestureType.WAVE_UP else null
                } else {
                    if (bestStartPalmY <= maxDownStartY && absY >= threshold * downThresholdFactor) GestureType.WAVE_DOWN else null
                }
            }
            absX >= threshold && absX > absY * axisRatio -> {
                if (bestDx < 0f) GestureType.WAVE_LEFT else GestureType.WAVE_RIGHT
            }
            else -> null
        }
    }

    private fun updateStaticHold(
        observedPose: HandPose,
        targetStatic: HandPose,
        cx: Float,
        cy: Float,
        timestampMs: Long,
        holdMs: Int,
        cooldownMs: Int,
        distanceScale: Float = 1f
    ): HandPose? {
        if (timestampMs - lastTriggerTimeMs < cooldownMs) return null

        val matchedPose = if (targetStatic != HandPose.UNKNOWN) {
            targetStatic
        } else if (observedPose == HandPose.UNKNOWN &&
            currentStaticPose != HandPose.UNKNOWN &&
            timestampMs - staticPoseLastSeenMs <= 140L
        ) {
            // Grace window: tolerate 1-2 frames of MediaPipe jitter without wiping hold progress!
            currentStaticPose
        } else {
            HandPose.UNKNOWN
        }

        if (matchedPose == HandPose.UNKNOWN) {
            resetStaticPose()
            return null
        }

        // Prevent re-triggering the exact same static pose until user actually releases it
        if (matchedPose == consumedStaticPose) {
            return null
        }

        if (observedPose == matchedPose) {
            staticPoseLastSeenMs = timestampMs
        }

        if (matchedPose != currentStaticPose) {
            currentStaticPose = matchedPose
            staticPoseStartMs = timestampMs
            staticPoseLastSeenMs = timestampMs
            staticAnchorX = cx
            staticAnchorY = cy
            return null
        }

        val maxDrift = 0.095f * distanceScale
        val drift = hypot(cx - staticAnchorX, cy - staticAnchorY)
        if (drift > maxDrift) {
            staticPoseStartMs = timestampMs
            staticAnchorX = cx
            staticAnchorY = cy
            return null
        } else {
            // Gentle anchor follow so natural hand micro-tremor never accumulates past maxDrift
            staticAnchorX += 0.15f * (cx - staticAnchorX)
            staticAnchorY += 0.15f * (cy - staticAnchorY)
        }

        if (observedPose == matchedPose && timestampMs - staticPoseStartMs >= holdMs.toLong()) {
            consumedStaticPose = matchedPose
            consumedPoseReleasedSinceMs = 0L
            lastTriggerTimeMs = timestampMs
            resetStaticPose()
            return matchedPose
        }
        return null
    }

    private fun resetStaticPose() {
        currentStaticPose = HandPose.UNKNOWN
        staticPoseStartMs = 0L
        staticPoseLastSeenMs = 0L
    }

    private fun classifyPose(
        lm: List<NormalizedLandmark>,
        palmSize: Float,
        allowTiltedPalm: Boolean
    ): HandPose {
        val wrist = lm[0]
        val safePalm = palmSize.coerceAtLeast(0.001f)

        val indexExt = isFingerExtended(lm, 5, 6, 8)
        val middleExt = isFingerExtended(lm, 9, 10, 12)
        val ringExt = isFingerExtended(lm, 13, 14, 16)
        val pinkyExt = isFingerExtended(lm, 17, 18, 20)

        val indexCurled = isFingerCurled(lm, 5, 6, 8)
        val middleCurled = isFingerCurled(lm, 9, 10, 12)
        val ringCurled = isFingerCurled(lm, 13, 14, 16)
        val pinkyCurled = isFingerCurled(lm, 17, 18, 20)

        val thumbStraight = fingerStraightness(lm, 2, 3, 4) > 0.81f
        val thumbOutFromIndex = dist(lm[4], lm[5]) > safePalm * 0.42f && dist(lm[4], lm[6]) > safePalm * 0.34f
        val thumbOutFromPalm = dist(lm[4], lm[17]) > dist(lm[3], lm[17]) * 1.05f ||
            dist(lm[4], lm[9]) > safePalm * 0.52f
        val thumbExt = thumbStraight && thumbOutFromIndex && thumbOutFromPalm

        // 👍 Thumbs Up: works reliably even when fist is held sideways, while requiring upward thumb to prevent resting-fist false triggers
        val fourFingersFolded = !indexExt && !middleExt && !ringExt && !pinkyExt &&
            (if (indexCurled) 1 else 0) + (if (middleCurled) 1 else 0) +
            (if (ringCurled) 1 else 0) + (if (pinkyCurled) 1 else 0) >= 3
        val thumbPointingUp = thumbStraight &&
            lm[4].y() < lm[3].y() - safePalm * 0.05f &&
            lm[4].y() < lm[5].y() - safePalm * 0.14f &&
            dist(lm[4], lm[10]) > safePalm * 0.40f

        val extCount = (if (indexExt) 1 else 0) + (if (middleExt) 1 else 0) +
            (if (ringExt) 1 else 0) + (if (pinkyExt) 1 else 0)
        val curledCount = (if (indexCurled) 1 else 0) + (if (middleCurled) 1 else 0) +
            (if (ringCurled) 1 else 0) + (if (pinkyCurled) 1 else 0)
        val uprightOffset = if (allowTiltedPalm) -safePalm * 0.04f else safePalm * 0.14f
        val palmUpright = (lm[8].y() + lm[12].y()) * 0.5f < wrist.y() - uprightOffset

        return when {
            thumbExt && indexExt && pinkyExt && middleCurled && ringCurled &&
                lm[8].y() < lm[5].y() && lm[20].y() < lm[17].y() ->
                HandPose.I_LOVE_YOU

            indexExt && middleExt && !ringExt && !pinkyExt && (ringCurled || pinkyCurled) &&
                lm[8].y() < lm[5].y() - safePalm * 0.14f &&
                lm[12].y() < lm[9].y() - safePalm * 0.14f &&
                dist(lm[8], lm[12]) > safePalm * 0.18f ->
                HandPose.VICTORY

            indexExt && middleCurled && ringCurled && pinkyCurled &&
                lm[8].y() < lm[6].y() && lm[8].y() < lm[5].y() - safePalm * 0.20f ->
                HandPose.POINTING_UP

            (extCount == 4 || (extCount == 3 && curledCount == 0 && indexExt && middleExt)) && palmUpright ->
                HandPose.OPEN_PALM

            fourFingersFolded && thumbPointingUp ->
                HandPose.THUMB_UP

            indexCurled && middleCurled && ringCurled && pinkyCurled ->
                HandPose.FIST

            else -> HandPose.UNKNOWN
        }
    }

    private fun isFingerExtended(
        lm: List<NormalizedLandmark>,
        mcp: Int,
        pip: Int,
        tip: Int
    ): Boolean {
        val wrist = lm[0]
        val wristRatio = dist(wrist, lm[tip]) / dist(wrist, lm[pip]).coerceAtLeast(0.0001f)
        val mcpRatio = dist(wrist, lm[tip]) / dist(wrist, lm[mcp]).coerceAtLeast(0.0001f)
        val straightness = fingerStraightness(lm, mcp, pip, tip)
        return wristRatio > 1.09f && mcpRatio > 1.14f && straightness > 0.79f
    }

    private fun isFingerCurled(
        lm: List<NormalizedLandmark>,
        mcp: Int,
        pip: Int,
        tip: Int
    ): Boolean {
        val wrist = lm[0]
        val wristRatio = dist(wrist, lm[tip]) / dist(wrist, lm[pip]).coerceAtLeast(0.0001f)
        val mcpRatio = dist(wrist, lm[tip]) / dist(wrist, lm[mcp]).coerceAtLeast(0.0001f)
        val straightness = fingerStraightness(lm, mcp, pip, tip)
        return wristRatio < 1.07f || mcpRatio < 1.08f || straightness < 0.75f
    }

    private fun fingerStraightness(
        lm: List<NormalizedLandmark>,
        mcp: Int,
        pip: Int,
        tip: Int
    ): Float {
        val len = (dist(lm[mcp], lm[pip]) + dist(lm[pip], lm[tip])).coerceAtLeast(0.0001f)
        return dist(lm[mcp], lm[tip]) / len
    }

    private fun dist(a: NormalizedLandmark, b: NormalizedLandmark): Float {
        return hypot(a.x() - b.x(), a.y() - b.y())
    }
}
