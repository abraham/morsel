package fyi.morsel.data.db

import androidx.room.Embedded
import androidx.room.Relation

data class EntryWithItemsAndPhotos(
    @Embedded
    val entry: EntryEntity,
    @Relation(
        entity = ItemEntity::class,
        parentColumn = "id",
        entityColumn = "entry_id"
    )
    val items: List<ItemWithPhotos>
)
