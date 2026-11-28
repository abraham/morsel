package fyi.morsel.ui.editor

import fyi.morsel.data.Preparation
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorBottomActionBarTest {
    @Test
    fun resolvePreparationChipSummary_distinguishesUnsetSingleAndMixed() {
        assertEquals(PreparationChipSummary.Unset, resolvePreparationChipSummary(emptyList()))
        assertEquals(
            PreparationChipSummary.Unset,
            resolvePreparationChipSummary(listOf(EditorItemUiState(localId = 0, preparation = null)))
        )
        assertEquals(
            PreparationChipSummary.Single(Preparation.HOMEMADE),
            resolvePreparationChipSummary(listOf(EditorItemUiState(localId = 0, preparation = Preparation.HOMEMADE)))
        )
        assertEquals(
            PreparationChipSummary.Single(Preparation.DINING_OUT),
            resolvePreparationChipSummary(
                listOf(
                    EditorItemUiState(localId = 0, preparation = Preparation.DINING_OUT),
                    EditorItemUiState(localId = 1, preparation = Preparation.DINING_OUT)
                )
            )
        )
        assertEquals(
            PreparationChipSummary.Mixed,
            resolvePreparationChipSummary(
                listOf(
                    EditorItemUiState(localId = 0, preparation = Preparation.HOMEMADE),
                    EditorItemUiState(localId = 1, preparation = Preparation.TAKEOUT)
                )
            )
        )
        assertEquals(
            PreparationChipSummary.Mixed,
            resolvePreparationChipSummary(
                listOf(
                    EditorItemUiState(localId = 0, preparation = Preparation.HOMEMADE),
                    EditorItemUiState(localId = 1, preparation = null)
                )
            )
        )
    }
}
