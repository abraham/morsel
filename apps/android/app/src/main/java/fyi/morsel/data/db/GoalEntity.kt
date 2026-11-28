package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import fyi.morsel.data.goals.GoalStatus

/**
 * Persisted SMART goal stored inside SQLCipher-encrypted `morsel.db`.
 */
@Entity(
    tableName = "goals",
    indices = [
        Index(value = ["uuid"], name = "idx_goals_uuid", unique = true),
        Index(value = ["status", "pinned_to_home", "updated_at"], name = "idx_goals_status_pinned")
    ]
)
data class GoalEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "motivation_note")
    val motivationNote: String? = null,
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "operator")
    val operator: String,
    @ColumnInfo(name = "target_count")
    val targetCount: Int,
    @ColumnInfo(name = "target_unit")
    val targetUnit: String,
    @ColumnInfo(name = "period")
    val period: String,
    @ColumnInfo(name = "origins_csv")
    val originsCsv: String? = null,
    @ColumnInfo(name = "slot_id")
    val slotId: String? = null,
    @ColumnInfo(name = "max_drift_minutes")
    val maxDriftMinutes: Int? = null,
    @ColumnInfo(name = "cutoff_minute")
    val cutoffMinute: Int? = null,
    @ColumnInfo(name = "max_window_minutes")
    val maxWindowMinutes: Int? = null,
    @ColumnInfo(name = "keyword")
    val keyword: String? = null,
    @ColumnInfo(name = "item_type_filter")
    val itemTypeFilter: String? = null,
    @ColumnInfo(name = "require_flag", defaultValue = "0")
    val requireFlag: Boolean = false,
    @ColumnInfo(name = "start_date")
    val startDate: String,
    @ColumnInfo(name = "end_date")
    val endDate: String? = null,
    @ColumnInfo(name = "status", defaultValue = "'ACTIVE'")
    val status: String = GoalStatus.ACTIVE.name,
    @ColumnInfo(name = "pinned_to_home", defaultValue = "0")
    val pinnedToHome: Boolean = false,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
