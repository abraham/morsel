package fyi.morsel.benchmark

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.room.withTransaction
import fyi.morsel.AppContainer
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.StorageStatus
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.data.goals.PlateBalanceGoalSpec
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.flow.first

/**
 * Three years of meals up to yesterday, a week of plans, a pinned goal, and photos on recent dinners. The
 * random seed is fixed, so every run and every build gets the same log.
 */
internal class SyntheticLog(private val container: AppContainer, filesDir: File) {
    private val marker = File(filesDir, "benchmark_log_seeded")
    private val random = Random(seed = 42)
    private val zoneId = ZoneId.systemDefault()

    suspend fun seedOnce() {
        container.storage.status.first { it == StorageStatus.Ready }
        if (marker.exists()) return
        check(!container.entryRepository.hasAnyEntries()) { "A previous run was interrupted; clear the app's data" }

        val today = LocalDate.now(zoneId)
        (DAYS downTo 1).chunked(DAYS_PER_TRANSACTION).forEach { daysAgo ->
            val photos = daysAgo.filter { it <= DAYS_WITH_PHOTOS }
                .associateWith { container.photoStore.importJpeg(syntheticPhoto(it)) }
            container.database.withTransaction {
                daysAgo.forEach { logDay(today.minusDays(it.toLong()), photos[it]) }
            }
        }
        container.plannedEntryRepository.createPlannedEntries(
            dates = (0L until PLANNED_DAYS).map(today::plusDays),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Salmon, brown rice, and broccoli"))
        )
        container.goalRepository.createGoal(
            GoalInput(
                title = "Balanced meals",
                category = GoalCategory.PLATE_BALANCE,
                operator = GoalOperator.AT_LEAST,
                targetCount = 5,
                keyword = PlateBalanceGoalSpec(PlateBalanceGoalRuleType.BALANCED_MEALS).encode(),
                startDate = today.minusWeeks(GOAL_WEEKS),
                pinnedToHome = true
            )
        )
        marker.createNewFile()
    }

    private suspend fun logDay(date: LocalDate, dinnerPhoto: String?) {
        for (slot in EntrySlot.entries) {
            val isSnack = slot == EntrySlot.MORNING_SNACK || slot == EntrySlot.AFTERNOON_SNACK
            if (isSnack && random.nextFloat() > SNACK_SHARE) continue
            val food = when {
                isSnack -> SNACKS.pick()
                slot == EntrySlot.BREAKFAST -> "${BREAKFASTS.pick()} with ${FRUITS.pick()}"
                else -> "${PROTEINS.pick()}, ${GRAINS.pick()}, and ${VEGETABLES.pick()}"
            }
            val items = buildList {
                add(
                    NewItemInput(
                        description = food,
                        photoFileNames = listOfNotNull(dinnerPhoto.takeIf { slot == EntrySlot.DINNER })
                    )
                )
                if (random.nextFloat() < DRINK_SHARE) {
                    add(NewItemInput(type = ItemType.DRINK, description = DRINKS.pick()))
                }
            }
            container.entryRepository.createEntry(
                slot = slot,
                consumedAt = date.atTime(slot.defaultTime).atZone(zoneId).toInstant(),
                items = items,
                zoneId = zoneId
            )
        }
    }

    private fun List<String>.pick(): String = this[random.nextInt(size)]

    private fun syntheticPhoto(index: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(PHOTO_WIDTH, PHOTO_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (index * 37f) % 360f
        val paint = Paint()
        paint.shader = LinearGradient(
            0f,
            0f,
            PHOTO_WIDTH.toFloat(),
            PHOTO_HEIGHT.toFloat(),
            Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.9f)),
            Color.HSVToColor(floatArrayOf((hue + 80f) % 360f, 0.7f, 0.4f)),
            Shader.TileMode.CLAMP
        )
        canvas.drawPaint(paint)
        paint.shader = null
        // Plain gradients compress and decode far faster than real photos.
        repeat(PHOTO_SHAPES) {
            paint.color = Color.HSVToColor(160, floatArrayOf(random.nextFloat() * 360f, 0.6f, 0.8f))
            canvas.drawCircle(
                random.nextFloat() * PHOTO_WIDTH,
                random.nextFloat() * PHOTO_HEIGHT,
                random.nextFloat() * 60f,
                paint
            )
        }
        val jpeg = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, jpeg)
        bitmap.recycle()
        return jpeg.toByteArray()
    }

    private companion object {
        const val DAYS = 3 * 365
        const val DAYS_PER_TRANSACTION = 30
        const val DAYS_WITH_PHOTOS = 60
        const val PLANNED_DAYS = 7L
        const val GOAL_WEEKS = 12L
        const val SNACK_SHARE = 0.4f
        const val DRINK_SHARE = 0.5f
        const val PHOTO_WIDTH = 2048
        const val PHOTO_HEIGHT = 1536
        const val PHOTO_SHAPES = 1_500

        val BREAKFASTS = listOf("Oatmeal", "Greek yogurt", "Whole wheat toast", "Granola", "Scrambled eggs", "Pancakes")
        val FRUITS = listOf("blueberries", "banana", "strawberries", "apple slices", "mango", "raspberries")
        val PROTEINS = listOf(
            "Grilled salmon", "Roast chicken", "Tofu", "Lentil stew", "Turkey", "Black beans", "Shrimp", "Steak",
            "Baked cod", "Chickpea curry"
        )
        val GRAINS = listOf(
            "brown rice",
            "quinoa",
            "white rice",
            "whole wheat pasta",
            "couscous",
            "sourdough bread",
            "farro",
            "noodles"
        )
        val VEGETABLES = listOf(
            "broccoli", "spinach salad", "roasted carrots", "green beans", "kale", "bell peppers", "zucchini",
            "asparagus", "cauliflower", "grandma's garden mix"
        )
        val SNACKS =
            listOf("Almonds", "Apple", "Hummus and carrots", "Dark chocolate", "Popcorn", "Cheese and crackers")
        val DRINKS = listOf("Water", "Black coffee", "Green tea", "Orange juice", "Sparkling water", "Cola")
    }
}
