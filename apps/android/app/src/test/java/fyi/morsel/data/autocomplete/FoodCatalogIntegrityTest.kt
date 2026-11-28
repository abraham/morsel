package fyi.morsel.data.autocomplete

import fyi.morsel.data.ItemType
import fyi.morsel.data.parser.TextNormalizer
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodCatalogIntegrityTest {
    private val idPattern = Regex("^[a-z0-9]+(?:_[a-z0-9]+)*$")
    private val nutritionPattern = Regex("(?i)\\b(?:kcal|calories?|\\d+\\s*g\\b|macros?)\\b")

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
    fun bundledCatalogAsset_meetsSchemaSizeBudgetCoverageAndZeroNutritionInvariants() {
        val file = catalogFile()
        val rawBytes = file.readBytes()
        assertTrue(
            "Catalog raw size ${rawBytes.size} exceeds 300 KB budget",
            rawBytes.size <= 300 * 1024
        )

        val gzipped = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { gz -> gz.write(rawBytes) }
            out.toByteArray()
        }
        assertTrue(
            "Catalog compressed size ${gzipped.size} exceeds 120 KB budget",
            gzipped.size <= 120 * 1024
        )

        val items = file.inputStream().use { FoodCatalogParser.parse(it) }
        assertTrue("Expected >= 1,500 curated items, found ${items.size}", items.size >= 1_500)

        val seenIds = HashSet<String>()
        val seenNormalizedByType = HashSet<Pair<ItemType, String>>()
        val seenDedupKeysByType = HashSet<Pair<ItemType, String>>()
        val typesSeen = HashSet<ItemType>()
        val categoriesSeen = HashSet<ShoppingCategory>()

        for (item in items) {
            assertTrue("ID '${item.id}' must be lowercase ASCII snake_case", idPattern.matches(item.id))
            assertTrue("Duplicate catalog ID '${item.id}'", seenIds.add(item.id))

            assertTrue("Name must be non-blank for ${item.id}", item.name.isNotBlank())
            assertEquals("Name must be trimmed for ${item.id}", item.name.trim(), item.name)
            assertTrue("Name exceeds 80 chars for ${item.id}: ${item.name}", item.name.length <= 80)
            assertFalse(
                "Nutrition/calorie annotation found in ${item.id}: ${item.name}",
                nutritionPattern.containsMatchIn(item.name)
            )
            assertTrue("popularityTier must be 1..3 for ${item.id}", item.popularityTier in 1..3)

            val norm = TextNormalizer.normalize(item.name)
            assertTrue(
                "Duplicate normalized name ($norm) for ${item.type} (${item.id})",
                seenNormalizedByType.add(item.type to norm)
            )
            val dedupKey = TextNormalizer.dedupKey(item.name)
            assertTrue(
                "Duplicate plural-folded key ($dedupKey) for ${item.type} (${item.id}: ${item.name})",
                seenDedupKeysByType.add(item.type to dedupKey)
            )

            typesSeen += item.type
            categoriesSeen += item.shoppingCategory
        }

        assertEquals(ItemType.entries.toSet(), typesSeen)
        assertEquals(ShoppingCategory.entries.toSet(), categoriesSeen)
    }

    @Test
    fun bundledAssetSource_cachesSingleLoadAndDegradesSafelyOnErrors() = runTest {
        val file = catalogFile()
        val openCount = AtomicInteger(0)
        val source = BundledAssetFoodCatalogSource(
            openAsset = {
                openCount.incrementAndGet()
                file.inputStream()
            }
        )

        val first = source.loadCatalog()
        val second = source.loadCatalog()
        assertEquals(1, openCount.get())
        assertEquals(first.size, second.size)

        val failingSource = object : FoodCatalogSource {
            override suspend fun loadCatalog(): List<FoodCatalogItem> = throw IOException("corrupt asset")
        }
        assertTrue(failingSource.loadCatalogOrEmpty().isEmpty())
    }

    @Test
    fun loadCatalogOrEmpty_rethrowsCancellationException() {
        val cancellingSource = object : FoodCatalogSource {
            override suspend fun loadCatalog(): List<FoodCatalogItem> = throw CancellationException("cancelled")
        }
        assertThrows(CancellationException::class.java) {
            runTest {
                cancellingSource.loadCatalogOrEmpty()
            }
        }
    }
}
