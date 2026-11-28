package fyi.morsel.ui.balance

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.DayBalanceTier
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.theme.LocalMorselPlateColors
import fyi.morsel.ui.theme.MorselPlateColors
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.time.LocalDate
import kotlin.math.roundToInt

@StringRes
fun PlateCategory.labelRes(): Int = when (this) {
    PlateCategory.VEGETABLES -> R.string.plate_category_vegetables
    PlateCategory.FRUITS -> R.string.plate_category_fruits
    PlateCategory.WHOLE_GRAINS -> R.string.plate_category_whole_grains
    PlateCategory.HEALTHY_PROTEIN -> R.string.plate_category_healthy_protein
    PlateCategory.HEALTHY_OILS -> R.string.plate_category_healthy_oils
    PlateCategory.HEALTHY_DRINK -> R.string.plate_category_healthy_drink
    PlateCategory.POTATOES -> R.string.plate_category_potatoes
    PlateCategory.REFINED_GRAINS -> R.string.plate_category_refined_grains
    PlateCategory.RED_OR_PROCESSED_MEAT -> R.string.plate_category_red_or_processed_meat
    PlateCategory.DAIRY -> R.string.plate_category_dairy
    PlateCategory.FRUIT_JUICE -> R.string.plate_category_fruit_juice
    PlateCategory.SUGARY_DRINK -> R.string.plate_category_sugary_drink
    PlateCategory.ALCOHOL -> R.string.plate_category_alcohol
    PlateCategory.SWEETS_OR_TREATS -> R.string.plate_category_sweets
}

@StringRes
fun PlateSection.lowerLabelRes(): Int = when (this) {
    PlateSection.VEGETABLES_AND_FRUITS -> R.string.plate_section_veg_fruit_lower
    PlateSection.WHOLE_GRAINS -> R.string.plate_section_whole_grains_lower
    PlateSection.HEALTHY_PROTEIN -> R.string.plate_section_healthy_protein_lower
}

/**
 * Finds the [ParsedItemBalance] in [SlotBalanceSummary.parsedItems] corresponding to an editable
 * item at [nonBlankIndex], tolerating in-flight edits during live-balance debounce.
 */
internal fun SlotBalanceSummary?.findParsedItem(nonBlankIndex: Int, description: String): ParsedItemBalance? {
    if (this == null || description.isBlank()) return null
    val atPosition = parsedItems.getOrNull(nonBlankIndex)
    if (atPosition != null &&
        (
            atPosition.description == description ||
                description.startsWith(atPosition.description) ||
                atPosition.description.startsWith(description)
            )
    ) {
        return atPosition
    }
    return parsedItems.firstOrNull { it.description == description }
}

/**
 * Returns a stable [OutputTransformation] that highlights matched Healthy Eating Plate phrases
 * directly inside a state-based text field without modifying the underlying plain text.
 *
 * Keeping the [OutputTransformation] instance constant across parse updates avoids recreating
 * `TransformedTextFieldState` inside `BasicTextField`, which would otherwise restart the active
 * Android IME session and block typing or press-and-hold backspace.
 */
@Composable
fun rememberMealBalanceOutputTransformation(parsedItem: ParsedItemBalance?): OutputTransformation {
    val latestSpansState = rememberUpdatedState(parsedItem?.spans.orEmpty())
    val latestPlateColorsState = rememberUpdatedState(LocalMorselPlateColors.current)
    return remember {
        OutputTransformation {
            applyMealBalanceHighlights(
                spans = latestSpansState.value,
                plateColors = latestPlateColorsState.value
            )
        }
    }
}

internal fun TextFieldBuffer.applyMealBalanceHighlights(spans: List<ParsedFoodSpan>, plateColors: MorselPlateColors) {
    if (spans.isEmpty()) return
    val currentText = asCharSequence()
    for (span in spans) {
        if (span.startIndex in 0 until span.endIndex && span.endIndex <= length) {
            val slice = currentText.subSequence(span.startIndex, span.endIndex)
            if (slice.toString().equals(span.text, ignoreCase = true)) {
                val catColors = plateColors.forCategory(span.primaryCategory)
                addStyle(
                    SpanStyle(
                        background = catColors.container,
                        color = catColors.onContainer,
                        textDecoration = if (span.primaryCategory.isModeration) {
                            TextDecoration.Underline
                        } else {
                            null
                        }
                    ),
                    start = span.startIndex,
                    end = span.endIndex
                )
            }
        }
    }
}

/**
 * Renders [description] with inline color highlights on matched [ParsedItemBalance.spans].
 *
 * Core and accompanying plate categories use their semantic container/onContainer tokens;
 * moderation categories pair neutral stone container styling with a subtle dashed underline so
 * distinctions never rely on color alone.
 */
@Composable
fun HighlightedFoodText(
    description: String,
    parsedItem: ParsedItemBalance?,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 3,
    overflow: TextOverflow = TextOverflow.Ellipsis
) {
    val spans = parsedItem?.spans.orEmpty()
    if (spans.isEmpty() || parsedItem?.description != description) {
        Text(
            text = description,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = overflow,
            modifier = modifier
        )
        return
    }

    val plateColors = LocalMorselPlateColors.current
    val annotated = remember(description, spans, plateColors) {
        buildAnnotatedString {
            append(description)
            for (span in spans) {
                val end = span.endIndex.coerceAtMost(description.length)
                if (span.startIndex in 0 until end) {
                    val catColors = plateColors.forCategory(span.primaryCategory)
                    addStyle(
                        style = SpanStyle(
                            background = catColors.container,
                            color = catColors.onContainer
                        ),
                        start = span.startIndex,
                        end = end
                    )
                }
            }
        }
    }

    val moderationSpans = remember(spans) {
        spans.filter { it.primaryCategory.isModeration }
    }
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    val moderationStrokeColor = plateColors.moderation.accent

    Text(
        text = annotated,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = { layoutResult = it },
        modifier = modifier.then(
            if (moderationSpans.isNotEmpty()) {
                Modifier.drawBehind {
                    val layout = layoutResult ?: return@drawBehind
                    val strokePx = 1.5.dp.toPx()
                    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f)
                    for (span in moderationSpans) {
                        val safeStart = span.startIndex.coerceIn(0, description.length - 1)
                        val safeEnd = (span.endIndex - 1).coerceIn(safeStart, description.length - 1)
                        val startLine = layout.getLineForOffset(safeStart)
                        val endLine = layout.getLineForOffset(safeEnd)
                        for (line in startLine..endLine) {
                            if (line >= layout.lineCount) break
                            val lineStartOffset = if (line == startLine) safeStart else layout.getLineStart(line)
                            val lineEndOffset = if (line == endLine) {
                                safeEnd
                            } else {
                                (layout.getLineEnd(line, visibleEnd = true) - 1).coerceAtLeast(lineStartOffset)
                            }
                            val startBox = layout.getBoundingBox(lineStartOffset)
                            val endBox = layout.getBoundingBox(lineEndOffset)
                            val y = (maxOf(startBox.bottom, endBox.bottom) - strokePx / 2f)
                                .coerceAtMost(size.height - strokePx / 2f)
                            drawLine(
                                color = moderationStrokeColor,
                                start = Offset(startBox.left, y),
                                end = Offset(endBox.right, y),
                                strokeWidth = strokePx,
                                pathEffect = dashEffect
                            )
                        }
                    }
                }
            } else {
                Modifier
            }
        )
    )
}

/**
 * Original Material 3 Compose geometric Healthy Eating Plate icon:
 * left half = Vegetables & Fruits (split top/bottom when both are present),
 * top-right quarter = Whole Grains, bottom-right quarter = Healthy Protein.
 */
@Composable
fun MiniPlateIndicator(
    coveredSections: Set<PlateSection>,
    hasVegetables: Boolean,
    hasFruits: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    includeSemantics: Boolean = true
) {
    val plateColors = LocalMorselPlateColors.current
    val emptyFill = MaterialTheme.colorScheme.surfaceContainerHighest
    val dividerColor = MaterialTheme.colorScheme.surfaceContainerLow
    val outlineColor = MaterialTheme.colorScheme.outlineVariant
    val cd = stringResource(R.string.meal_balance_mini_plate_cd, coveredSections.size)

    Canvas(
        modifier = modifier
            .size(size)
            .then(
                if (includeSemantics) {
                    Modifier.semantics { contentDescription = cd }
                } else {
                    Modifier
                }
            )
    ) {
        val strokePx = (size.toPx() * 0.08f).coerceAtLeast(1.2f)
        val inset = strokePx / 2f
        val diameter = (this.size.minDimension - strokePx).coerceAtLeast(0f)
        val topLeft = Offset(inset, inset)
        val arcSize = Size(diameter, diameter)

        // Left half: Vegetables & Fruits (90°..270°).
        when {
            hasVegetables && hasFruits -> {
                // Top-left (180°..270°): Vegetables; Bottom-left (90°..180°): Fruits.
                drawArc(
                    color = plateColors.vegetables.accent,
                    startAngle = 180f,
                    sweepAngle = 90f,
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize
                )
                drawArc(
                    color = plateColors.fruits.accent,
                    startAngle = 90f,
                    sweepAngle = 90f,
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize
                )
            }

            hasVegetables -> {
                drawArc(
                    color = plateColors.vegetables.accent,
                    startAngle = 90f,
                    sweepAngle = 180f,
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize
                )
            }

            hasFruits -> {
                drawArc(
                    color = plateColors.fruits.accent,
                    startAngle = 90f,
                    sweepAngle = 180f,
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize
                )
            }

            else -> {
                drawArc(
                    color = emptyFill,
                    startAngle = 90f,
                    sweepAngle = 180f,
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize
                )
            }
        }

        // Top-right quarter (270°..360°): Whole Grains.
        drawArc(
            color = if (PlateSection.WHOLE_GRAINS in coveredSections) {
                plateColors.wholeGrains.accent
            } else {
                emptyFill
            },
            startAngle = 270f,
            sweepAngle = 90f,
            useCenter = true,
            topLeft = topLeft,
            size = arcSize
        )

        // Bottom-right quarter (0°..90°): Healthy Protein.
        drawArc(
            color = if (PlateSection.HEALTHY_PROTEIN in coveredSections) {
                plateColors.healthyProtein.accent
            } else {
                emptyFill
            },
            startAngle = 0f,
            sweepAngle = 90f,
            useCenter = true,
            topLeft = topLeft,
            size = arcSize
        )

        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val radius = diameter / 2f

        // Plate divider lines (vertical center split + right-side horizontal split).
        drawLine(
            color = dividerColor,
            start = Offset(center.x, center.y - radius),
            end = Offset(center.x, center.y + radius),
            strokeWidth = strokePx
        )
        drawLine(
            color = dividerColor,
            start = center,
            end = Offset(center.x + radius, center.y),
            strokeWidth = strokePx
        )
        if (hasVegetables && hasFruits) {
            drawLine(
                color = dividerColor,
                start = Offset(center.x - radius, center.y),
                end = center,
                strokeWidth = strokePx * 0.85f
            )
        }

        // Crisp outer rim.
        drawCircle(
            color = outlineColor,
            radius = radius,
            center = center,
            style = Stroke(width = strokePx * 0.75f)
        )
    }
}

/**
 * Compact calm summary text shown inside meal/planned cards when Meal Balance highlights are on.
 */
@Composable
fun SlotBalanceHintRow(summary: SlotBalanceSummary, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val text = formatSlotBalanceHint(summary) ?: return
    val openCd = stringResource(R.string.meal_balance_open_slot_breakdown_cd)
    val rowModifier = if (onClick != null) {
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "$text. $openCd" }
    } else {
        modifier
    }
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun formatSlotBalanceHint(summary: SlotBalanceSummary): String? = when (summary.status) {
    SlotBalanceStatus.BALANCED -> stringResource(R.string.meal_balance_slot_balanced)

    SlotBalanceStatus.PARTIAL -> {
        val missing = summary.missingSections.map { stringResource(it.lowerLabelRes()) }.joinToString(", ")
        stringResource(R.string.meal_balance_slot_partial, summary.coveredSections.size, missing)
    }

    SlotBalanceStatus.NEEDS_CORE_FOOD -> stringResource(R.string.meal_balance_slot_needs_core)

    SlotBalanceStatus.SNACK_OR_DRINK -> {
        val labels = (summary.coveredCategories + summary.moderationCategories)
            .take(3)
            .map { stringResource(it.labelRes()) }
        labels.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    SlotBalanceStatus.UNCLASSIFIED -> null
}

/**
 * Compact daily Healthy Eating Plate balance card shown at the top of a logged day in Day view.
 */
@Composable
fun DayBalanceStrip(summary: DayBalanceSummary, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val plateColors = LocalMorselPlateColors.current
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val tickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)

    val statusText = formatDayBalanceStatus(summary)
    val headlineText = if (summary.loggedMainMeals > 0) {
        val mealsRatio = pluralStringResource(
            R.plurals.meal_balance_day_meals_ratio,
            summary.loggedMainMeals,
            summary.balancedMainMeals,
            summary.loggedMainMeals
        )
        stringResource(R.string.meal_balance_day_summary_with_meals, statusText, mealsRatio)
    } else {
        statusText
    }
    val vegFruitPct = (summary.vegAndFruitShare * 100f).roundToInt()
    val grainPct = (summary.wholeGrainShare * 100f).roundToInt()
    val proteinPct = (summary.proteinShare * 100f).roundToInt()
    val accessibilityText = stringResource(
        R.string.meal_balance_day_cd,
        headlineText,
        vegFruitPct,
        grainPct,
        proteinPct
    )
    val openDayBreakdownLabel = stringResource(R.string.meal_balance_open_day_breakdown_cd)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(
                            onClickLabel = openDayBreakdownLabel,
                            role = Role.Button,
                            onClick = onClick
                        )
                } else {
                    Modifier
                }
            )
            .semantics(mergeDescendants = true) { contentDescription = accessibilityText }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MiniPlateIndicator(
                coveredSections = summary.coveredSections,
                hasVegetables = summary.vegUnits > 0,
                hasFruits = summary.fruitUnits > 0,
                size = 28.dp,
                includeSemantics = false
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = headlineText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                // 6.dp segmented proportional bar with 50% and 75% Healthy Eating Plate target ticks.
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                ) {
                    val corner = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(
                        color = trackColor,
                        size = size,
                        cornerRadius = corner
                    )
                    if (summary.totalCoreUnits > 0) {
                        val segments = listOf(
                            summary.vegShare to plateColors.vegetables.accent,
                            summary.fruitShare to plateColors.fruits.accent,
                            summary.wholeGrainShare to plateColors.wholeGrains.accent,
                            summary.proteinShare to plateColors.healthyProtein.accent
                        )
                        var cursorX = 0f
                        for ((share, segColor) in segments) {
                            if (share <= 0f) continue
                            val segWidth = (size.width * share).coerceAtMost(size.width - cursorX)
                            drawRoundRect(
                                color = segColor,
                                topLeft = Offset(cursorX, 0f),
                                size = Size(segWidth, size.height),
                                cornerRadius = corner
                            )
                            cursorX += segWidth
                        }
                    }

                    // Reference ticks at 50% (½ Veg & Fruit) and 75% (¼ Whole Grains / ¼ Protein).
                    val tickWidth = 1.dp.toPx()
                    drawLine(
                        color = tickColor,
                        start = Offset(size.width * 0.50f, 0f),
                        end = Offset(size.width * 0.50f, size.height),
                        strokeWidth = tickWidth
                    )
                    drawLine(
                        color = tickColor,
                        start = Offset(size.width * 0.75f, 0f),
                        end = Offset(size.width * 0.75f, size.height),
                        strokeWidth = tickWidth
                    )
                }
            }
        }
    }
}

@Composable
internal fun formatDayBalanceStatus(summary: DayBalanceSummary): String = when (summary.tier) {
    DayBalanceTier.BALANCED -> stringResource(R.string.meal_balance_day_balanced)

    DayBalanceTier.NEARLY_BALANCED -> {
        val light = summary.lightSections.firstOrNull()
        val heavy = summary.heavySections.firstOrNull()
        when {
            light != null -> stringResource(R.string.meal_balance_day_light_on, stringResource(light.lowerLabelRes()))
            heavy != null -> stringResource(R.string.meal_balance_day_heavy_on, stringResource(heavy.lowerLabelRes()))
            else -> stringResource(R.string.meal_balance_day_nearly_balanced)
        }
    }

    DayBalanceTier.MISSING_SECTIONS -> {
        val missing = summary.missingSections.map { stringResource(it.lowerLabelRes()) }.joinToString(", ")
        stringResource(R.string.meal_balance_day_add, missing)
    }

    DayBalanceTier.NO_CORE_DATA -> stringResource(R.string.meal_balance_day_no_core)
}

/**
 * Live debounced Healthy Eating Plate preview displayed below item inputs in EditorScreen and
 * PlanMealScreen without interfering with keyboard composition or cursor selection.
 */
@Composable
fun LiveMealBalancePreview(summary: SlotBalanceSummary, modifier: Modifier = Modifier) {
    val allSpans = remember(summary) { summary.parsedItems.flatMap { it.spans } }
    if (allSpans.isEmpty()) return

    val plateColors = LocalMorselPlateColors.current
    val hint = formatSlotBalanceHint(summary)
    val hasVegetables = PlateCategory.VEGETABLES in summary.coveredCategories
    val hasFruits = PlateCategory.FRUITS in summary.coveredCategories

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (summary.status != SlotBalanceStatus.SNACK_OR_DRINK) {
                    MiniPlateIndicator(
                        coveredSections = summary.coveredSections,
                        hasVegetables = hasVegetables,
                        hasFruits = hasFruits,
                        size = 20.dp
                    )
                }
                Text(
                    text = hint ?: stringResource(R.string.meal_balance_live_preview_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            FlexBox(
                modifier = Modifier.fillMaxWidth(),
                config = {
                    wrap(FlexWrap.Wrap)
                    gap(6.dp)
                }
            ) {
                allSpans.forEach { span ->
                    val catColors = plateColors.forCategory(span.primaryCategory)
                    val categoryLabel = stringResource(span.primaryCategory.labelRes())
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = catColors.container
                    ) {
                        Text(
                            text = stringResource(R.string.meal_balance_live_token, span.text, categoryLabel),
                            style = MaterialTheme.typography.labelSmall,
                            color = catColors.onContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@MorselPreviewLightDark
@Composable
private fun MealBalanceComponentsPreview() {
    val parser = remember { MealBalanceParser() }
    val parsed = remember {
        parser.parseItem("Granola, frozen blueberries, and greek yogurt", ItemType.FOOD)
    }
    val slotSummary = remember {
        MealBalanceCalculator.evaluateSlot(EntrySlot.BREAKFAST, listOf(parsed))
    }
    val daySummary = remember {
        DayBalanceSummary(
            date = LocalDate.of(2026, 11, 23),
            tier = DayBalanceTier.BALANCED,
            vegUnits = 2,
            fruitUnits = 1,
            wholeGrainUnits = 2,
            proteinUnits = 2,
            totalCoreUnits = 7,
            vegShare = 2f / 7f,
            fruitShare = 1f / 7f,
            vegAndFruitShare = 3f / 7f,
            wholeGrainShare = 2f / 7f,
            proteinShare = 2f / 7f,
            coveredSections = PlateSection.entries.toSet(),
            missingSections = emptySet(),
            lightSections = emptySet(),
            heavySections = emptySet(),
            balancedMainMeals = 2,
            loggedMainMeals = 3,
            slotSummaries = listOf(slotSummary),
            hasHealthyOils = true,
            healthyDrinkCount = 2,
            dairyCount = 1,
            fruitJuiceCount = 0,
            sugaryDrinkCount = 0,
            refinedGrainCount = 0,
            potatoCount = 0,
            redOrProcessedMeatCount = 0,
            alcoholCount = 0,
            sweetsCount = 0
        )
    }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DayBalanceStrip(summary = daySummary)
            HighlightedFoodText(
                description = parsed.description,
                parsedItem = parsed,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            LiveMealBalancePreview(summary = slotSummary)
        }
    }
}
