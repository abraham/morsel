package fyi.morsel.ui.theme

import androidx.compose.ui.graphics.Color
import fyi.morsel.data.balance.PlateCategory
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

class MorselPlateColorsContrastTest {
    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double = if (channel <= 0.03928f) {
            channel / 12.92
        } else {
            ((channel + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }

    private fun contrastRatio(first: Color, second: Color): Double {
        val l1 = relativeLuminance(first)
        val l2 = relativeLuminance(second)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    @Test
    fun lightPlateColors_meetWcagAaContrastForTextAndGraphicalAccents() {
        for (category in PlateCategory.entries) {
            val colors = MorselLightPlateColors.forCategory(category)
            val textContrast = contrastRatio(colors.onContainer, colors.container)
            assertTrue(
                "Light $category text contrast $textContrast must be >= 4.5",
                textContrast >= 4.5
            )
            val accentOnLow = contrastRatio(colors.accent, SurfaceContainerLowLight)
            assertTrue(
                "Light $category accent on surfaceContainerLow $accentOnLow must be >= 3.0",
                accentOnLow >= 3.0
            )
            val accentOnMid = contrastRatio(colors.accent, SurfaceContainerLight)
            assertTrue(
                "Light $category accent on surfaceContainer $accentOnMid must be >= 3.0",
                accentOnMid >= 3.0
            )
        }
    }

    @Test
    fun darkPlateColors_meetWcagAaContrastForTextAndGraphicalAccents() {
        for (category in PlateCategory.entries) {
            val colors = MorselDarkPlateColors.forCategory(category)
            val textContrast = contrastRatio(colors.onContainer, colors.container)
            assertTrue(
                "Dark $category text contrast $textContrast must be >= 4.5",
                textContrast >= 4.5
            )
            val accentOnLow = contrastRatio(colors.accent, SurfaceContainerLowDark)
            assertTrue(
                "Dark $category accent on surfaceContainerLow $accentOnLow must be >= 3.0",
                accentOnLow >= 3.0
            )
            val accentOnMid = contrastRatio(colors.accent, SurfaceContainerDark)
            assertTrue(
                "Dark $category accent on surfaceContainer $accentOnMid must be >= 3.0",
                accentOnMid >= 3.0
            )
        }
    }
}
