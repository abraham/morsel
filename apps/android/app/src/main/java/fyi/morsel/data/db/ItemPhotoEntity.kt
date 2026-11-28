package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "item_photos",
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["item_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["uuid"], name = "idx_item_photos_uuid", unique = true),
        Index(value = ["item_id"], name = "idx_item_photos_item_id"),
        Index(value = ["file_name"], unique = true),
        Index(value = ["item_id", "position"], unique = true)
    ]
)
data class ItemPhotoEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "uuid")
    val uuid: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "item_id")
    val itemId: Long,
    @ColumnInfo(name = "file_name")
    val fileName: String?,
    @ColumnInfo(name = "blob_id")
    val blobId: String? = null,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "created_at")
    val createdAt: Long
)
