package fyi.morsel.navigation

import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryRepository
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun resolve(slot: EntrySlot?, zoneId: ZoneId): ReminderDestination {
        val today = clock.instant().atZone(zoneId).toLocalDate()
        val matchedPlanId = if (slot != null && plannedEntryRepository != null) {
            try {
                withContext(ioDispatcher) {
                    plannedEntryRepository.getNextPlannedForDateAndSlot(today, slot)?.id
                }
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
                    returnToEditor = false
                )
            )
        } else {
            ReminderDestination.Editor(
                EditorRoute(
                    entryId = null,
                    initialItemType = ItemType.FOOD,
                    initialSlot = slot,
                    plannedEntryId = matchedPlanId
                )
            )
        }
    }

    companion object {
        /** Avoids interrupting an active capture, edit, or meal-planning flow. */
        fun canOpenFrom(destination: NavDestination?): Boolean = destination == null ||
            destination.hasRoute<LogRoute>() ||
            destination.hasRoute<SettingsRoute>() ||
            destination.hasRoute<MealNotificationsRoute>() ||
            destination.hasRoute<AiSettingsRoute>()
    }
}
