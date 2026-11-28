package fyi.morsel.navigation

import androidx.annotation.Keep
import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.signals.SignalEntrySource
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data object LogRoute

@Serializable
data class OnboardingRoute(val isReplay: Boolean = false)

@Serializable
data class CaptureRoute(
    val itemType: ItemType = ItemType.FOOD,
    val initialSlot: EntrySlot? = null,
    val plannedEntryId: Long? = null,
    val maxPhotos: Int = EntryRepository.MAX_PHOTOS_PER_ITEM,
    val returnToEditor: Boolean = false,
    val targetItemIndex: Int = 0,
    val entrySource: SignalEntrySource = SignalEntrySource.CAMERA_FIRST
)

@Serializable
data class EditorRoute(
    val entryId: Long? = null,
    val initialItemType: ItemType = ItemType.FOOD,
    val initialSlot: EntrySlot? = null,
    val plannedEntryId: Long? = null,
    val savedMealId: Long? = null,
    val initialPhotoFileNames: List<String> = emptyList(),
    val startWithNewItem: Boolean = false,
    val entrySource: SignalEntrySource = SignalEntrySource.TEXT_FIRST
)

@Serializable
data class PlanMealRoute(
    val plannedEntryId: Long? = null,
    val initialDateIso: String? = null,
    val initialSlot: EntrySlot? = null,
    val savedMealId: Long? = null
)

@Serializable
data class PlanNextWeekRoute(val targetWeekStartIso: String? = null)

@Serializable
data object SettingsRoute

@Serializable
data object SignalsRoute

@Serializable
data object MealsRoute

@Serializable
data object ShoppingListRoute

@Serializable
data object GoalsRoute

@Serializable
data class GoalEditorRoute(val goalId: Long? = null)

@Serializable
data object MealNotificationsRoute

@Serializable
data object AiSettingsRoute

@Serializable
data object LocationsSettingsRoute

@Serializable
data object FoodSuggestionsSettingsRoute

@Serializable
data object MealBalanceSettingsRoute

@Keep
@Serializable
enum class SyncSetupMode {
    CHOOSE,
    CREATE,
    JOIN
}

@Keep
@Serializable
enum class SyncPairMode {
    SHOW_QR,
    SCAN_QR
}

@Keep
@Serializable
enum class SyncRecoveryPhraseMode {
    VIEW_BACKUP,
    JOIN_OR_RESTORE
}

@Serializable
data object SyncSettingsRoute

@Serializable
data class SyncSetupRoute(val mode: SyncSetupMode = SyncSetupMode.CHOOSE)

@Serializable
data class SyncPairDeviceRoute(val mode: SyncPairMode = SyncPairMode.SHOW_QR)

@Serializable
data class SyncRecoveryPhraseRoute(val mode: SyncRecoveryPhraseMode = SyncRecoveryPhraseMode.VIEW_BACKUP)

/**
 * Typed wrapper around the [SavedStateHandle] keys used to pass opaque captured photo file names
 * from [CaptureRoute] back to an existing [EditorRoute].
 */
internal object CapturedPhotosNavResult {
    private const val PHOTOS_KEY = "captured_photos_result"
    private const val TARGET_INDEX_KEY = "captured_photos_target_index"

    fun set(handle: SavedStateHandle, targetItemIndex: Int, fileNames: List<String>) {
        handle[TARGET_INDEX_KEY] = targetItemIndex
        handle[PHOTOS_KEY] = ArrayList(fileNames)
    }

    fun photosFlow(handle: SavedStateHandle): StateFlow<ArrayList<String>?> = handle.getStateFlow(PHOTOS_KEY, null)

    fun consumeTargetItemIndex(handle: SavedStateHandle): Int {
        val targetIndex = handle.get<Int>(TARGET_INDEX_KEY) ?: 0
        handle[PHOTOS_KEY] = null
        return targetIndex
    }
}
