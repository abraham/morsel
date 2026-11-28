package fyi.morsel.data.balance

import fyi.morsel.data.autocomplete.FoodCatalogParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodCatalogPlateIntegrityTest {
    private fun catalogFile(): File {
        val candidates = listOf(
            File("src/main/assets/food_catalog_v1.tsv"),
            File("app/src/main/assets/food_catalog_v1.tsv"),
            File("apps/android/app/src/main/assets/food_catalog_v1.tsv")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate food_catalog_v1.tsv from ${File(".").absolutePath}")
    }

    @Test
    fun bundledCatalog_coversAllPlateCategoriesAndHonorsHarvardInvariants() {
        val items = catalogFile().inputStream().use { FoodCatalogParser.parse(it) }
        val byId = items.associateBy { it.id }

        val categoriesSeen = items.flatMapTo(HashSet()) { it.plateCategories }
        assertEquals(
            "Bundled catalog should cover every PlateCategory",
            PlateCategory.entries.toSet(),
            categoriesSeen
        )

        // White potato staples never receive VEGETABLES credit.
        for (id in listOf(
            "baked_potato",
            "french_fries",
            "mashed_potatoes",
            "hash_browns",
            "tater_tots",
            "potato_chips",
            "potato_salad"
        )) {
            val item = byId[id]
            assertNotNull("Expected catalog item '$id'", item)
            assertTrue("$id must be POTATOES", PlateCategory.POTATOES in item!!.plateCategories)
            assertFalse("$id must not count as VEGETABLES", PlateCategory.VEGETABLES in item.plateCategories)
        }

        // Sweet potato counts as VEGETABLES, while sweet potato fries count as POTATOES.
        assertEquals(listOf(PlateCategory.VEGETABLES), byId.getValue("sweet_potato").plateCategories)
        assertEquals(listOf(PlateCategory.POTATOES), byId.getValue("sweet_potato_fries").plateCategories)

        // Whole grains vs refined grains.
        for (id in listOf(
            "brown_rice",
            "quinoa",
            "oatmeal",
            "granola",
            "whole_wheat_bread",
            "whole_wheat_pasta",
            "popcorn"
        )) {
            val item = byId.getValue(id)
            assertTrue("$id must include WHOLE_GRAINS", PlateCategory.WHOLE_GRAINS in item.plateCategories)
            assertFalse("$id must not count as VEGETABLES", PlateCategory.VEGETABLES in item.plateCategories)
        }
        for (id in listOf("white_bread", "bagel", "croissant")) {
            val item = byId.getValue(id)
            assertTrue("$id must include REFINED_GRAINS", PlateCategory.REFINED_GRAINS in item.plateCategories)
            assertFalse("$id must not count as WHOLE_GRAINS", PlateCategory.WHOLE_GRAINS in item.plateCategories)
        }

        // Red/processed meats never credit HEALTHY_PROTEIN.
        for (id in listOf("bacon", "steak", "turkey_bacon", "chicken_sausage", "hot_dog")) {
            val item = byId.getValue(id)
            assertEquals(listOf(PlateCategory.RED_OR_PROCESSED_MEAT), item.plateCategories)
        }

        // Healthy proteins and dual-category foods.
        for (id in listOf("salmon", "tuna", "chicken_breast", "tofu", "black_beans")) {
            val item = byId.getValue(id)
            assertEquals(listOf(PlateCategory.HEALTHY_PROTEIN), item.plateCategories)
        }
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_OILS),
            byId.getValue("almonds").plateCategories
        )
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.DAIRY),
            byId.getValue("greek_yogurt").plateCategories
        )
        assertEquals(
            listOf(PlateCategory.VEGETABLES, PlateCategory.HEALTHY_OILS),
            byId.getValue("avocado").plateCategories
        )

        // Drinks: water/coffee/tea vs juice vs sugary drinks.
        for (id in listOf("water", "sparkling_water", "black_coffee", "green_tea")) {
            assertEquals(
                "$id must be HEALTHY_DRINK",
                listOf(PlateCategory.HEALTHY_DRINK),
                byId.getValue(id).plateCategories
            )
        }
        for (id in listOf("orange_juice", "apple_juice")) {
            assertEquals(
                "$id must be FRUIT_JUICE",
                listOf(PlateCategory.FRUIT_JUICE),
                byId.getValue(id).plateCategories
            )
        }
        for (id in listOf("soda", "cola", "sweet_tea")) {
            assertEquals(
                "$id must be SUGARY_DRINK",
                listOf(PlateCategory.SUGARY_DRINK),
                byId.getValue(id).plateCategories
            )
        }

        // Non-food household items and neutral spices remain empty.
        for (id in listOf("aluminum_foil", "napkins", "paper_towels", "salt", "baking_powder")) {
            assertTrue("$id must have empty plateCategories", byId.getValue(id).plateCategories.isEmpty())
        }
    }
}
