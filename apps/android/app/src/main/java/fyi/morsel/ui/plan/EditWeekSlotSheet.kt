package fyi.morsel.ui.plan

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.data.WeekSlotDraft
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.ui.balance.LiveMealBalancePreview
import fyi.morsel.ui.balance.findParsedItem
import fyi.morsel.ui.balance.rememberMealBalanceOutputTransformation
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.FoodAutocompleteChipStrip
import fyi.morsel.ui.common.FoodAutocompletePanel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import fyi.morsel.ui.theme.tabularNumbers
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

private data class EditableSlotItem(val localId: Int, val type: ItemType, val description: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditWeekSlotSheet(
    slotDraft: WeekSlotDraft,
    editableDays: List<WeekDayDraft>,
    defaultSlotTime: LocalTime,
    recentSuggestions: List<RecentMealSuggestion>,
    autocompleteSuggestions: List<FoodAutocompleteSuggestion>,
    balanceHighlightsEnabled: Boolean,
    balanceParser: MealBalanceParser?,
    onAutocompleteQueryChange: (String?, ItemType) -> Unit,
    onBuildAutocompleteInsert: (String, FoodAutocompleteSuggestion) -> String,
    onApply: (items: List<PlannedItemInput>, plannedTime: LocalTime?, repeatDates: Set<LocalDate>) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = DateFormat.is24HourFormat(context)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var nextLocalId by remember(slotDraft) { mutableIntStateOf(slotDraft.items.size + 1) }
    var items by remember(slotDraft) {
        mutableStateOf(
            if (slotDraft.items.isNotEmpty()) {
                slotDraft.items.mapIndexed { idx, item ->
                    EditableSlotItem(localId = idx, type = item.type, description = item.description)
                }
            } else {
                listOf(EditableSlotItem(localId = 0, type = ItemType.FOOD, description = ""))
            }
        )
    }
    var focusedItemIndex by remember(slotDraft) { mutableIntStateOf(0) }
    var plannedTime by remember(slotDraft) { mutableStateOf(slotDraft.plannedTime) }
    var showTimePicker by remember { mutableStateOf(false) }
    var repeatDates by remember(slotDraft) { mutableStateOf<Set<LocalDate>>(emptySet()) }

    DisposableEffect(Unit) {
        onDispose {
            onAutocompleteQueryChange(null, ItemType.FOOD)
        }
    }

    val liveBalanceSummary = remember(items, balanceHighlightsEnabled, balanceParser) {
        if (!balanceHighlightsEnabled || balanceParser == null) {
            null
        } else {
            val nonBlank = items.filter { it.description.isNotBlank() }
            if (nonBlank.isEmpty()) {
                null
            } else {
                val parsed = nonBlank.map { item ->
                    balanceParser.parseItem(item.description, item.type)
                }
                MealBalanceCalculator.evaluateSlot(slotDraft.slot, parsed)
            }
        }
    }

    val dayTitle = "${DateTimeFormatting.formatFullWeekday(slotDraft.date.dayOfWeek, locale)} · " +
        stringResource(slotDraft.slot.labelRes())
    val effectiveTime = plannedTime ?: defaultSlotTime
    val formattedTime = DateTimeFormatting.formatLocalTime(effectiveTime, is24Hour, locale)
    val timeChipLabel = if (plannedTime == null) {
        stringResource(R.string.plan_meal_time_default_value, formattedTime)
    } else {
        formattedTime
    }

    val otherEditableDays = remember(editableDays, slotDraft.date) {
        editableDays.filter { it.isEditable && it.date != slotDraft.date }
    }
    val weekdayEditableDates = remember(otherEditableDays) {
        otherEditableDays
            .filter {
                it.date.dayOfWeek != DayOfWeek.SATURDAY && it.date.dayOfWeek != DayOfWeek.SUNDAY
            }
            .map { it.date }
            .toSet()
    }
    val allOtherEditableDates = remember(otherEditableDays) { otherEditableDays.map { it.date }.toSet() }

    val matchingRecent = remember(recentSuggestions, slotDraft.slot) {
        recentSuggestions
            .sortedWith(
                compareByDescending<RecentMealSuggestion> { it.isFavorite && it.inferredSlot == slotDraft.slot }
                    .thenByDescending { it.isFavorite }
                    .thenByDescending { it.isSaved && it.inferredSlot == slotDraft.slot }
                    .thenByDescending { it.isSaved }
                    .thenByDescending { it.inferredSlot == slotDraft.slot }
            )
            .take(10)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = dayTitle,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() }
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.onboarding_action_close)
                    )
                }
            }

            items.forEachIndexed { index, item ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (items.size > 1) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.editor_item_header, index + 1),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            IconButton(
                                onClick = {
                                    items = items.filterIndexed { i, _ -> i != index }
                                    focusedItemIndex = focusedItemIndex.coerceAtMost(items.lastIndex.coerceAtLeast(0))
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.action_remove_item_cd)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
                    ) {
                        ToggleButton(
                            checked = item.type == ItemType.FOOD,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    items = items.mapIndexed { i, it ->
                                        if (i == index) it.copy(type = ItemType.FOOD) else it
                                    }
                                    if (focusedItemIndex == index) {
                                        onAutocompleteQueryChange(item.description, ItemType.FOOD)
                                    }
                                }
                            },
                            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                            modifier = Modifier
                                .weight(1f)
                                .semantics { role = Role.RadioButton }
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_food),
                                contentDescription = null,
                                modifier = Modifier.size(ToggleButtonDefaults.IconSize)
                            )
                            Spacer(modifier = Modifier.size(ToggleButtonDefaults.IconSpacing))
                            Text(text = stringResource(R.string.item_type_food))
                        }
                        ToggleButton(
                            checked = item.type == ItemType.DRINK,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    items = items.mapIndexed { i, it ->
                                        if (i == index) it.copy(type = ItemType.DRINK) else it
                                    }
                                    if (focusedItemIndex == index) {
                                        onAutocompleteQueryChange(item.description, ItemType.DRINK)
                                    }
                                }
                            },
                            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                            modifier = Modifier
                                .weight(1f)
                                .semantics { role = Role.RadioButton }
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_drink),
                                contentDescription = null,
                                modifier = Modifier.size(ToggleButtonDefaults.IconSize)
                            )
                            Spacer(modifier = Modifier.size(ToggleButtonDefaults.IconSpacing))
                            Text(text = stringResource(R.string.item_type_drink))
                        }
                    }

                    val nonBlankIndex = remember(items, index) {
                        items.take(index).count { it.description.isNotBlank() }
                    }
                    val parsedBalance = liveBalanceSummary.findParsedItem(nonBlankIndex, item.description)
                    val balanceOutputTransformation = rememberMealBalanceOutputTransformation(parsedBalance)
                    val textState = rememberSyncedTextFieldState(
                        text = item.description,
                        onTextChange = { nextText ->
                            items = items.mapIndexed { i, it ->
                                if (i == index) it.copy(description = nextText) else it
                            }
                            focusedItemIndex = index
                            onAutocompleteQueryChange(nextText, item.type)
                        }
                    )
                    IncognitoTextInput {
                        OutlinedTextField(
                            state = textState,
                            outputTransformation = balanceOutputTransformation,
                            shape = MaterialTheme.shapes.medium,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                            ),
                            label = {
                                Text(
                                    text = stringResource(
                                        if (item.type == ItemType.DRINK) {
                                            R.string.plan_meal_description_label_drink
                                        } else {
                                            R.string.plan_meal_description_label
                                        }
                                    )
                                )
                            },
                            placeholder = {
                                Text(
                                    text = stringResource(
                                        if (item.type == ItemType.DRINK) {
                                            R.string.plan_meal_description_placeholder_drink
                                        } else {
                                            R.string.plan_meal_description_placeholder
                                        }
                                    )
                                )
                            },
                            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { focusState ->
                                    if (focusState.isFocused) {
                                        focusedItemIndex = index
                                        onAutocompleteQueryChange(item.description, item.type)
                                    }
                                }
                        )
                    }

                    if (focusedItemIndex == index && autocompleteSuggestions.isNotEmpty()) {
                        if (item.description.isBlank()) {
                            FoodAutocompleteChipStrip(
                                suggestions = autocompleteSuggestions,
                                onSelect = { suggestion ->
                                    val inserted = onBuildAutocompleteInsert(item.description, suggestion)
                                    items = items.mapIndexed { i, it ->
                                        if (i == index) it.copy(description = inserted) else it
                                    }
                                    onAutocompleteQueryChange(null, item.type)
                                },
                                heading = stringResource(R.string.autocomplete_recent_label)
                            )
                        } else {
                            FoodAutocompletePanel(
                                suggestions = autocompleteSuggestions,
                                onSelect = { suggestion ->
                                    val inserted = onBuildAutocompleteInsert(item.description, suggestion)
                                    items = items.mapIndexed { i, it ->
                                        if (i == index) it.copy(description = inserted) else it
                                    }
                                    onAutocompleteQueryChange(null, item.type)
                                },
                                contextItemType = item.type
                            )
                        }
                    }
                }
            }

            if (matchingRecent.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.plan_meal_reuse_recent_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(matchingRecent, key = { "${it.type.name}_${it.description}" }) { suggestion ->
                            AssistChip(
                                onClick = {
                                    val targetIdx = focusedItemIndex.coerceIn(0, items.lastIndex)
                                    val targetItem = items[targetIdx]
                                    items = if (targetItem.description.isBlank()) {
                                        items.mapIndexed { i, it ->
                                            if (i == targetIdx) {
                                                it.copy(type = suggestion.type, description = suggestion.description)
                                            } else {
                                                it
                                            }
                                        }
                                    } else {
                                        items + EditableSlotItem(
                                            localId = nextLocalId++,
                                            type = suggestion.type,
                                            description = suggestion.description
                                        )
                                    }
                                },
                                leadingIcon = if (suggestion.isFavorite || suggestion.isSaved) {
                                    {
                                        Icon(
                                            painter = painterResource(
                                                if (suggestion.isFavorite) R.drawable.ic_star else R.drawable.ic_meals
                                            ),
                                            contentDescription = null,
                                            tint = if (suggestion.isFavorite) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else {
                                    null
                                },
                                label = {
                                    Text(
                                        text = suggestion.displayTitle,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = {
                        items = items + EditableSlotItem(
                            localId = nextLocalId++,
                            type = ItemType.FOOD,
                            description = ""
                        )
                        focusedItemIndex = items.lastIndex
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(imageVector = Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.action_add_another_item))
                }

                AssistChip(
                    onClick = { showTimePicker = true },
                    label = {
                        Text(
                            text = timeChipLabel,
                            style = MaterialTheme.typography.labelLarge.tabularNumbers()
                        )
                    },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_schedule),
                            contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }

            liveBalanceSummary?.let { summary ->
                LiveMealBalancePreview(summary = summary)
            }

            if (otherEditableDays.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.plan_next_week_repeat_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlexBox(
                        config = {
                            wrap(FlexWrap.Wrap)
                            rowGap(4.dp)
                            columnGap(8.dp)
                        }
                    ) {
                        if (weekdayEditableDates.isNotEmpty()) {
                            val weekdaysSelected = weekdayEditableDates.all { it in repeatDates }
                            FilterChip(
                                selected = weekdaysSelected,
                                onClick = {
                                    repeatDates = if (weekdaysSelected) {
                                        repeatDates - weekdayEditableDates
                                    } else {
                                        repeatDates + weekdayEditableDates
                                    }
                                },
                                label = { Text(text = stringResource(R.string.plan_next_week_repeat_weekdays)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                        val allSelected = allOtherEditableDates.all { it in repeatDates }
                        FilterChip(
                            selected = allSelected,
                            onClick = {
                                repeatDates = if (allSelected) emptySet() else allOtherEditableDates
                            },
                            label = { Text(text = stringResource(R.string.plan_next_week_repeat_all_days)) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }

                    FlexBox(
                        config = {
                            wrap(FlexWrap.Wrap)
                            columnGap(6.dp)
                            rowGap(6.dp)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        editableDays.forEach { day ->
                            val isCurrent = day.date == slotDraft.date
                            val isSelected = isCurrent || day.date in repeatDates
                            val shortDay = DateTimeFormatting.formatNarrowWeekday(day.date.dayOfWeek, locale)
                            val fullDay = DateTimeFormatting.formatFullWeekday(day.date.dayOfWeek, locale)
                            Surface(
                                shape = CircleShape,
                                color = when {
                                    isCurrent -> MaterialTheme.colorScheme.primary
                                    isSelected -> MaterialTheme.colorScheme.secondaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                                },
                                border = if (!isSelected) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = day.isEditable && !isCurrent) {
                                        repeatDates = if (day.date in repeatDates) {
                                            repeatDates - day.date
                                        } else {
                                            repeatDates + day.date
                                        }
                                    }
                                    .semantics {
                                        contentDescription = fullDay
                                        selected = isSelected
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = shortDay,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = when {
                                            isCurrent -> MaterialTheme.colorScheme.onPrimary
                                            isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
                                            day.isEditable -> MaterialTheme.colorScheme.onSurface
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!slotDraft.isEmpty) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.plan_next_week_clear_slot),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                Button(
                    onClick = {
                        val cleaned = items
                            .map { PlannedItemInput(type = it.type, description = it.description.trim()) }
                            .filter { it.description.isNotEmpty() }
                        onApply(cleaned, plannedTime, repeatDates)
                    },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.onboarding_action_done))
                }
            }
        }
    }

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = effectiveTime.hour,
            initialMinute = effectiveTime.minute,
            is24Hour = is24Hour
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text(text = stringResource(R.string.plan_meal_time_picker_title)) },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        plannedTime = LocalTime.of(timePickerState.hour, timePickerState.minute)
                        showTimePicker = false
                    }
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (plannedTime != null) {
                        TextButton(
                            onClick = {
                                plannedTime = null
                                showTimePicker = false
                            }
                        ) {
                            Text(text = stringResource(R.string.plan_next_week_reset_time))
                        }
                    }
                    TextButton(onClick = { showTimePicker = false }) {
                        Text(text = stringResource(R.string.action_cancel))
                    }
                }
            }
        )
    }
}
