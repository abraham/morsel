package fyi.morsel.data.autocomplete

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin parser for Morsel's version-controlled `food_catalog_v1.tsv` asset.
 */
object FoodCatalogParser {
    private const val EXPECTED_COLUMNS = 9
    private const val EXPECTED_HEADER =
        "id\tname\ttype\taliases\tshopping_category\ttypical_slots\tis_ingredient\tpopularity_tier\tplate_categories"

    fun parse(inputStream: InputStream): List<FoodCatalogItem> =
        BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8)).use { reader ->
            val header = reader.readLine()?.trim()
            require(header == EXPECTED_HEADER) {
                "Unexpected food catalog TSV header: $header"
            }
            buildList {
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    add(parseLine(line))
                }
            }
        }

    internal fun parseLine(line: String): FoodCatalogItem {
        val parts = line.split('\t')
        require(parts.size == EXPECTED_COLUMNS) {
            "Expected $EXPECTED_COLUMNS TSV columns but found ${parts.size} in: $line"
        }
        val id = parts[0].trim()
        val name = parts[1].trim()
        val type = ItemType.valueOf(parts[2].trim())
        val aliases = parts[3]
            .split('|')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val shoppingCategory = ShoppingCategory.valueOf(parts[4].trim())
        val typicalSlots = parts[5]
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapTo(LinkedHashSet()) { EntrySlot.valueOf(it) }
        val isIngredient = when (parts[6].trim()) {
            "true" -> true
            "false" -> false
            else -> error("Invalid is_ingredient boolean '${parts[6]}' for $id")
        }
        val popularityTier = parts[7].trim().toInt()
        require(popularityTier in 1..3) {
            "popularity_tier must be 1..3 for $id, got $popularityTier"
        }
        val plateCategories = parts[8]
            .split('|')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { PlateCategory.valueOf(it) }
            .distinct()
        return FoodCatalogItem(
            id = id,
            name = name,
            type = type,
            aliases = aliases,
            shoppingCategory = shoppingCategory,
            typicalSlots = typicalSlots,
            isIngredient = isIngredient,
            popularityTier = popularityTier,
            plateCategories = plateCategories
        )
    }
}
