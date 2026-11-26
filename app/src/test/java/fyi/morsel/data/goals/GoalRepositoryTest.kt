package fyi.morsel.data.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.MutableClock
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalRepositoryTest {
    private val today = LocalDate.of(2026, 11, 22)
    private val clock = MutableClock(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC)

    @Test
    fun createUpdatePinCapPauseAndDeleteRestore_enforcesAllInvariants() = runTest {
        val repo = GoalRepository(FakeGoalDao(), RecordingTransactionRunner(), clock)

        val g1 = repo.createGoal(
            GoalInput(
                title = "Eat out at most twice per week",
                motivationNote = "Cook more at home",
                category = GoalCategory.PREPARATION,
                operator = GoalOperator.AT_MOST,
                targetCount = 2,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.WEEKLY,
                preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
                startDate = today,
                pinnedToHome = true
            )
        )
        val g2 = repo.createGoal(
            GoalInput(
                title = "Breakfast 5 days/week",
                category = GoalCategory.MEAL_SLOT_CONSISTENCY,
                operator = GoalOperator.AT_LEAST,
                targetCount = 5,
                targetUnit = GoalTargetUnit.DAYS,
                period = GoalPeriod.WEEKLY,
                slot = EntrySlot.BREAKFAST,
                startDate = today,
                pinnedToHome = true
            )
        )
        val g3 = repo.createGoal(
            GoalInput(
                title = "Finish eating by 9 PM",
                category = GoalCategory.EATING_WINDOW,
                operator = GoalOperator.AT_LEAST,
                targetCount = 5,
                targetUnit = GoalTargetUnit.DAYS,
                period = GoalPeriod.WEEKLY,
                cutoffMinute = 21 * 60,
                startDate = today,
                pinnedToHome = true
            )
        )
        val g4 = repo.createGoal(
            GoalInput(
                title = "Log with photos",
                category = GoalCategory.LOGGING_HABIT,
                operator = GoalOperator.AT_LEAST,
                targetCount = 1,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.DAILY,
                requireFlag = true,
                startDate = today,
                pinnedToHome = true // Should be clamped to false because 3 are already pinned.
            )
        )

        assertEquals(3, repo.countPinnedActiveGoals())
        assertFalse(repo.getGoal(g4)!!.pinnedToHome)
        assertEquals(PinGoalResult.LimitReached, repo.setPinned(g4, true))

        // Pausing g1 frees up a pin slot automatically.
        assertTrue(repo.setStatus(g1, GoalStatus.PAUSED))
        assertFalse(repo.getGoal(g1)!!.pinnedToHome)
        assertEquals(2, repo.countPinnedActiveGoals())
        assertEquals(PinGoalResult.Updated, repo.setPinned(g4, true))
        assertTrue(repo.getGoal(g4)!!.pinnedToHome)

        // Delete & restore preserves goal fields.
        val deleted = repo.deleteGoal(g2)
        assertNotNull(deleted)
        assertEquals(3, repo.observeAllGoals().first().size)
        repo.restoreGoal(deleted!!)
        assertEquals(4, repo.observeAllGoals().first().size)
        assertEquals(3, repo.observeActiveGoalCount().first())
    }

    @Test
    fun legacyOriginCategoryRow_deserializesIntoPreparationGoal() = runTest {
        val dao = FakeGoalDao()
        val now = Instant.parse("2026-11-22T12:00:00Z")
        val repo = GoalRepository(dao, RecordingTransactionRunner(), MutableClock(now, ZoneOffset.UTC))

        val legacyId = dao.insertGoal(
            fyi.morsel.data.db.GoalEntity(
                uuid = "00000000-0000-4000-b000-000000000099",
                title = "Eat out at most twice per week",
                category = "ORIGIN",
                operator = GoalOperator.AT_MOST.name,
                targetCount = 2,
                targetUnit = GoalTargetUnit.ENTRIES.name,
                period = GoalPeriod.WEEKLY.name,
                originsCsv = "DINING_OUT,TAKEOUT",
                startDate = "2026-11-22",
                createdAt = now.toEpochMilli(),
                updatedAt = now.toEpochMilli()
            )
        )

        val loaded = repo.getGoal(legacyId)!!
        assertEquals(GoalCategory.PREPARATION, loaded.category)
        assertEquals(setOf(Preparation.DINING_OUT, Preparation.TAKEOUT), loaded.preparations)
    }
}
