package fyi.morsel.data.goals

import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.GoalEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeGoalDao : GoalDao {
    private var nextId = 1L
    internal val rows = LinkedHashMap<Long, GoalEntity>()
    private val version = MutableStateFlow(0)

    override fun observeAllGoals(): Flow<List<GoalEntity>> = version.map { snapshotAll() }

    override suspend fun getAllGoals(): List<GoalEntity> = snapshotAll()

    override fun observeActiveGoals(): Flow<List<GoalEntity>> = version.map {
        snapshotAll().filter { it.status == GoalStatus.ACTIVE.name }
    }

    override fun observePinnedActiveGoals(): Flow<List<GoalEntity>> = version.map {
        snapshotAll().filter { it.status == GoalStatus.ACTIVE.name && it.pinnedToHome }
    }

    override fun observeActiveGoalCount(): Flow<Int> = version.map {
        rows.values.count { it.status == GoalStatus.ACTIVE.name }
    }

    override suspend fun hasAnyGoals(): Boolean = rows.isNotEmpty()

    override suspend fun getGoal(goalId: Long): GoalEntity? = rows[goalId]

    override suspend fun getGoalByUuid(uuid: String): GoalEntity? = rows.values.firstOrNull { it.uuid == uuid }

    override suspend fun countPinnedActiveGoals(): Int =
        rows.values.count { it.status == GoalStatus.ACTIVE.name && it.pinnedToHome }

    override suspend fun insertGoal(goal: GoalEntity): Long {
        val assignedId = if (goal.id > 0L) goal.id else nextId++
        if (assignedId >= nextId) nextId = assignedId + 1
        check(rows.values.none { it.uuid == goal.uuid }) { "UNIQUE constraint failed: goals.uuid" }
        rows[assignedId] = goal.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override suspend fun updateGoal(goal: GoalEntity): Int {
        if (!rows.containsKey(goal.id)) return 0
        rows[goal.id] = goal
        notifyChanged()
        return 1
    }

    override suspend fun updateStatus(goalId: Long, status: String, pinnedToHome: Boolean, updatedAt: Long): Int {
        val existing = rows[goalId] ?: return 0
        rows[goalId] = existing.copy(status = status, pinnedToHome = pinnedToHome, updatedAt = updatedAt)
        notifyChanged()
        return 1
    }

    override suspend fun updatePinned(goalId: Long, pinnedToHome: Boolean, updatedAt: Long): Int {
        val existing = rows[goalId] ?: return 0
        rows[goalId] = existing.copy(pinnedToHome = pinnedToHome, updatedAt = updatedAt)
        notifyChanged()
        return 1
    }

    override suspend fun deleteGoalById(goalId: Long): Int {
        val removed = rows.remove(goalId) ?: return 0
        notifyChanged()
        return 1
    }

    override suspend fun deleteGoalByUuid(uuid: String): Int {
        val existing = rows.values.firstOrNull { it.uuid == uuid } ?: return 0
        rows.remove(existing.id)
        notifyChanged()
        return 1
    }

    override suspend fun deleteAllGoals() {
        rows.clear()
        notifyChanged()
    }

    private fun snapshotAll(): List<GoalEntity> = rows.values.sortedWith(
        compareByDescending<GoalEntity> { it.pinnedToHome }
            .thenByDescending { it.updatedAt }
            .thenByDescending { it.id }
    )

    private fun notifyChanged() {
        version.value += 1
    }
}
