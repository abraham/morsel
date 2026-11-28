package fyi.morsel.data.signals

import fyi.morsel.data.LogEntry
import fyi.morsel.data.PlaceKey
import fyi.morsel.data.Preparation
import fyi.morsel.data.SavedPlace
import fyi.morsel.data.placeKey
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToInt

internal object PlacesHabitsCalculator {
    private const val TOP_PLACES_LIMIT: Int = 5
    private const val HOME_NORMALIZED_LABEL: String = "home"
    private const val HOME_DISPLAY_LABEL: String = "Home"

    fun calculate(calendarEntries: List<ProjectedEntry>, savedPlaces: List<SavedPlace>): PlacesHabitsSignal? {
        if (calendarEntries.isEmpty()) return null

        val totalEntries = calendarEntries.size
        val taggedEntries = calendarEntries.mapNotNull { projected ->
            val location = projected.entry.location ?: return@mapNotNull null
            projected.entry to location
        }
        val taggedCount = taggedEntries.size
        val taggedPercent = (taggedCount * 100.0 / totalEntries).roundToInt().coerceIn(0, 100)

        val groups = taggedEntries
            .groupBy { (_, location) -> location.placeKey() }
            .map { (placeKey, visitPairs) ->
                val latestVisit = visitPairs.maxWith(
                    compareBy<Pair<LogEntry, *>> { it.first.consumedAt }.thenBy { it.first.id }
                )
                PlaceGroup(
                    placeKey = placeKey,
                    displayLabel = latestVisit.second.label,
                    count = visitPairs.size,
                    mostRecentConsumedAt = latestVisit.first.consumedAt
                )
            }
            .sortedWith(
                compareByDescending<PlaceGroup> { it.count }
                    .thenByDescending { it.mostRecentConsumedAt }
                    .thenBy { it.displayLabel.lowercase(Locale.ROOT) }
            )

        val topPlaces = groups.take(TOP_PLACES_LIMIT).map { group ->
            PlaceHabitSummary(
                placeKey = group.placeKey,
                displayLabel = group.displayLabel,
                count = group.count,
                shareOfTaggedPercent = (group.count * 100.0 / taggedCount).roundToInt().coerceIn(0, 100)
            )
        }

        val homeSavedKeys = savedPlaces
            .filter { it.label.trim().lowercase(Locale.ROOT) == HOME_NORMALIZED_LABEL }
            .map { it.placeKey() }
            .toSet()

        val primarySplit = if (taggedCount > 0) {
            val homeGroups = groups.filter { group ->
                group.placeKey in homeSavedKeys ||
                    group.displayLabel.trim().lowercase(Locale.ROOT) == HOME_NORMALIZED_LABEL
            }
            when {
                homeSavedKeys.isNotEmpty() || homeGroups.isNotEmpty() -> {
                    val homeCount = homeGroups.sumOf { it.count }
                    val primaryPercent = (homeCount * 100.0 / taggedCount).roundToInt().coerceIn(0, 100)
                    PrimaryPlaceSplit(
                        label = HOME_DISPLAY_LABEL,
                        isHome = true,
                        primaryCount = homeCount,
                        otherCount = taggedCount - homeCount,
                        primaryPercent = primaryPercent,
                        otherPercent = 100 - primaryPercent
                    )
                }

                groups.size >= 2 -> {
                    val top = groups.first()
                    val primaryPercent = (top.count * 100.0 / taggedCount).roundToInt().coerceIn(0, 100)
                    PrimaryPlaceSplit(
                        label = top.displayLabel,
                        isHome = false,
                        primaryCount = top.count,
                        otherCount = taggedCount - top.count,
                        primaryPercent = primaryPercent,
                        otherPercent = 100 - primaryPercent
                    )
                }

                else -> null
            }
        } else {
            null
        }

        val preparationCounts = calendarEntries
            .flatMap { it.entry.items }
            .mapNotNull { it.preparation }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<Preparation, Int>> { it.value }.thenBy { it.key.ordinal })

        val preparationMix = if (preparationCounts.isNotEmpty()) {
            val shares = allocatePercentages(preparationCounts.map { it.value })
            preparationCounts.mapIndexed { index, entry ->
                PreparationShare(
                    preparation = entry.key,
                    count = entry.value,
                    sharePercent = shares[index]
                )
            }
        } else {
            emptyList()
        }

        return PlacesHabitsSignal(
            totalEntries = totalEntries,
            taggedEntryCount = taggedCount,
            taggedPercent = taggedPercent,
            topPlaces = topPlaces,
            primaryPlaceSplit = primarySplit,
            preparationMix = preparationMix
        )
    }

    private data class PlaceGroup(
        val placeKey: PlaceKey,
        val displayLabel: String,
        val count: Int,
        val mostRecentConsumedAt: Instant
    )
}
