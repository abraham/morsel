package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Local non-PII action signal row stored inside the SQLCipher-encrypted database.
 * Intentionally excludes free-text fields, photo filenames, and coordinates.
 */
@Entity(
    tableName = "signal_events",
    indices = [
        Index(value = ["occurred_at"], name = "idx_signal_events_occurred_at"),
        Index(value = ["event_type", "occurred_at"], name = "idx_signal_events_type_occurred_at")
    ]
)
data class SignalEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "event_type")
    val eventType: String,
    @ColumnInfo(name = "occurred_at")
    val occurredAt: Long,
    @ColumnInfo(name = "utc_offset_minutes")
    val utcOffsetMinutes: Int,
    @ColumnInfo(name = "item_type")
    val itemType: String? = null,
    @ColumnInfo(name = "entry_source")
    val entrySource: String? = null,
    @ColumnInfo(name = "slot_id")
    val slotId: String? = null,
    @ColumnInfo(name = "duration_ms")
    val durationMs: Long? = null,
    @ColumnInfo(name = "count_value")
    val countValue: Int? = null,
    @ColumnInfo(name = "bool_flag")
    val boolFlag: Boolean? = null
)
