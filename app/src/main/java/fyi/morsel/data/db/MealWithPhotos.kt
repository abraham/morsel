package fyi.morsel.data.db

import androidx.room.Embedded
import androidx.room.Relation

data class MealWithPhotos(
    @Embedded
    val meal: MealEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "meal_id"
    )
    val photos: List<MealPhotoEntity>
)
