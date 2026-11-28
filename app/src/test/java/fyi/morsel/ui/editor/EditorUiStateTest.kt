package fyi.morsel.ui.editor

import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.Preparation
import fyi.morsel.ui.common.EditorPendingPhoto
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorUiStateTest {
    private val now = Instant.parse("2026-11-22T12:00:00Z")

    @Test
    fun remainingPhotoSlotsAndCanAddPhoto_countBothLocalAndPendingPhotos() {
        val fullItem = EditorItemUiState(
            localId = 0,
            description = "Pasta",
            photoFileNames = listOf("a.enc", "b.enc", "c.enc"),
            pendingPhotos = listOf(
                EditorPendingPhoto(uuid = "p1", blobId = "b1"),
                EditorPendingPhoto(uuid = "p2", blobId = "b2")
            )
        )
        assertEquals(0, fullItem.remainingPhotoSlots)

        val partialItem = fullItem.copy(pendingPhotos = listOf(EditorPendingPhoto(uuid = "p1", blobId = "b1")))
        assertEquals(EntryRepository.MAX_PHOTOS_PER_ITEM - 4, partialItem.remainingPhotoSlots)

        val uiState = EditorUiState(
            isEditMode = true,
            isLoading = false,
            consumedAt = now,
            items = listOf(fullItem, partialItem)
        )
        assertFalse(uiState.canAddPhotoFor(0))
        assertTrue(uiState.canAddPhotoFor(1))
        assertFalse(uiState.canAddPhotoFor(2))
        assertTrue(uiState.canSave)

        assertFalse(uiState.copy(isSaving = true).canSave)
        assertFalse(uiState.copy(isImportingPhoto = true).canSave)
        assertFalse(uiState.copy(items = listOf(partialItem.copy(description = "   "))).canSave)
    }

    @Test
    fun baselineHasChanges_detectsNewAndEditedEntryDifferences() {
        val newBaseline = EditorBaseline(
            slot = EntrySlot.LUNCH,
            consumedAt = now,
            location = null,
            items = listOf(
                BaselineItemSnapshot(null, ItemType.FOOD, null, "", emptyList())
            )
        )
        val untouched = listOf(EditorItemUiState(localId = 0, itemType = ItemType.FOOD, description = "   "))
        assertFalse(
            newBaseline.hasChanges(
                isNewUnplannedEntry = true,
                initialItemType = ItemType.FOOD,
                slot = EntrySlot.LUNCH,
                consumedAt = now,
                location = null,
                items = untouched
            )
        )
        assertTrue(
            newBaseline.hasChanges(
                isNewUnplannedEntry = true,
                initialItemType = ItemType.FOOD,
                slot = EntrySlot.LUNCH,
                consumedAt = now,
                location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
                items = untouched
            )
        )

        val editBaseline = EditorBaseline(
            slot = EntrySlot.DINNER,
            consumedAt = now,
            location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
            items = listOf(
                BaselineItemSnapshot(
                    existingItemId = 10L,
                    type = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Ramen",
                    photoFileNames = listOf("a.enc")
                )
            )
        )
        val sameWithWhitespace = listOf(
            EditorItemUiState(
                localId = 0,
                existingItemId = 10L,
                itemType = ItemType.FOOD,
                preparation = Preparation.HOMEMADE,
                description = "  Ramen  ",
                photoFileNames = listOf("a.enc")
            )
        )
        assertFalse(
            editBaseline.hasChanges(
                isNewUnplannedEntry = false,
                initialItemType = ItemType.FOOD,
                slot = EntrySlot.DINNER,
                consumedAt = now,
                location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
                items = sameWithWhitespace
            )
        )
        assertTrue(
            editBaseline.hasChanges(
                isNewUnplannedEntry = false,
                initialItemType = ItemType.FOOD,
                slot = EntrySlot.DINNER,
                consumedAt = now,
                location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
                items = listOf(sameWithWhitespace.single().copy(description = "Tonkotsu ramen"))
            )
        )
    }
}
