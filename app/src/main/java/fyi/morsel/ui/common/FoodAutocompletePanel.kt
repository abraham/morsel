package fyi.morsel.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodAutocompleteSource
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion

/**
 * Keeps an in-memory [TextFieldValue] synchronized with an external [text] state while preserving
 * the user's cursor during manual typing and moving the cursor to the end whenever [text] is
 * replaced externally (such as selecting an autocomplete suggestion or applying AI prefill).
 */
@Composable
fun rememberSyncedTextFieldValue(
    text: String,
    onTextChange: (String) -> Unit
): Pair<TextFieldValue, (TextFieldValue) -> Unit> {
    var fieldValue by remember { mutableStateOf(TextFieldValue(text = text, selection = TextRange(text.length))) }
    if (fieldValue.text != text) {
        fieldValue = TextFieldValue(text = text, selection = TextRange(text.length))
    }
    val onValueChange: (TextFieldValue) -> Unit = { updated ->
        fieldValue = updated
        if (updated.text != text) {
            onTextChange(updated.text)
        }
    }
    return fieldValue to onValueChange
}

/**
 * Inline, non-focus-stealing Material 3 suggestion panel rendered directly below an active food
 * or drink input field. Preserves soft-keyboard focus and `48.dp` minimum row targets.
 */
@Composable
fun FoodAutocompletePanel(
    suggestions: List<FoodAutocompleteSuggestion>,
    onSelect: (FoodAutocompleteSuggestion) -> Unit,
    modifier: Modifier = Modifier,
    contextItemType: ItemType? = null
) {
    if (suggestions.isEmpty()) return
    val availableState = pluralStringResource(
        R.plurals.autocomplete_suggestions_available_cd,
        suggestions.size,
        suggestions.size
    )
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                liveRegion = LiveRegionMode.Polite
                stateDescription = availableState
            },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            suggestions.forEachIndexed { index, suggestion ->
                val sourceLabel = stringResource(
                    when (suggestion.source) {
                        FoodAutocompleteSource.PERSONAL -> R.string.autocomplete_source_personal
                        FoodAutocompleteSource.CATALOG -> R.string.autocomplete_source_catalog
                    }
                )
                val visibleLabel = if (suggestion.matchedAlias != null) {
                    stringResource(
                        R.string.autocomplete_alias_display,
                        suggestion.displayText,
                        suggestion.matchedAlias
                    )
                } else {
                    suggestion.displayText
                }
                val rowCd = stringResource(
                    R.string.autocomplete_suggestion_cd,
                    suggestion.displayText,
                    sourceLabel
                )
                val iconRes = when {
                    suggestion.source == FoodAutocompleteSource.PERSONAL -> R.drawable.ic_history
                    suggestion.type == ItemType.DRINK -> R.drawable.ic_drink
                    else -> R.drawable.ic_food
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onSelect(suggestion) }
                        .semantics { contentDescription = rowCd }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = if (suggestion.source == FoodAutocompleteSource.PERSONAL) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = visibleLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (contextItemType != null && suggestion.type != contextItemType) {
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ) {
                            Text(
                                text = stringResource(
                                    if (suggestion.type == ItemType.DRINK) {
                                        R.string.autocomplete_type_drink
                                    } else {
                                        R.string.autocomplete_type_food
                                    }
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                if (index < suggestions.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
            }
        }
    }
}

/**
 * Compact horizontal suggestion chip strip for empty-input personal recents or above the Shopping
 * List manual-add bar, preserving `48.dp` touch targets and clear TalkBack source descriptions.
 */
@Composable
fun FoodAutocompleteChipStrip(
    suggestions: List<FoodAutocompleteSuggestion>,
    onSelect: (FoodAutocompleteSuggestion) -> Unit,
    modifier: Modifier = Modifier,
    heading: String? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    if (suggestions.isEmpty()) return
    val availableState = pluralStringResource(
        R.plurals.autocomplete_suggestions_available_cd,
        suggestions.size,
        suggestions.size
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                liveRegion = LiveRegionMode.Polite
                stateDescription = availableState
            },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (heading != null) {
            Text(
                text = heading,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = contentPadding
        ) {
            items(
                items = suggestions,
                key = { "${it.source.name}:${it.type.name}:${it.displayText}" }
            ) { suggestion ->
                val sourceLabel = stringResource(
                    when (suggestion.source) {
                        FoodAutocompleteSource.PERSONAL -> R.string.autocomplete_source_personal
                        FoodAutocompleteSource.CATALOG -> R.string.autocomplete_source_catalog
                    }
                )
                val chipCd = stringResource(
                    R.string.autocomplete_suggestion_cd,
                    suggestion.displayText,
                    sourceLabel
                )
                val iconRes = when {
                    suggestion.source == FoodAutocompleteSource.PERSONAL -> R.drawable.ic_history
                    suggestion.type == ItemType.DRINK -> R.drawable.ic_drink
                    else -> R.drawable.ic_food
                }
                SuggestionChip(
                    onClick = { onSelect(suggestion) },
                    icon = {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = {
                        Text(
                            text = suggestion.displayText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = chipCd }
                )
            }
        }
    }
}
