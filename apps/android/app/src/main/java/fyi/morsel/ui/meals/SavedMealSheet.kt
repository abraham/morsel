package fyi.morsel.ui.meals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.rememberSyncedTextFieldState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedMealSheet(
    draft: SavedMealSheetDraft,
    isSaving: Boolean,
    canPlanMeal: Boolean,
    callbacks: MealsCallbacks
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    ModalBottomSheet(
        onDismissRequest = callbacks.onDismissSheet,
        sheetState = sheetState,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(top = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(
                    if (draft.isExistingSavedMeal) {
                        R.string.meals_sheet_title_edit
                    } else {
                        R.string.meals_sheet_title_save
                    }
                ),
                style = MaterialTheme.typography.titleLarge
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { callbacks.onLogNow(draft) },
                    enabled = !isSaving && draft.description.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_food),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.meals_sheet_action_log_now))
                }
                if (canPlanMeal) {
                    FilledTonalButton(
                        onClick = { callbacks.onPlanMeal(draft) },
                        enabled = !isSaving && draft.description.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_calendar_plan),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.meals_sheet_action_plan_meal))
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            draft.error?.let { error ->
                val messageRes = when (error) {
                    SavedMealSheetError.EMPTY_DESCRIPTION -> R.string.meals_sheet_error_empty_description
                    SavedMealSheetError.NEED_NAME_OR_FAVORITE -> R.string.meals_sheet_error_need_name_or_favorite
                    SavedMealSheetError.SAVE_FAILED -> R.string.meals_sheet_error_save_failed
                    SavedMealSheetError.DELETE_FAILED -> R.string.meals_sheet_error_delete_failed
                }
                MorselErrorBanner(message = stringResource(messageRes))
            }

            val nameState = rememberSyncedTextFieldState(
                text = draft.name,
                onTextChange = callbacks.onSheetNameChange
            )
            IncognitoTextInput {
                OutlinedTextField(
                    state = nameState,
                    enabled = !isSaving,
                    label = { Text(stringResource(R.string.meals_sheet_name_label)) },
                    placeholder = { Text(stringResource(R.string.meals_sheet_name_placeholder)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            val descriptionState = rememberSyncedTextFieldState(
                text = draft.description,
                onTextChange = callbacks.onSheetDescriptionChange
            )
            IncognitoTextInput {
                OutlinedTextField(
                    state = descriptionState,
                    enabled = !isSaving,
                    label = { Text(stringResource(R.string.meals_sheet_description_label)) },
                    supportingText = { Text(stringResource(R.string.meals_sheet_description_supporting)) },
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 4),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.meals_sheet_favorite_label),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = stringResource(R.string.meals_sheet_favorite_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = draft.isFavorite,
                    onCheckedChange = callbacks.onSheetFavoriteChange,
                    enabled = !isSaving
                )
            }

            SavedMealSlotChips(
                selectedSlot = draft.defaultSlot,
                enabled = !isSaving,
                onSlotChange = callbacks.onSheetSlotChange
            )

            SavedMealPreparationChips(
                selectedPreparation = draft.defaultPreparation,
                enabled = !isSaving,
                onPreparationChange = callbacks.onSheetPreparationChange
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (draft.isExistingSavedMeal) {
                    TextButton(
                        onClick = callbacks.onRemoveSavedMeal,
                        enabled = !isSaving,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.meals_sheet_action_remove),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = callbacks.onSaveSheet,
                    enabled = !isSaving,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
        }
    }
}

@Composable
private fun SavedMealSlotChips(selectedSlot: EntrySlot?, enabled: Boolean, onSlotChange: (EntrySlot?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.meals_sheet_default_slot_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                columnGap(8.dp)
                rowGap(4.dp)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            EntrySlot.entries.forEach { slot ->
                val selected = selectedSlot == slot
                FilterChip(
                    selected = selected,
                    onClick = { onSlotChange(if (selected) null else slot) },
                    enabled = enabled,
                    label = { Text(stringResource(slot.labelRes())) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Checkbox }
                )
            }
        }
    }
}

@Composable
private fun SavedMealPreparationChips(
    selectedPreparation: Preparation?,
    enabled: Boolean,
    onPreparationChange: (Preparation?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.meals_sheet_default_preparation_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                columnGap(8.dp)
                rowGap(4.dp)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Preparation.entries.forEach { prep ->
                val selected = selectedPreparation == prep
                FilterChip(
                    selected = selected,
                    onClick = { onPreparationChange(if (selected) null else prep) },
                    enabled = enabled,
                    label = { Text(stringResource(prep.labelRes())) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Checkbox }
                )
            }
        }
    }
}
