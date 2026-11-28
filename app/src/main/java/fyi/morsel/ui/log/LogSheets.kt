package fyi.morsel.ui.log

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.PlannedEntry
import fyi.morsel.ui.balance.DayBalanceBottomSheet
import fyi.morsel.ui.balance.HealthyEatingPlateAboutSheet
import fyi.morsel.ui.balance.SlotBalanceBottomSheet
import fyi.morsel.ui.common.labelRes

@Composable
internal fun LogModalSheets(
    uiState: LogUiState,
    callbacks: LogCallbacks,
    actionSheetPlanId: Long?,
    onDismissActionSheet: () -> Unit,
    balanceSheetDayIso: String?,
    onDismissDayBalance: () -> Unit,
    balanceSheetEntryId: Long?,
    onDismissEntryBalance: () -> Unit,
    balanceSheetPlanId: Long?,
    onDismissPlannedBalance: () -> Unit,
    showHealthyPlateAbout: Boolean,
    onOpenHealthyPlateAbout: () -> Unit,
    onDismissHealthyPlateAbout: () -> Unit
) {
    val activeSheetPlan = remember(actionSheetPlanId, uiState.daySections) {
        val targetId = actionSheetPlanId ?: return@remember null
        uiState.daySections.firstNotNullOfOrNull { section ->
            section.plannedEntries.firstOrNull { it.id == targetId }
        }
    }
    if (activeSheetPlan != null) {
        PlannedEntryActionSheet(
            plan = activeSheetPlan,
            onLogNow = {
                onDismissActionSheet()
                callbacks.onLogPlannedEntry(activeSheetPlan.id)
            },
            onLogWithPhoto = {
                onDismissActionSheet()
                callbacks.onLogPlannedWithPhoto(activeSheetPlan)
            },
            onEdit = {
                onDismissActionSheet()
                callbacks.onEditPlannedEntry(activeSheetPlan.id)
            },
            onSkip = {
                onDismissActionSheet()
                callbacks.onSkipPlannedEntry(activeSheetPlan.id)
            },
            onDelete = {
                onDismissActionSheet()
                callbacks.onDeletePlannedEntry(activeSheetPlan.id)
            },
            onDismiss = onDismissActionSheet
        )
    }

    val activeDayBalance = remember(balanceSheetDayIso, uiState.daySections) {
        val iso = balanceSheetDayIso ?: return@remember null
        uiState.daySections.firstOrNull { it.date.toString() == iso }?.dayBalance
    }
    if (activeDayBalance != null) {
        DayBalanceBottomSheet(
            summary = activeDayBalance,
            onOpenAbout = onOpenHealthyPlateAbout,
            onDismiss = onDismissDayBalance
        )
    }

    val activeEntryBalance = remember(balanceSheetEntryId, uiState.daySections) {
        val targetId = balanceSheetEntryId ?: return@remember null
        uiState.daySections.firstNotNullOfOrNull { section -> section.entryBalances[targetId] }
    }
    if (activeEntryBalance != null) {
        val slotTitle = activeEntryBalance.slot?.let { stringResource(it.labelRes()) }
            ?: stringResource(R.string.meal_balance_slot_unslotted_meal)
        SlotBalanceBottomSheet(
            title = slotTitle,
            summary = activeEntryBalance,
            canAnalyzeWithGemma = uiState.canAnalyzeBalanceWithGemma,
            isAnalyzingWithGemma = uiState.isAnalyzingBalanceWithGemma,
            gemmaError = uiState.gemmaBalanceError,
            onApplySpanOverride = { item, start, end, phrase, categories, rememberForPhrase ->
                callbacks.onApplyBalanceSpanOverride(
                    false,
                    item,
                    start,
                    end,
                    phrase,
                    categories,
                    rememberForPhrase
                )
            },
            onResetItemOverride = { itemId -> callbacks.onResetBalanceItemOverride(false, itemId) },
            onAnalyzeWithGemma = { callbacks.onAnalyzeSlotBalanceWithGemma(false, activeEntryBalance.parsedItems) },
            onCancelGemmaAnalysis = callbacks.onCancelGemmaBalanceAnalysis,
            onOpenAbout = onOpenHealthyPlateAbout,
            onDismiss = {
                callbacks.onCancelGemmaBalanceAnalysis()
                onDismissEntryBalance()
            }
        )
    }

    val activePlannedBalance = remember(balanceSheetPlanId, uiState.daySections) {
        val targetId = balanceSheetPlanId ?: return@remember null
        uiState.daySections.firstNotNullOfOrNull { section -> section.plannedBalances[targetId] }
    }
    if (activePlannedBalance != null) {
        val slotTitle = activePlannedBalance.slot?.let { stringResource(it.labelRes()) }
            ?: stringResource(R.string.meal_balance_slot_unslotted_meal)
        SlotBalanceBottomSheet(
            title = slotTitle,
            summary = activePlannedBalance,
            canAnalyzeWithGemma = uiState.canAnalyzeBalanceWithGemma,
            isAnalyzingWithGemma = uiState.isAnalyzingBalanceWithGemma,
            gemmaError = uiState.gemmaBalanceError,
            onApplySpanOverride = { item, start, end, phrase, categories, rememberForPhrase ->
                callbacks.onApplyBalanceSpanOverride(
                    true,
                    item,
                    start,
                    end,
                    phrase,
                    categories,
                    rememberForPhrase
                )
            },
            onResetItemOverride = { itemId -> callbacks.onResetBalanceItemOverride(true, itemId) },
            onAnalyzeWithGemma = { callbacks.onAnalyzeSlotBalanceWithGemma(true, activePlannedBalance.parsedItems) },
            onCancelGemmaAnalysis = callbacks.onCancelGemmaBalanceAnalysis,
            onOpenAbout = onOpenHealthyPlateAbout,
            onDismiss = {
                callbacks.onCancelGemmaBalanceAnalysis()
                onDismissPlannedBalance()
            }
        )
    }

    if (showHealthyPlateAbout) {
        HealthyEatingPlateAboutSheet(onDismiss = onDismissHealthyPlateAbout)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlannedEntryActionSheet(
    plan: PlannedEntry,
    onLogNow: () -> Unit,
    onLogWithPhoto: () -> Unit,
    onEdit: () -> Unit,
    onSkip: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val slotLabel = stringResource(plan.slot.labelRes())
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = slotLabel,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_log_now),
                icon = { Icon(imageVector = Icons.Filled.Check, contentDescription = null) },
                onClick = onLogNow
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_log_with_photo_edit),
                icon = { Icon(painter = painterResource(R.drawable.ic_camera), contentDescription = null) },
                onClick = onLogWithPhoto
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_edit),
                icon = { Icon(imageVector = Icons.Filled.Edit, contentDescription = null) },
                onClick = onEdit
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_skip),
                icon = { Icon(imageVector = Icons.Filled.Close, contentDescription = null) },
                onClick = onSkip
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_delete),
                icon = { Icon(imageVector = Icons.Filled.Delete, contentDescription = null) },
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun PlannedActionSheetRow(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
