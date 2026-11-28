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
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodAutocompleteSource
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import kotlinx.coroutines.flow.drop

private const val MAX_PENDING_SYNCED_TEXT_EVENTS = 32

private class SyncedTextFieldTracker {
    val pendingEmitted = ArrayDeque<String>()
    var suppressedExternalText: String? = null
}

/**
 * Keeps a state-based [TextFieldState] synchronized with an external UDF [text] value while
 * keeping user typing synchronous in the IME buffer and placing the cursor at the end whenever
 * [text] is replaced externally (such as autocomplete selection, AI prefill, undo, or form reset).
 */
@Composable
fun rememberSyncedTextFieldState(text: String, onTextChange: (String) -> Unit): TextFieldState {
    val state = rememberTextFieldState(initialText = text)
    val latestOnTextChange by rememberUpdatedState(onTextChange)
    val tracker = remember(state) { SyncedTextFieldTracker() }

    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }
            .drop(1)
            .collect { current ->
                if (current == tracker.suppressedExternalText) {
                    tracker.suppressedExternalText = null
                } else {
                    tracker.suppressedExternalText = null
                    if (tracker.pendingEmitted.size >= MAX_PENDING_SYNCED_TEXT_EVENTS) {
                        tracker.pendingEmitted.removeFirst()
                    }
                    tracker.pendingEmitted.addLast(current)
                    latestOnTextChange(current)
                }
            }
    }

    SideEffect(text) {
        val echoIndex = tracker.pendingEmitted.indexOf(text)
        if (echoIndex >= 0) {
            repeat(echoIndex + 1) { tracker.pendingEmitted.removeFirst() }
            return@SideEffect
        }
        tracker.pendingEmitted.clear()
        if (state.text.toString() != text) {
            tracker.suppressedExternalText = text
            state.setTextAndPlaceCursorAtEnd(text)
        }
    }

    return state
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
                    suggestion.isFavorite -> R.drawable.ic_star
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
                        tint = if (suggestion.source == FoodAutocompleteSource.PERSONAL || suggestion.isFavorite) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = visibleLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        suggestion.supportingText?.let { subtitle ->
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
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
                    suggestion.isFavorite -> R.drawable.ic_star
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
