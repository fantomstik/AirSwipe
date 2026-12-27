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
        val relTipY: Float // tipY - wristY: positive = fingers pointing down, negative = fingers pointing up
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

    // Natural Wrist-Flick UP history (tracks fingertips relative to wrist -> matches user's exact flick-up video!)
    private val flickSamples = ArrayDeque<HandSample>()

    // Armed Palm Swipe state machine (✋ hold 200ms -> 4-way wave, with anti-drop-down protection)
    private var palmHoldStartMs: Long = 0L
    private var palmAnchorX: Float = 0f
    private var palmAnchorY: Float = 0f
    private var swipeArmed: Boolean = false
    private var swipeArmedAtMs: Long = 0L
    private var waitingSwipeRelease: Boolean = false
    private val swipeSamples = ArrayDeque<HandSample>()

    // Pointer Mode state machine (☝️ hold 380ms to show & move, ✊ to click, ✋ or drop hand to hide)
    private var pointerActive: Boolean = false
    private var pointHoldStartMs: Long = 0L
    private var pointAnchorX: Float = 0f
    private var pointAnchorY: Float = 0f
    private var pointerClickArmed: Boolean = true
    private var pointerLastClickMs: Long = 0L

    // Static pose state machine (👍 Double Click, ✌️ Click, 🤟 Lock)
    private var currentStaticPose: HandPose = HandPose.UNKNOWN
    private var staticPoseStartMs: Long = 0L
    private var staticAnchorX: Float = 0f
    private var staticAnchorY: Float = 0f
    private var staticPoseConsumed: Boolean = false

    fun reset() {
        flickSamples.clear()
        palmHoldStartMs = 0L
        swipeArmed = false
        waitingSwipeRelease = false
        swipeSamples.clear()
        pointerActive = false
        pointHoldStartMs = 0L
        pointerClickArmed = true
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
            if (timestampMs - lastHandSeenMs > 200L) {
                if (swipeArmed) {
                    swipeArmed = false
                    events.add(EngineEvent.SwipeArmedChanged(false))
                }
                flickSamples.clear()
                palmHoldStartMs = 0L
                waitingSwipeRelease = false
                swipeSamples.clear()
                pointHoldStartMs = 0L
                resetStaticPose()
            }
            if (pointerActive && timestampMs - lastHandSeenMs > 1100L) {
                pointerActive = false
                events.add(EngineEvent.PointerHide)
            }
            return events
        }

        val lm = hands[0]
        if (lm.size < 21) return events

        val wrist = lm[0]
        val palmSize = dist(wrist, lm[9])
        val palmX = (lm[0].x() + lm[5].x() + lm[9].x() + lm[17].x()) / 4f
        val palmY = (lm[0].y() + lm[5].y() + lm[9].y() + lm[17].y()) / 4f
        val tipX = (lm[8].x() + lm[12].x() + lm[16].x() + lm[20].x()) / 4f
        val tipY = (lm[8].y() + lm[12].y() + lm[16].y() + lm[20].y()) / 4f
        val relTipY = tipY - wrist.y()

        // Anti-random filter: ignore tiny far-away background/face false detections
        val isActiveSession = swipeArmed || pointerActive
        if (!isActiveSession && (palmSize < 0.10f || palmX !in 0.06f..0.94f || palmY !in 0.06f..0.94f)) {
            palmHoldStartMs = 0L
            pointHoldStartMs = 0L
            flickSamples.clear()
            resetStaticPose()
            return events
        }

        lastHandSeenMs = timestampMs
        val pose = classifyPose(lm, palmSize)
        val sample = HandSample(timestampMs, palmX, palmY, tipX, tipY, relTipY)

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
            if (pose == HandPose.I_LOVE_YOU) {
                if (checkStaticHold(pose, palmX, palmY, timestampMs, staticHoldMs + 150, cooldownMs)) {
                    events.add(EngineEvent.GestureTriggered(GestureType.I_LOVE_YOU))
                }
            } else {
                resetStaticPose()
            }
            return events
        }

        // ==================== 1. POINTER MODE (☝️ Move, ✊ Click, ✋ Hide) ====================
        if (pointerEnabled) {
            if (pointerActive) {
                flickSamples.clear()
                when (pose) {
                    HandPose.POINTING_UP -> {
                        pointerClickArmed = true
                        val px = lm[8].x() * 0.65f + lm[5].x() * 0.35f
                        val py = lm[8].y() * 0.65f + lm[5].y() * 0.35f
                        events.add(EngineEvent.PointerMove(px, py))
                        return events
                    }
                    HandPose.FIST -> {
                        if (pointerClickArmed && timestampMs - pointerLastClickMs > 550L) {
                            pointerClickArmed = false
                            pointerLastClickMs = timestampMs
                            events.add(EngineEvent.PointerClick)
                        }
                        return events
                    }
                    HandPose.OPEN_PALM -> {
                        pointerActive = false
                        pointHoldStartMs = 0L
                        events.add(EngineEvent.PointerHide)
                        return events
                    }
                    else -> return events
                }
            } else if (!swipeArmed && pose == HandPose.POINTING_UP) {
                palmHoldStartMs = 0L
                flickSamples.clear()
                resetStaticPose()
                if (pointHoldStartMs == 0L) {
                    pointHoldStartMs = timestampMs
                    pointAnchorX = palmX
                    pointAnchorY = palmY
                } else if (hypot(palmX - pointAnchorX, palmY - pointAnchorY) > 0.07f) {
                    pointHoldStartMs = timestampMs
                    pointAnchorX = palmX
                    pointAnchorY = palmY
                } else if (timestampMs - pointHoldStartMs >= 380L) {
                    pointerActive = true
                    pointerClickArmed = true
                    val px = lm[8].x() * 0.65f + lm[5].x() * 0.35f
                    val py = lm[8].y() * 0.65f + lm[5].y() * 0.35f
                    events.add(EngineEvent.PointerMove(px, py))
                }
                return events
            } else {
                pointHoldStartMs = 0L
            }
        }

        // ==================== 2. NATURAL WRIST-FLICK UP (úp/khum tay hất mở lên ✋ -> Vuốt lên!) ====================
        // Matches user's exact gesture: fingers start curled/down (relTipY >= -0.02) and flick UP into open palm (relTipY <= -palmSize*0.6)
        flickSamples.addLast(sample)
        while (flickSamples.isNotEmpty() && timestampMs - flickSamples.first().timeMs > 650L) {
            flickSamples.removeFirst()
        }

        if (pose == HandPose.OPEN_PALM &&
            relTipY < -palmSize * 0.55f &&
            timestampMs - lastTriggerTimeMs >= cooldownMs &&
            !waitingSwipeRelease
        ) {
            // Check if within the last 100..650ms the fingertips were folded/pointing down and swept UP!
            val flickThreshold = (0.22f - sensitivity * 0.012f).coerceIn(0.10f, 0.22f)
            var maxPrevRelTipY = Float.NEGATIVE_INFINITY
            var maxPrevTipY = Float.NEGATIVE_INFINITY
            for (s in flickSamples) {
                val dt = timestampMs - s.timeMs
                if (dt in 80L..650L) {
                    if (s.relTipY > maxPrevRelTipY) maxPrevRelTipY = s.relTipY
                    if (s.tipY > maxPrevTipY) maxPrevTipY = s.tipY
                }
            }
            val relDeltaUp = maxPrevRelTipY - relTipY
            val absTipUp = maxPrevTipY - tipY

            // Trigger if fingertips flipped up relative to wrist (even when wrist stayed still!)
            if (maxPrevRelTipY > -0.02f && relDeltaUp >= flickThreshold && absTipUp >= flickThreshold * 0.8f) {
                lastTriggerTimeMs = timestampMs
                waitingSwipeRelease = true // Lock so lowering hand afterwards NEVER triggers swipe down!
                swipeArmed = false
                flickSamples.clear()
                swipeSamples.clear()
                palmHoldStartMs = 0L
                events.add(EngineEvent.SwipeArmedChanged(false))
                events.add(EngineEvent.GestureTriggered(GestureType.WAVE_UP))
                return events
            }
        }

        // ==================== 3. ARMED PALM SWIPE (✋ hold 200ms -> 4-way wave) ====================
        if (swipeArmed) {
            if (timestampMs - swipeArmedAtMs > 1800L) {
                swipeArmed = false
                swipeSamples.clear()
                events.add(EngineEvent.SwipeArmedChanged(false))
                return events
            }

            if (pose == HandPose.FIST || pose == HandPose.POINTING_UP || pose == HandPose.VICTORY || pose == HandPose.THUMB_UP) {
                swipeArmed = false
                swipeSamples.clear()
                events.add(EngineEvent.SwipeArmedChanged(false))
            } else {
                swipeSamples.addLast(sample)
                while (swipeSamples.isNotEmpty() && timestampMs - swipeSamples.first().timeMs > 480L) {
                    swipeSamples.removeFirst()
                }

                // Use fingertip+palm blend so even a small wrist wave feels super responsive!
                val waveThreshold = (0.22f - (sensitivity * 0.014f)).coerceIn(0.08f, 0.20f)
                if (swipeSamples.size >= 2) {
                    val latest = swipeSamples.last()
                    val latestX = latest.tipX * 0.6f + latest.palmX * 0.4f
                    val latestY = latest.tipY * 0.6f + latest.palmY * 0.4f

                    var bestDx = 0f
                    var bestDy = 0f
                    var bestDist = 0f
                    var bestStartY = 0.5f

                    for (s in swipeSamples) {
                        val dt = latest.timeMs - s.timeMs
                        if (dt in 35L..480L) {
                            val sx = s.tipX * 0.6f + s.palmX * 0.4f
                            val sy = s.tipY * 0.6f + s.palmY * 0.4f
                            val dx = latestX - sx
                            val dy = latestY - sy
                            val d = hypot(dx, dy)
                            if (d > bestDist) {
                                bestDist = d
                                bestDx = dx
                                bestDy = dy
                                bestStartY = sy
                            }
                        }
                    }

                    val absX = abs(bestDx)
                    val absY = abs(bestDy)
                    val detected = when {
                        absY >= waveThreshold && absY > absX * 1.2f -> {
                            if (bestDy < 0f) {
                                GestureType.WAVE_UP
                            } else {
                                // Anti-drop-down check: intentional swipe down must start in upper/mid frame & require slightly stronger travel
                                if (bestStartY < 0.62f && absY >= waveThreshold * 1.15f) GestureType.WAVE_DOWN else null
                            }
                        }
                        absX >= waveThreshold && absX > absY * 1.2f ->
                            if (bestDx < 0f) GestureType.WAVE_LEFT else GestureType.WAVE_RIGHT
                        else -> null
                    }

                    if (detected != null) {
                        lastTriggerTimeMs = timestampMs
                        swipeArmed = false
                        waitingSwipeRelease = true
                        swipeSamples.clear()
                        flickSamples.clear()
                        palmHoldStartMs = 0L
                        events.add(EngineEvent.SwipeArmedChanged(false))
                        events.add(EngineEvent.GestureTriggered(detected))
                    }
                }
                return events
            }
        }

        if (pose == HandPose.OPEN_PALM) {
            resetStaticPose()
            if (waitingSwipeRelease) {
                // Keep ignoring while user lowers hand after a flick/wave
                if (timestampMs - lastTriggerTimeMs > cooldownMs + 700L) {
                    waitingSwipeRelease = false
                    palmHoldStartMs = timestampMs
                    palmAnchorX = palmX
                    palmAnchorY = palmY
                }
                return events
            }

            if (timestampMs - lastTriggerTimeMs < cooldownMs) return events

            if (palmHoldStartMs == 0L) {
                palmHoldStartMs = timestampMs
                palmAnchorX = palmX
                palmAnchorY = palmY
            } else if (hypot(palmX - palmAnchorX, palmY - palmAnchorY) > 0.08f) {
                palmHoldStartMs = timestampMs
                palmAnchorX = palmX
                palmAnchorY = palmY
            } else if (timestampMs - palmHoldStartMs >= 200L) {
                swipeArmed = true
                swipeArmedAtMs = timestampMs
                swipeSamples.clear()
                swipeSamples.addLast(sample)
                events.add(EngineEvent.SwipeArmedChanged(true))
            }
            return events
        } else {
            palmHoldStartMs = 0L
            // Once user folds/flips fingers down after a swipe, release lock so they can immediately flick UP again!
            if (waitingSwipeRelease && timestampMs - lastTriggerTimeMs > 300L) {
                waitingSwipeRelease = false
            }
        }

        // ==================== 4. STATIC GESTURES (👍 Double Click, ✌️ Click, 🤟 Lock) ====================
        if (pose == HandPose.THUMB_UP || pose == HandPose.VICTORY || pose == HandPose.I_LOVE_YOU) {
            val holdReq = if (pose == HandPose.I_LOVE_YOU) staticHoldMs + 150 else staticHoldMs
            if (checkStaticHold(pose, palmX, palmY, timestampMs, holdReq, cooldownMs)) {
                val g = when (pose) {
                    HandPose.THUMB_UP -> GestureType.THUMB_UP
                    HandPose.VICTORY -> GestureType.VICTORY
                    HandPose.I_LOVE_YOU -> GestureType.I_LOVE_YOU
                    else -> null
                }
                if (g != null) {
                    events.add(EngineEvent.GestureTriggered(g))
                }
            }
        } else {
            resetStaticPose()
        }

        return events
    }

    private fun checkStaticHold(
        pose: HandPose,
        cx: Float,
        cy: Float,
        timestampMs: Long,
        holdMs: Int,
        cooldownMs: Int
    ): Boolean {
        if (timestampMs - lastTriggerTimeMs < cooldownMs) return false

        if (pose != currentStaticPose) {
            currentStaticPose = pose
            staticPoseStartMs = timestampMs
            staticAnchorX = cx
            staticAnchorY = cy
            staticPoseConsumed = false
            return false
        }

        if (hypot(cx - staticAnchorX, cy - staticAnchorY) > 0.055f) {
            staticPoseStartMs = timestampMs
            staticAnchorX = cx
            staticAnchorY = cy
            return false
        }

        if (!staticPoseConsumed && timestampMs - staticPoseStartMs >= holdMs.toLong()) {
            staticPoseConsumed = true
            lastTriggerTimeMs = timestampMs
            return true
        }
        return false
    }

    private fun resetStaticPose() {
        currentStaticPose = HandPose.UNKNOWN
        staticPoseStartMs = 0L
        staticPoseConsumed = false
    }

    private fun classifyPose(lm: List<NormalizedLandmark>, palmSize: Float): HandPose {
        val wrist = lm[0]
        val safePalm = palmSize.coerceAtLeast(0.001f)

        val indexExt = dist(wrist, lm[8]) > dist(wrist, lm[6]) * 1.14f
        val middleExt = dist(wrist, lm[12]) > dist(wrist, lm[10]) * 1.14f
        val ringExt = dist(wrist, lm[16]) > dist(wrist, lm[14]) * 1.14f
        val pinkyExt = dist(wrist, lm[20]) > dist(wrist, lm[18]) * 1.14f

        val indexCurled = dist(wrist, lm[8]) < dist(wrist, lm[6]) * 1.05f
        val middleCurled = dist(wrist, lm[12]) < dist(wrist, lm[10]) * 1.05f
        val ringCurled = dist(wrist, lm[16]) < dist(wrist, lm[14]) * 1.05f
        val pinkyCurled = dist(wrist, lm[20]) < dist(wrist, lm[18]) * 1.05f

        val thumbTipToIndexMcp = dist(lm[4], lm[5])
        val thumbTipToPinkyMcp = dist(lm[4], lm[17])
        val thumbIpToPinkyMcp = dist(lm[3], lm[17])
        val thumbExt = (thumbTipToIndexMcp > safePalm * 0.48f) && (thumbTipToPinkyMcp > thumbIpToPinkyMcp * 1.08f)

        return when {
            thumbExt && indexExt && pinkyExt && middleCurled && ringCurled -> HandPose.I_LOVE_YOU
            indexExt && middleExt && ringCurled && pinkyCurled -> HandPose.VICTORY
            indexExt && middleCurled && ringCurled && pinkyCurled -> HandPose.POINTING_UP
            indexExt && middleExt && ringExt && pinkyExt -> HandPose.OPEN_PALM
            indexCurled && middleCurled && ringCurled && pinkyCurled && thumbExt -> HandPose.THUMB_UP
            indexCurled && middleCurled && ringCurled && pinkyCurled && !thumbExt -> HandPose.FIST
            else -> HandPose.UNKNOWN
        }
    }

    private fun dist(a: NormalizedLandmark, b: NormalizedLandmark): Float {
        return hypot(a.x() - b.x(), a.y() - b.y())
    }
}
