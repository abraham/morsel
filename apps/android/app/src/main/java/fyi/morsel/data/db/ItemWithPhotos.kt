package fyi.morsel.data.db

import androidx.room.Embedded
import androidx.room.Relation

data class ItemWithPhotos(
    @Embedded
    val item: ItemEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "item_id"
    )
    val photos: List<ItemPhotoEntity>
)
