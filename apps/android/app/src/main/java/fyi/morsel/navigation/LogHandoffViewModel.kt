package fyi.morsel.navigation

import androidx.lifecycle.ViewModel
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.LogEntry
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.Preparation
import fyi.morsel.data.goals.Goal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface PendingPlanHandoff {
    data class BatchCreated(val batchId: String, val count: Int) : PendingPlanHandoff
    data class LoggedPlannedEntry(val plannedEntryId: Long) : PendingPlanHandoff
    data class DeletedPlannedEntry(val entry: PlannedEntry) : PendingPlanHandoff
    data class WeekPlanReplaced(
        val batchId: String,
        val savedCount: Int,
        val targetWeekStart: java.time.LocalDate,
        val previousPlans: List<PlannedEntry>
    ) : PendingPlanHandoff
}

internal data class PendingMealPrefill(
    val description: String,
    val defaultSlot: EntrySlot? = null,
    val defaultPreparation: Preparation? = null
)

/**
 * Holds editor/planner/capture -> log undo handoffs and meal prefills in memory across
 * configuration changes without serializing plaintext entry content into Android IPC Bundles.
 */
internal class LogHandoffViewModel : ViewModel() {
    private val _pendingDeletedEntry = MutableStateFlow<LogEntry?>(null)
    val pendingDeletedEntry: StateFlow<LogEntry?> = _pendingDeletedEntry.asStateFlow()

    private val _pendingPlanHandoff = MutableStateFlow<PendingPlanHandoff?>(null)
    val pendingPlanHandoff: StateFlow<PendingPlanHandoff?> = _pendingPlanHandoff.asStateFlow()

    private val _pendingDeletedGoal = MutableStateFlow<Goal?>(null)
    val pendingDeletedGoal: StateFlow<Goal?> = _pendingDeletedGoal.asStateFlow()

    private var pendingMealPrefill: PendingMealPrefill? = null

    fun setPendingDelete(entry: LogEntry) {
        _pendingDeletedEntry.value = entry
    }

    fun consumeDelete(): LogEntry? = _pendingDeletedEntry.value.also { _pendingDeletedEntry.value = null }

    fun setPendingPlan(handoff: PendingPlanHandoff) {
        _pendingPlanHandoff.value = handoff
    }

    fun consumePlan(): PendingPlanHandoff? = _pendingPlanHandoff.value.also { _pendingPlanHandoff.value = null }

    fun setPendingDeletedGoal(goal: Goal) {
        _pendingDeletedGoal.value = goal
    }

    fun consumeDeletedGoal(): Goal? = _pendingDeletedGoal.value.also { _pendingDeletedGoal.value = null }

    fun setPendingMealPrefill(prefill: PendingMealPrefill) {
        pendingMealPrefill = prefill
    }

    fun consumeMealPrefill(): PendingMealPrefill? = pendingMealPrefill.also { pendingMealPrefill = null }
}
