package fyi.morsel.ui.signals

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Immutable
internal data class DistributionSegment(val fraction: Float, val color: Color)

/**
 * Compact horizontal timing range plot displaying the middle 50% (Q1–Q3) band and median tick
 * within [rangeStartMinute]..[rangeEndMinute].
 */
@Composable
internal fun MealTimingRangePlot(
    medianMinute: Int,
    q1Minute: Int,
    q3Minute: Int,
    rangeStartMinute: Int,
    rangeEndMinute: Int,
    contentDescriptionText: String,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val bandColor = MaterialTheme.colorScheme.primaryContainer
    val medianColor = MaterialTheme.colorScheme.primary
    val span = (rangeEndMinute - rangeStartMinute).coerceAtLeast(1).toFloat()

    Canvas(
        modifier = modifier
            .height(16.dp)
            .semantics { contentDescription = contentDescriptionText }
    ) {
        val trackHeight = 6.dp.toPx()
        val trackTop = (size.height - trackHeight) / 2f
        val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)

        drawRoundRect(
            color = trackColor,
            topLeft = Offset(0f, trackTop),
            size = Size(size.width, trackHeight),
            cornerRadius = corner
        )

        val q1Fraction = ((q1Minute - rangeStartMinute) / span).coerceIn(0f, 1f)
        val q3Fraction = ((q3Minute - rangeStartMinute) / span).coerceIn(q1Fraction, 1f)
        val bandStart = q1Fraction * size.width
        val bandWidth = ((q3Fraction - q1Fraction) * size.width).coerceAtLeast(trackHeight)
        drawRoundRect(
            color = bandColor,
            topLeft = Offset(bandStart.coerceAtMost(size.width - bandWidth), trackTop),
            size = Size(bandWidth.coerceAtMost(size.width), trackHeight),
            cornerRadius = corner
        )

        val medianFraction = ((medianMinute - rangeStartMinute) / span).coerceIn(0f, 1f)
        val medianX = (medianFraction * size.width).coerceIn(3.dp.toPx(), size.width - 3.dp.toPx())
        drawLine(
            color = medianColor,
            start = Offset(medianX, 1.dp.toPx()),
            end = Offset(medianX, size.height - 1.dp.toPx()),
            strokeWidth = 3.dp.toPx()
        )
    }
}

/**
 * 4:00 AM – 4:00 AM logical eating-day bar highlighting the median eating window span and
 * marking the user's configured late-night threshold.
 */
@Composable
internal fun EatingWindowBar(
    firstFoodMinute: Int,
    lastFoodMinute: Int,
    lateNightHour: Int,
    axisLabel: String,
    contentDescriptionText: String,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val windowColor = MaterialTheme.colorScheme.primary
    val lateTickColor = MaterialTheme.colorScheme.tertiary

    val axisStart = 4 * 60
    val axisSpan = 24 * 60f
    val startFraction = ((firstFoodMinute - axisStart) / axisSpan).coerceIn(0f, 1f)
    val endFraction = ((lastFoodMinute - axisStart) / axisSpan).coerceIn(startFraction, 1f)
    val lateFraction = ((lateNightHour * 60 - axisStart) / axisSpan).coerceIn(0f, 1f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = contentDescriptionText },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
        ) {
            val barHeight = 8.dp.toPx()
            val barTop = (size.height - barHeight) / 2f
            val corner = CornerRadius(barHeight / 2f, barHeight / 2f)

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(0f, barTop),
                size = Size(size.width, barHeight),
                cornerRadius = corner
            )

            val spanLeft = startFraction * size.width
            val spanWidth = ((endFraction - startFraction) * size.width).coerceAtLeast(barHeight)
            drawRoundRect(
                color = windowColor,
                topLeft = Offset(spanLeft.coerceAtMost(size.width - spanWidth), barTop),
                size = Size(spanWidth.coerceAtMost(size.width), barHeight),
                cornerRadius = corner
            )

            val tickX = (lateFraction * size.width).coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
            drawLine(
                color = lateTickColor,
                start = Offset(tickX, 0f),
                end = Offset(tickX, size.height),
                strokeWidth = 2.dp.toPx()
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Text(
                text = axisLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Horizontal segmented bar paired with labeled text legends so color is never the sole indicator.
 */
@Composable
internal fun SegmentedDistributionBar(
    segments: List<DistributionSegment>,
    contentDescriptionText: String,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .semantics { contentDescription = contentDescriptionText }
    ) {
        val corner = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = corner
        )

        val gapPx = 2.dp.toPx()
        val nonZero = segments.filter { it.fraction > 0f }
        if (nonZero.isEmpty()) return@Canvas
        val totalGaps = gapPx * (nonZero.size - 1)
        val usableWidth = (size.width - totalGaps).coerceAtLeast(0f)
        val totalFraction = nonZero.sumOf { it.fraction.toDouble() }.toFloat().coerceAtLeast(0.001f)

        var x = 0f
        nonZero.forEachIndexed { index, segment ->
            val segWidth = (segment.fraction / totalFraction) * usableWidth
            if (segWidth > 0f) {
                drawRoundRect(
                    color = segment.color,
                    topLeft = Offset(x, 0f),
                    size = Size(segWidth, size.height),
                    cornerRadius = corner
                )
            }
            x += segWidth + if (index < nonZero.lastIndex) gapPx else 0f
        }
    }
}

/** Proportional share bar for a single place row. */
@Composable
internal fun PlaceShareBar(fraction: Float, contentDescriptionText: String, modifier: Modifier = Modifier) {
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val fillColor = MaterialTheme.colorScheme.primary
    val clamped = fraction.coerceIn(0f, 1f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .semantics { contentDescription = contentDescriptionText }
    ) {
        val corner = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = corner
        )
        if (clamped > 0f) {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset.Zero,
                size = Size((size.width * clamped).coerceAtLeast(size.height), size.height),
                cornerRadius = corner
            )
        }
    }
}
