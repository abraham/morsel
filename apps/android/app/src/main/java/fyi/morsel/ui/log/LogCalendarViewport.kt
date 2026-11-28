package fyi.morsel.ui.log

import androidx.compose.animation.DeferredAnimatedContent
import androidx.compose.animation.MutableContentTransform
import androidx.compose.animation.core.DeferredTransitionState
import androidx.compose.animation.core.rememberDeferredTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import coil3.ImageLoader
import fyi.morsel.R
import fyi.morsel.data.PlannedEntry
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@Composable
internal fun LogCalendarViewport(
    uiState: LogUiState,
    dayListState: LazyListState,
    weekListState: LazyListState,
    monthListState: LazyListState,
    activeListState: LazyListState,
    pinchState: CalendarPinchState,
    sidePadding: Dp,
    zoneId: ZoneId,
    imageLoader: ImageLoader?,
    callbacks: LogCallbacks,
    onOpenPlannedActions: (PlannedEntry) -> Unit,
    onOpenDayBalance: (LocalDate) -> Unit,
    onOpenEntryBalance: (Long) -> Unit,
    onOpenPlannedBalance: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val zoomPaneTitle = stringResource(
        when (uiState.zoomLevel) {
            CalendarZoomLevel.DAY -> R.string.calendar_zoom_day_view
            CalendarZoomLevel.WEEK -> R.string.calendar_zoom_week_view
            CalendarZoomLevel.MONTH -> R.string.calendar_zoom_month_view
        }
    )

    val reducedMotion = context.isReducedMotionEnabled()
    val previewTarget = pinchState.previewTarget
    val deferredTarget = if (
        !reducedMotion &&
        pinchState.isPinching &&
        previewTarget != null &&
        previewTarget != uiState.zoomLevel
    ) {
        previewTarget
    } else {
        null
    }
    val isDeferringPinch = deferredTarget != null
    val zoomTransitionState = remember { DeferredTransitionState(uiState.zoomLevel) }
    val zoomTransition = rememberDeferredTransition(
        transitionState = zoomTransitionState,
        label = "calendar_zoom_level"
    )
    SideEffect(deferredTarget, uiState.zoomLevel) {
        if (deferredTarget != null) {
            zoomTransitionState.defer(deferredTarget)
        } else {
            zoomTransitionState.animateTo(uiState.zoomLevel)
        }
    }

    Box(
        modifier = modifier
            .testTag(CALENDAR_VIEWPORT_TEST_TAG)
            .semantics {
                paneTitle = zoomPaneTitle
                liveRegion = LiveRegionMode.Polite
            }
            .calendarPinchToZoom(
                enabled = true,
                currentLevel = uiState.zoomLevel,
                pinchState = pinchState,
                resolveFocalAnchor = { centroidY ->
                    resolveFocalAnchor(uiState, activeListState, centroidY)
                },
                onCommitZoom = { targetLevel, anchor ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    callbacks.onZoomLevelChange(
                        targetLevel,
                        anchor.date,
                        anchor.viewportFraction
                    )
                }
            )
            .graphicsLayer {
                // Keep subtle rubber-band scaling only at zoom boundaries; active
                // level-to-level pinches are driven by DeferredAnimatedContent below.
                val boundaryScale = if (isDeferringPinch) 1f else pinchState.visualScale
                scaleX = boundaryScale
                scaleY = boundaryScale
            }
    ) {
        zoomTransition.DeferredAnimatedContent(
            transitionSpec = {
                if (reducedMotion) {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                } else {
                    val zoomingOut = targetState.ordinal > initialState.ordinal
                    val enterScale = if (zoomingOut) 1.06f else 0.92f
                    val exitScale = if (zoomingOut) 0.92f else 1.06f
                    (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = enterScale))
                        .togetherWith(
                            fadeOut(tween(140)) +
                                scaleOut(tween(140), targetScale = exitScale)
                        )
                }
            },
            mutableTransformSpec = {
                if (reducedMotion) {
                    null
                } else {
                    val zoomingOut = targetState.ordinal > initialState.ordinal
                    MutableContentTransform {
                        initialContentTransform {
                            val progress = pinchState.previewProgress.coerceIn(0f, 1f)
                            scale = pinchState.visualScale
                            alpha = 1f - 0.35f * progress
                        }
                        targetContentTransform {
                            val progress = pinchState.previewProgress.coerceIn(0f, 1f)
                            val remaining = 1f - progress
                            scale = if (zoomingOut) {
                                1f + 0.06f * remaining
                            } else {
                                1f - 0.08f * remaining
                            }
                            alpha = 0.25f * progress
                        }
                    }
                }
            }
        ) { zoomLevel ->
            when (zoomLevel) {
                CalendarZoomLevel.DAY -> DayCalendarList(
                    sections = uiState.daySections,
                    today = uiState.today,
                    listState = dayListState,
                    sidePadding = sidePadding,
                    zoneId = zoneId,
                    imageLoader = imageLoader,
                    isPinching = pinchState.isPinching,
                    onEntryClick = callbacks.onEntryClick,
                    onAddItemToEntry = callbacks.onAddItemToEntry,
                    onDeleteEntry = callbacks.onDeleteEntry,
                    onLogPlannedEntry = callbacks.onLogPlannedEntry,
                    onLogPlannedWithPhoto = callbacks.onLogPlannedWithPhoto,
                    onOpenPlannedActions = onOpenPlannedActions,
                    onEditPlannedEntry = callbacks.onEditPlannedEntry,
                    onSkipPlannedEntry = callbacks.onSkipPlannedEntry,
                    onDeletePlannedEntry = callbacks.onDeletePlannedEntry,
                    onPlanForDate = callbacks.onPlanMealForDate,
                    onOpenDayBalance = onOpenDayBalance,
                    onOpenEntryBalance = onOpenEntryBalance,
                    onOpenPlannedBalance = onOpenPlannedBalance,
                    pendingPhotoStates = callbacks.pendingPhotoStates,
                    onDownloadPendingPhoto = callbacks.onDownloadPendingPhoto,
                    modifier = Modifier.fillMaxSize()
                )

                CalendarZoomLevel.WEEK -> WeekCalendarList(
                    sections = uiState.weekSections,
                    today = uiState.today,
                    listState = weekListState,
                    sidePadding = sidePadding,
                    onEntryClick = callbacks.onEntryClick,
                    onOpenDateInDayView = callbacks.onOpenDateInDayView,
                    onPlanWeek = callbacks.onPlanWeek,
                    modifier = Modifier.fillMaxSize()
                )

                CalendarZoomLevel.MONTH -> MonthCalendarList(
                    sections = uiState.monthSections,
                    listState = monthListState,
                    sidePadding = sidePadding,
                    onOpenDateInDayView = callbacks.onOpenDateInDayView,
                    onPlanForDate = callbacks.onPlanMealForDate,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

internal fun resolveDateAtIndex(uiState: LogUiState, index: Int): LocalDate? = when (uiState.zoomLevel) {
    CalendarZoomLevel.DAY -> uiState.daySections.getOrNull(index)?.date

    CalendarZoomLevel.WEEK -> uiState.weekSections.getOrNull(index)?.let { week ->
        week.days.firstOrNull()?.date ?: week.weekStart
    }

    CalendarZoomLevel.MONTH -> uiState.monthSections.getOrNull(index)?.let { month ->
        if (YearMonth.from(uiState.today) == month.yearMonth) uiState.today else month.yearMonth.atDay(1)
    }
}

internal fun resolveFocalAnchor(uiState: LogUiState, listState: LazyListState, centroidY: Float): PinchFocalAnchor {
    val visibleItems = listState.layoutInfo.visibleItemsInfo
    val viewportHeight = listState.layoutInfo.viewportSize.height.coerceAtLeast(1)
    val hit = visibleItems.firstOrNull { centroidY >= it.offset && centroidY <= it.offset + it.size }
        ?: visibleItems.firstOrNull()
    val fallbackDate = resolveDateAtIndex(uiState, listState.firstVisibleItemIndex) ?: uiState.today
    if (hit == null) return PinchFocalAnchor(date = fallbackDate, viewportFraction = 0f)

    val date = when (uiState.zoomLevel) {
        CalendarZoomLevel.DAY -> uiState.daySections.getOrNull(hit.index)?.date ?: fallbackDate

        CalendarZoomLevel.WEEK -> uiState.weekSections.getOrNull(hit.index)?.let { week ->
            week.days.firstOrNull()?.date ?: week.weekStart
        } ?: fallbackDate

        CalendarZoomLevel.MONTH -> uiState.monthSections.getOrNull(hit.index)?.let { month ->
            val progressWithinMonth = ((centroidY - hit.offset) / hit.size.coerceAtLeast(1)).coerceIn(0f, 1f)
            val estimatedDay = ((progressWithinMonth * month.days.size).toInt() + 1)
                .coerceIn(1, month.days.size)
            month.yearMonth.atDay(estimatedDay)
        } ?: fallbackDate
    }

    val fraction = (centroidY / viewportHeight.toFloat()).coerceIn(0f, 0.7f)
    return PinchFocalAnchor(date = date, viewportFraction = fraction)
}
