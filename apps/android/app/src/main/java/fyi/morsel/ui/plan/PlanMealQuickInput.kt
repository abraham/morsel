package fyi.morsel.ui.plan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.ParsedMealPlanDraft
import fyi.morsel.data.PlannedEntryScheduleCalculator
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import java.time.LocalDate
import java.util.Locale

@Composable
internal fun PlanMealQuickInputSection(
    text: String,
    parsed: ParsedMealPlanDraft?,
    applied: Boolean,
    showParseWithGemmaChip: Boolean,
    isParsingWithGemma: Boolean,
    gemmaParseError: Boolean,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onTextChange: (String) -> Unit,
    onApply: () -> Unit,
    onParseWithGemma: () -> Unit,
    onCancelGemmaParse: () -> Unit
) {
    val canApply = enabled && !isParsingWithGemma && text.isNotBlank() && parsed != null &&
        (parsed.confidence != ParseConfidence.LOW || parsed.items.isNotEmpty())

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val quickInputState = rememberSyncedTextFieldState(
            text = text,
            onTextChange = onTextChange
        )
        IncognitoTextInput {
            OutlinedTextField(
                state = quickInputState,
                enabled = enabled && !isParsingWithGemma,
                label = { Text(text = stringResource(R.string.plan_meal_quick_input_label)) },
                placeholder = { Text(text = stringResource(R.string.plan_meal_quick_input_placeholder)) },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done
                ),
                onKeyboardAction = { if (canApply) onApply() },
                trailingIcon = {
                    if (text.isNotBlank() && !isParsingWithGemma) {
                        IconButton(
                            onClick = onApply,
                            enabled = canApply
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.plan_meal_quick_input_apply_cd)
                            )
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (isParsingWithGemma) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
                Text(
                    text = stringResource(R.string.plan_meal_parsing_with_gemma),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                TextButton(
                    onClick = onCancelGemmaParse,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        } else if (applied) {
            Text(
                text = stringResource(R.string.plan_meal_quick_input_applied),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        } else if (parsed != null && parsed.confidence != ParseConfidence.LOW) {
            val summaryText = formatQuickInputPreview(parsed, today, locale)
            if (summaryText != null) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        if (showParseWithGemmaChip) {
            AssistChip(
                onClick = onParseWithGemma,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_parse_with_gemma)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_sparkle),
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        if (gemmaParseError) {
            Text(
                text = stringResource(R.string.plan_meal_gemma_parse_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun formatQuickInputPreview(parsed: ParsedMealPlanDraft, today: LocalDate, locale: Locale): String? {
    val slotLabel = parsed.slot?.let { stringResource(it.labelRes()) }
    val dates = parsed.schedule?.let(PlannedEntryScheduleCalculator::resolveDates).orEmpty()
    val dateSummary = when {
        dates.isEmpty() -> null

        dates.size == 1 -> formatPlanShortDate(dates.first(), today, locale)

        else -> {
            val start = formatPlanShortDate(dates.first(), today, locale)
            val end = formatPlanShortDate(dates.last(), today, locale)
            "$start – $end (${dates.size})"
        }
    }
    return when {
        slotLabel != null && dateSummary != null ->
            stringResource(R.string.plan_meal_quick_input_parsed, slotLabel, dateSummary)

        slotLabel != null -> slotLabel

        dateSummary != null -> dateSummary

        else -> null
    }
}
