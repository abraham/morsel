package fyi.morsel.navigation

import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.signals.SignalEntrySource
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.CancellationException

internal sealed interface ReminderDestination {
    data class Capture(val route: CaptureRoute) : ReminderDestination
    data class Editor(val route: EditorRoute) : ReminderDestination
}

/**
 * Resolves the target route when the user taps a meal reminder notification.
 * Matches an active planned entry for today and [slot] when available, and routes to [CaptureRoute]
 * when photos are enabled or directly to [EditorRoute] otherwise.
 */
internal class ReminderDestinationResolver(
    private val plannedEntryRepository: PlannedEntryRepository?,
    private val hasPhotoStore: Boolean,
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun resolve(slot: EntrySlot?, zoneId: ZoneId): ReminderDestination {
        val today = clock.instant().atZone(zoneId).toLocalDate()
        val matchedPlanId = if (slot != null && plannedEntryRepository != null) {
            try {
                plannedEntryRepository.getNextPlannedForDateAndSlot(today, slot)?.id
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        return if (hasPhotoStore) {
            ReminderDestination.Capture(
                CaptureRoute(
                    itemType = ItemType.FOOD,
                    initialSlot = slot,
                    plannedEntryId = matchedPlanId,
                    maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM,
                    returnToEditor = false,
                    entrySource = SignalEntrySource.NOTIFICATION_DEEP_LINK
                )
            )
        } else {
            ReminderDestination.Editor(
                EditorRoute(
                    entryId = null,
                    initialItemType = ItemType.FOOD,
                    initialSlot = slot,
                    plannedEntryId = matchedPlanId,
                    entrySource = SignalEntrySource.NOTIFICATION_DEEP_LINK
                )
            )
        }
    }

    companion object {
        /** Avoids interrupting an active capture, edit, or meal-planning flow. */
        fun canOpenFrom(destination: NavDestination?): Boolean = destination == null ||
            destination.hasRoute<LogRoute>() ||
            destination.hasRoute<OnboardingRoute>() ||
            destination.hasRoute<SettingsRoute>() ||
            destination.hasRoute<SignalsRoute>() ||
            destination.hasRoute<GoalsRoute>() ||
            destination.hasRoute<MealsRoute>() ||
            destination.hasRoute<ShoppingListRoute>() ||
            destination.hasRoute<MealNotificationsRoute>() ||
            destination.hasRoute<AiSettingsRoute>() ||
            destination.hasRoute<LocationsSettingsRoute>() ||
            destination.hasRoute<FoodSuggestionsSettingsRoute>() ||
            destination.hasRoute<MealBalanceSettingsRoute>() ||
            destination.hasRoute<SyncSettingsRoute>()
    }
}
