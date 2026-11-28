package fyi.morsel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface GoalDao {
    @Query("SELECT * FROM goals ORDER BY pinned_to_home DESC, updated_at DESC, id DESC")
    fun observeAllGoals(): Flow<List<GoalEntity>>

    @Query("SELECT * FROM goals ORDER BY pinned_to_home DESC, updated_at DESC, id DESC")
    suspend fun getAllGoals(): List<GoalEntity>

    @Query("SELECT * FROM goals WHERE status = 'ACTIVE' ORDER BY pinned_to_home DESC, updated_at DESC, id DESC")
    fun observeActiveGoals(): Flow<List<GoalEntity>>

    @Query("SELECT * FROM goals WHERE status = 'ACTIVE' AND pinned_to_home = 1 ORDER BY updated_at DESC, id DESC")
    fun observePinnedActiveGoals(): Flow<List<GoalEntity>>

    @Query("SELECT COUNT(*) FROM goals WHERE status = 'ACTIVE'")
    fun observeActiveGoalCount(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM goals)")
    suspend fun hasAnyGoals(): Boolean

    @Query("SELECT * FROM goals WHERE id = :goalId")
    suspend fun getGoal(goalId: Long): GoalEntity?

    @Query("SELECT * FROM goals WHERE uuid = :uuid LIMIT 1")
    suspend fun getGoalByUuid(uuid: String): GoalEntity?

    @Query("SELECT COUNT(*) FROM goals WHERE status = 'ACTIVE' AND pinned_to_home = 1")
    suspend fun countPinnedActiveGoals(): Int

    @Insert
    suspend fun insertGoal(goal: GoalEntity): Long

    @Update
    suspend fun updateGoal(goal: GoalEntity): Int

    @Query(
        "UPDATE goals SET status = :status, pinned_to_home = :pinnedToHome, updated_at = :updatedAt WHERE id = :goalId"
    )
    suspend fun updateStatus(goalId: Long, status: String, pinnedToHome: Boolean, updatedAt: Long): Int

    @Query("UPDATE goals SET pinned_to_home = :pinnedToHome, updated_at = :updatedAt WHERE id = :goalId")
    suspend fun updatePinned(goalId: Long, pinnedToHome: Boolean, updatedAt: Long): Int

    @Query("DELETE FROM goals WHERE id = :goalId")
    suspend fun deleteGoalById(goalId: Long): Int

    @Query("DELETE FROM goals WHERE uuid = :uuid")
    suspend fun deleteGoalByUuid(uuid: String): Int

    @Query("DELETE FROM goals")
    suspend fun deleteAllGoals()
}
