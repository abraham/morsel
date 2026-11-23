package fyi.morsel.data.ai

import fyi.morsel.data.ItemType
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoAnalysisParserTest {
    @Test
    fun parse_handlesCleanJsonFencedBlocksAndSurroundingText() {
        val clean = PhotoAnalysisParser.parse(
            """{"description":"Sourdough toast with avocado and eggs","itemType":"FOOD","confidence":"HIGH"}"""
        )
        assertEquals(
            PhotoAnalysisResult.Success(
                PhotoAnalysisSuggestion(
                    description = "Sourdough toast with avocado and eggs",
                    suggestedItemType = ItemType.FOOD,
                    typeConfidence = ItemTypeConfidence.HIGH
                )
            ),
            clean
        )

        val fenced = PhotoAnalysisParser.parse(
            """
            Sure! Here is the result:
            ```json
            {"description": "  \"Iced matcha\n  latte\"  ", "itemType": "drink", "confidence": "medium"}
            ```
            """.trimIndent()
        )
        assertEquals(
            PhotoAnalysisResult.Success(
                PhotoAnalysisSuggestion(
                    description = "Iced matcha latte",
                    suggestedItemType = ItemType.DRINK,
                    typeConfidence = ItemTypeConfidence.MEDIUM
                )
            ),
            fenced
        )
    }

    @Test
    fun parse_clampsLongDescriptionsAndHandlesUnknownNoFoodAndInvalidJson() {
        val longText = "a".repeat(250)
        val clamped = PhotoAnalysisParser.parse(
            """{"description":"$longText","itemType":"UNKNOWN","confidence":"LOW"}"""
        ) as PhotoAnalysisResult.Success
        assertEquals(PhotoAnalysisParser.MAX_DESCRIPTION_LENGTH, clamped.suggestion.description.length)
        assertNull(clamped.suggestion.suggestedItemType)
        assertEquals(ItemTypeConfidence.LOW, clamped.suggestion.typeConfidence)

        assertEquals(
            PhotoAnalysisResult.NoFoodDetected,
            PhotoAnalysisParser.parse("""{"description":"   ","itemType":"UNKNOWN","confidence":"LOW"}""")
        )
        assertEquals(PhotoAnalysisResult.Failed, PhotoAnalysisParser.parse("not json at all"))
        assertEquals(PhotoAnalysisResult.Failed, PhotoAnalysisParser.parse(""))
    }

    @Test
    fun prompt_includesDeviceLanguageFoodOnlyFocusAndPhotoCount() = runTest {
        val promptStore = TestAiPromptStore.bundled()
        val jaInstruction = PhotoAnalysisPrompt.systemInstruction(promptStore, Locale.JAPANESE)
        assertTrue(jaInstruction.contains("Japanese"))
        assertTrue(jaInstruction.contains("Name ONLY the food or drink itself"))
        assertTrue(jaInstruction.contains("hands"))
        assertTrue(
            PhotoAnalysisPrompt.userPrompt(promptStore, 1).contains("Name only the food or drink in this photo")
        )
        assertTrue(PhotoAnalysisPrompt.userPrompt(promptStore, 3).contains("3 photos"))
    }
}
