package fyi.morsel.data.balance

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.PlannedEntry
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pure-Kotlin deterministic calculator for per-slot meal completeness and slot-capped daily
 * Healthy Eating Plate balance (target: ~50% Vegetables & Fruits, ~25% Whole Grains,
 * ~25% Healthy Protein).
 */
object MealBalanceCalculator {
    const val MAX_CORE_CATEGORY_UNITS_PER_SLOT = 2
    const val MAX_VEG_FRUIT_UNITS_PER_SLOT = 3

    const val TARGET_VEG_AND_FRUIT_SHARE = 0.50f
    const val TARGET_WHOLE_GRAIN_SHARE = 0.25f
    const val TARGET_PROTEIN_SHARE = 0.25f

    const val MIN_BALANCED_VEG_AND_FRUIT_SHARE = 0.35f
    const val MAX_BALANCED_VEG_AND_FRUIT_SHARE = 0.65f
    const val MIN_BALANCED_QUARTER_SHARE = 0.15f
    const val MAX_BALANCED_QUARTER_SHARE = 0.38f

    private val MAIN_MEAL_SLOTS = setOf(EntrySlot.BREAKFAST, EntrySlot.LUNCH, EntrySlot.DINNER)
    private val SNACK_SLOTS = setOf(EntrySlot.MORNING_SNACK, EntrySlot.AFTERNOON_SNACK)
    private val ALL_SECTIONS = PlateSection.entries.toSet()

    fun evaluateEntry(
        entry: LogEntry,
        parser: MealBalanceParser,
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ): SlotBalanceSummary {
        val parsedItems = entry.items
            .sortedBy { it.position }
            .map { item ->
                parser.parseItem(
                    description = item.description,
                    itemType = item.type,
                    itemId = item.id,
                    overrides = overrides
                )
            }
        return evaluateSlot(slot = entry.slot, parsedItems = parsedItems)
    }

    fun evaluatePlannedEntry(
        plan: PlannedEntry,
        parser: MealBalanceParser,
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ): SlotBalanceSummary {
        val parsedItems = plan.items
            .sortedBy { it.position }
            .map { item ->
                parser.parseItem(
                    description = item.description,
                    itemType = item.type,
                    itemId = item.id,
                    overrides = overrides
                )
            }
        return evaluateSlot(slot = plan.slot, parsedItems = parsedItems)
    }

    fun evaluateSlot(slot: EntrySlot?, parsedItems: List<ParsedItemBalance>): SlotBalanceSummary {
        val allSpans = parsedItems.flatMap { it.spans }
        val allCategories = allSpans.flatMapTo(LinkedHashSet()) { it.categories }
        val coveredSections = allCategories.mapNotNullTo(LinkedHashSet()) { it.plateSection }
        val missingSections = ALL_SECTIONS - coveredSections
        val coveredCategories = allCategories.filterTo(LinkedHashSet()) { !it.isModeration }
        val moderationCategories = allCategories.filterTo(LinkedHashSet()) { it.isModeration }

        val isSnack = slot in SNACK_SLOTS
        val isDrinksOnly = parsedItems.isNotEmpty() && parsedItems.all { it.itemType == ItemType.DRINK }

        val status = when {
            isSnack || isDrinksOnly -> SlotBalanceStatus.SNACK_OR_DRINK
            allSpans.isEmpty() -> SlotBalanceStatus.UNCLASSIFIED
            coveredSections.size == ALL_SECTIONS.size -> SlotBalanceStatus.BALANCED
            coveredSections.isNotEmpty() -> SlotBalanceStatus.PARTIAL
            else -> SlotBalanceStatus.NEEDS_CORE_FOOD
        }

        return SlotBalanceSummary(
            slot = slot,
            coveredSections = coveredSections,
            missingSections = if (isSnack || isDrinksOnly) emptySet() else missingSections,
            coveredCategories = coveredCategories,
            moderationCategories = moderationCategories,
            status = status,
            parsedItems = parsedItems
        )
    }

    fun evaluateDay(
        date: LocalDate,
        entries: List<LogEntry>,
        parser: MealBalanceParser,
        zoneId: ZoneId,
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ): DayBalanceSummary {
        val dayEntries = entries.filter { it.consumedAt.atZone(zoneId).toLocalDate() == date }
        return evaluateDayEntries(
            date = date,
            dayEntries = dayEntries,
            parser = parser,
            overrides = overrides
        )
    }

    /**
     * Evaluates pre-filtered entries belonging to [date]. Multiple entries tagged with the same
     * explicit [EntrySlot] merge into one slot bucket (chronological [EntrySlot] order); each
     * unslotted entry (`slot == null`) is evaluated as its own bucket.
     */
    fun evaluateDayEntries(
        date: LocalDate,
        dayEntries: List<LogEntry>,
        parser: MealBalanceParser,
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ): DayBalanceSummary {
        val sortedEntries = dayEntries.sortedWith(compareBy<LogEntry> { it.consumedAt }.thenBy { it.id })
        val slottedGroups = LinkedHashMap<EntrySlot, MutableList<ParsedItemBalance>>()
        val unslottedGroups = ArrayList<List<ParsedItemBalance>>()

        for (entry in sortedEntries) {
            val parsedItems = entry.items
                .sortedBy { it.position }
                .map { item ->
                    parser.parseItem(
                        description = item.description,
                        itemType = item.type,
                        itemId = item.id,
                        overrides = overrides
                    )
                }
            val slot = entry.slot
            if (slot != null) {
                slottedGroups.getOrPut(slot) { ArrayList() }.addAll(parsedItems)
            } else {
                unslottedGroups += parsedItems
            }
        }

        val slotSummaries = buildList {
            for (slot in EntrySlot.entries) {
                val items = slottedGroups[slot] ?: continue
                add(evaluateSlot(slot = slot, parsedItems = items))
            }
            for (items in unslottedGroups) {
                add(evaluateSlot(slot = null, parsedItems = items))
            }
        }

        return evaluateDaySlots(date = date, slotSummaries = slotSummaries)
    }

    /** Evaluates whole-day Healthy Eating Plate balance from pre-evaluated [slotSummaries]. */
    fun evaluateDaySlots(date: LocalDate, slotSummaries: List<SlotBalanceSummary>): DayBalanceSummary {
        var vegUnits = 0
        var fruitUnits = 0
        var wholeGrainUnits = 0
        var proteinUnits = 0
        var hasHealthyOils = false
        var healthyDrinkCount = 0
        var dairyCount = 0
        var fruitJuiceCount = 0
        var sugaryDrinkCount = 0
        var refinedGrainCount = 0
        var potatoCount = 0
        var redOrProcessedMeatCount = 0
        var alcoholCount = 0
        var sweetsCount = 0

        for (summary in slotSummaries) {
            val distinctCorePhrases = HashMap<PlateCategory, MutableSet<String>>()
            for (item in summary.parsedItems) {
                for (span in item.spans) {
                    for (category in span.categories) {
                        when (category) {
                            PlateCategory.VEGETABLES,
                            PlateCategory.FRUITS,
                            PlateCategory.WHOLE_GRAINS,
                            PlateCategory.HEALTHY_PROTEIN -> {
                                distinctCorePhrases.getOrPut(category) { HashSet() }.add(span.normalizedPhrase)
                            }

                            PlateCategory.HEALTHY_OILS -> hasHealthyOils = true

                            PlateCategory.HEALTHY_DRINK -> healthyDrinkCount += 1

                            PlateCategory.DAIRY -> dairyCount += 1

                            PlateCategory.FRUIT_JUICE -> fruitJuiceCount += 1

                            PlateCategory.SUGARY_DRINK -> sugaryDrinkCount += 1

                            PlateCategory.REFINED_GRAINS -> refinedGrainCount += 1

                            PlateCategory.POTATOES -> potatoCount += 1

                            PlateCategory.RED_OR_PROCESSED_MEAT -> redOrProcessedMeatCount += 1

                            PlateCategory.ALCOHOL -> alcoholCount += 1

                            PlateCategory.SWEETS_OR_TREATS -> sweetsCount += 1
                        }
                    }
                }
            }

            // Cap each core category at 2 units per slot and combined Veg+Fruit at 3 units per slot.
            var slotVeg = (distinctCorePhrases[PlateCategory.VEGETABLES]?.size ?: 0)
                .coerceAtMost(MAX_CORE_CATEGORY_UNITS_PER_SLOT)
            var slotFruit = (distinctCorePhrases[PlateCategory.FRUITS]?.size ?: 0)
                .coerceAtMost(MAX_CORE_CATEGORY_UNITS_PER_SLOT)
            if (slotVeg + slotFruit > MAX_VEG_FRUIT_UNITS_PER_SLOT) {
                // Both are 2 (sum 4 > 3): favor vegetables 2:1 to mirror Harvard's ~⅔ veg / ⅓ fruit split.
                slotVeg = MAX_CORE_CATEGORY_UNITS_PER_SLOT
                slotFruit = MAX_VEG_FRUIT_UNITS_PER_SLOT - slotVeg
            }
            val slotGrain = (distinctCorePhrases[PlateCategory.WHOLE_GRAINS]?.size ?: 0)
                .coerceAtMost(MAX_CORE_CATEGORY_UNITS_PER_SLOT)
            val slotProtein = (distinctCorePhrases[PlateCategory.HEALTHY_PROTEIN]?.size ?: 0)
                .coerceAtMost(MAX_CORE_CATEGORY_UNITS_PER_SLOT)

            vegUnits += slotVeg
            fruitUnits += slotFruit
            wholeGrainUnits += slotGrain
            proteinUnits += slotProtein
        }

        val totalCoreUnits = vegUnits + fruitUnits + wholeGrainUnits + proteinUnits
        val vegShare = if (totalCoreUnits > 0) vegUnits.toFloat() / totalCoreUnits else 0f
        val fruitShare = if (totalCoreUnits > 0) fruitUnits.toFloat() / totalCoreUnits else 0f
        val vegAndFruitShare = if (totalCoreUnits > 0) (vegUnits + fruitUnits).toFloat() / totalCoreUnits else 0f
        val wholeGrainShare = if (totalCoreUnits > 0) wholeGrainUnits.toFloat() / totalCoreUnits else 0f
        val proteinShare = if (totalCoreUnits > 0) proteinUnits.toFloat() / totalCoreUnits else 0f

        val coveredSections = buildSet {
            if (vegUnits + fruitUnits > 0) add(PlateSection.VEGETABLES_AND_FRUITS)
            if (wholeGrainUnits > 0) add(PlateSection.WHOLE_GRAINS)
            if (proteinUnits > 0) add(PlateSection.HEALTHY_PROTEIN)
        }
        val missingSections = ALL_SECTIONS - coveredSections

        val lightSections = buildSet {
            if (coveredSections.size == ALL_SECTIONS.size) {
                if (vegAndFruitShare < MIN_BALANCED_VEG_AND_FRUIT_SHARE) add(PlateSection.VEGETABLES_AND_FRUITS)
                if (wholeGrainShare < MIN_BALANCED_QUARTER_SHARE) add(PlateSection.WHOLE_GRAINS)
                if (proteinShare < MIN_BALANCED_QUARTER_SHARE) add(PlateSection.HEALTHY_PROTEIN)
            }
        }
        val heavySections = buildSet {
            if (coveredSections.size == ALL_SECTIONS.size) {
                if (vegAndFruitShare > MAX_BALANCED_VEG_AND_FRUIT_SHARE) add(PlateSection.VEGETABLES_AND_FRUITS)
                if (wholeGrainShare > MAX_BALANCED_QUARTER_SHARE) add(PlateSection.WHOLE_GRAINS)
                if (proteinShare > MAX_BALANCED_QUARTER_SHARE) add(PlateSection.HEALTHY_PROTEIN)
            }
        }

        val tier = when {
            totalCoreUnits == 0 -> DayBalanceTier.NO_CORE_DATA
            coveredSections.size < ALL_SECTIONS.size -> DayBalanceTier.MISSING_SECTIONS
            lightSections.isEmpty() && heavySections.isEmpty() -> DayBalanceTier.BALANCED
            else -> DayBalanceTier.NEARLY_BALANCED
        }

        val mainMealSummaries = slotSummaries.filter { it.slot in MAIN_MEAL_SLOTS }
        val loggedMainMeals = mainMealSummaries.size
        val balancedMainMeals = mainMealSummaries.count { it.status == SlotBalanceStatus.BALANCED }

        return DayBalanceSummary(
            date = date,
            tier = tier,
            vegUnits = vegUnits,
            fruitUnits = fruitUnits,
            wholeGrainUnits = wholeGrainUnits,
            proteinUnits = proteinUnits,
            totalCoreUnits = totalCoreUnits,
            vegShare = vegShare,
            fruitShare = fruitShare,
            vegAndFruitShare = vegAndFruitShare,
            wholeGrainShare = wholeGrainShare,
            proteinShare = proteinShare,
            coveredSections = coveredSections,
            missingSections = missingSections,
            lightSections = lightSections,
            heavySections = heavySections,
            balancedMainMeals = balancedMainMeals,
            loggedMainMeals = loggedMainMeals,
            slotSummaries = slotSummaries,
            hasHealthyOils = hasHealthyOils,
            healthyDrinkCount = healthyDrinkCount,
            dairyCount = dairyCount,
            fruitJuiceCount = fruitJuiceCount,
            sugaryDrinkCount = sugaryDrinkCount,
            refinedGrainCount = refinedGrainCount,
            potatoCount = potatoCount,
            redOrProcessedMeatCount = redOrProcessedMeatCount,
            alcoholCount = alcoholCount,
            sweetsCount = sweetsCount
        )
    }
}
