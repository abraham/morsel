package fyi.morsel.data

import java.time.Instant

data class Meal(
    val id: Long,
    val description: String,
    val eatenAt: Instant,
    val createdAt: Instant,
    val updatedAt: Instant,
    val photos: List<MealPhoto>
)

data class MealPhoto(val id: Long, val mealId: Long, val fileName: String, val position: Int, val createdAt: Instant)

data class UpdateMealResult(val removedPhotoFileNames: List<String>)
