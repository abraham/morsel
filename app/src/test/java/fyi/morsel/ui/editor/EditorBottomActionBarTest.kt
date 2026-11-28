package fyi.morsel.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorBottomActionBarTest {
    @Test
    fun resolveNextActiveItemLocalId_handlesInitialAddRetainAndRemove() {
        assertNull(resolveNextActiveItemLocalId(null, emptyList(), emptyList()))

        val item0 = EditorItemUiState(localId = 0, existingItemId = 10L, description = "Oats")
        val item1Existing = EditorItemUiState(localId = 1, existingItemId = 11L, description = "Coffee")
        val item1NewBlank = EditorItemUiState(localId = 1, existingItemId = null, description = "")
        val item2New = EditorItemUiState(localId = 2, existingItemId = null, description = "")

        // Initial load of existing multi-item entry focuses first item.
        assertEquals(
            0,
            resolveNextActiveItemLocalId(
                currentActiveId = null,
                previousItemIds = emptyList(),
                items = listOf(item0, item1Existing)
            )
        )

        // Initial load from "Add item" (trailing new blank item) focuses the new item.
        assertEquals(
            1,
            resolveNextActiveItemLocalId(
                currentActiveId = null,
                previousItemIds = emptyList(),
                items = listOf(item0, item1NewBlank)
            )
        )

        // Tapping "Add another item" switches immediately to the newly added item.
        assertEquals(
            2,
            resolveNextActiveItemLocalId(
                currentActiveId = 0,
                previousItemIds = listOf(0, 1),
                items = listOf(item0, item1Existing, item2New)
            )
        )

        // Editing an item preserves the current active selection.
        assertEquals(
            1,
            resolveNextActiveItemLocalId(
                currentActiveId = 1,
                previousItemIds = listOf(0, 1),
                items = listOf(item0, item1Existing.copy(description = "Latte"))
            )
        )

        // Removing the active item falls back to the nearest surviving item.
        assertEquals(
            0,
            resolveNextActiveItemLocalId(
                currentActiveId = 1,
                previousItemIds = listOf(0, 1),
                items = listOf(item0)
            )
        )
    }
}
