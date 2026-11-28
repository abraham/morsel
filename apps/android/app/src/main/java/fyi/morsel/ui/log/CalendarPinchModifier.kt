package fyi.morsel.ui.log

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

data class PinchFocalAnchor(val date: LocalDate, val viewportFraction: Float)

@Stable
class CalendarPinchState(private val scope: CoroutineScope) {
    private val scaleAnimatable = Animatable(1f)

    var isPinching: Boolean by mutableStateOf(false)
        internal set

    var previewTarget: CalendarZoomLevel? by mutableStateOf(null)
        internal set

    var previewProgress: Float by mutableFloatStateOf(0f)
        internal set

    val visualScale: Float
        get() = scaleAnimatable.value

    internal fun snapVisualScale(scale: Float) {
        scope.launch { scaleAnimatable.snapTo(scale) }
    }

    internal fun settleScale(reducedMotion: Boolean) {
        previewTarget = null
        previewProgress = 0f
        scope.launch {
            if (reducedMotion) {
                scaleAnimatable.snapTo(1f)
            } else {
                scaleAnimatable.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            }
        }
    }
}

@Composable
fun rememberCalendarPinchState(): CalendarPinchState {
    val scope = rememberCoroutineScope()
    return remember(scope) { CalendarPinchState(scope) }
}

fun Context.isReducedMotionEnabled(): Boolean = try {
    Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
} catch (_: Exception) {
    false
}

/**
 * Intercepts two-finger pinch gestures on the calendar viewport to zoom across `DAY`, `WEEK`, and `MONTH`
 * while letting single-finger scrolls and swipes pass through untouched.
 */
@Composable
fun Modifier.calendarPinchToZoom(
    enabled: Boolean,
    currentLevel: CalendarZoomLevel,
    pinchState: CalendarPinchState,
    resolveFocalAnchor: (centroidY: Float) -> PinchFocalAnchor,
    onCommitZoom: (targetLevel: CalendarZoomLevel, anchor: PinchFocalAnchor) -> Unit
): Modifier {
    val currentLevelState by rememberUpdatedState(currentLevel)
    val resolveAnchorState by rememberUpdatedState(resolveFocalAnchor)
    val commitZoomState by rememberUpdatedState(onCommitZoom)
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current

    if (!enabled) return this

    return pointerInput(pinchState) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var pinchEngaged = false
            var releaseEvaluated = false
            var committedThisPinch = false
            var activeLevel = currentLevelState
            var cumulativeScale = 1f
            var focalAnchor: PinchFocalAnchor? = null

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressedCount = event.changes.count { it.pressed }

                if (pressedCount >= 2) {
                    if (!pinchEngaged) {
                        pinchEngaged = true
                        releaseEvaluated = false
                        committedThisPinch = false
                        activeLevel = currentLevelState
                        cumulativeScale = 1f
                        pinchState.isPinching = true
                        val centroid = event.calculateCentroid(useCurrent = true)
                        focalAnchor = resolveAnchorState(centroid.y)
                    }

                    if (!releaseEvaluated && !committedThisPinch) {
                        val zoom = event.calculateZoom()
                        if (zoom.isFinite() && zoom > 0f && zoom != 1f) {
                            cumulativeScale *= zoom
                            val step = CalendarPinchStateMachine.evaluateStep(
                                currentLevel = activeLevel,
                                cumulativeScale = cumulativeScale,
                                alreadyCommittedInGesture = false
                            )
                            val committed = step.committedLevel
                            if (committed != null) {
                                committedThisPinch = true
                                activeLevel = committed
                                cumulativeScale = step.nextCumulativeScale
                                pinchState.previewTarget = null
                                pinchState.previewProgress = 0f
                                pinchState.snapVisualScale(1f)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val anchor = focalAnchor ?: resolveAnchorState(event.calculateCentroid(true).y)
                                commitZoomState(committed, anchor)
                            } else {
                                cumulativeScale = step.nextCumulativeScale
                                pinchState.previewTarget = step.previewTarget
                                pinchState.previewProgress = step.previewProgress
                                if (!context.isReducedMotionEnabled()) {
                                    pinchState.snapVisualScale(step.visualScale)
                                }
                            }
                        }
                    }

                    // Consume multi-touch moves so the underlying list cannot scroll or swipe-delete mid-pinch.
                    event.changes.forEach { change ->
                        if (change.pressed) change.consume()
                    }
                } else if (pinchEngaged) {
                    if (!releaseEvaluated) {
                        releaseEvaluated = true
                        val committedOnRelease = CalendarPinchStateMachine.evaluateRelease(
                            currentLevel = activeLevel,
                            cumulativeScale = cumulativeScale,
                            alreadyCommittedInGesture = committedThisPinch
                        )
                        if (committedOnRelease != null) {
                            committedThisPinch = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val anchor = focalAnchor ?: resolveAnchorState(0f)
                            commitZoomState(committedOnRelease, anchor)
                        }
                        pinchState.settleScale(reducedMotion = context.isReducedMotionEnabled())
                    }
                    // Keep consuming residual pointer events until every finger lifts so no stray tap fires.
                    event.changes.forEach { it.consume() }
                    if (pressedCount == 0) {
                        pinchState.isPinching = false
                        break
                    }
                } else if (pressedCount == 0) {
                    break
                }
            }
        }
    }
}
