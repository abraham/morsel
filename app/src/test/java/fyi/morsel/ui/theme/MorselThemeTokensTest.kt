package fyi.morsel.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MorselThemeTokensTest {
    @Test
    fun warmSageAndStoneColorSchemes_meetWcagAaContrastInLightAndDark() {
        assertSchemeMeetsWcagAa("Light", MorselLightColorScheme)
        assertSchemeMeetsWcagAa("Dark", MorselDarkColorScheme)
    }

    @Test
    fun typographyAndShapes_matchUiStyleSpec() {
        assertEquals(28.sp, MorselTypography.headlineMedium.fontSize)
        assertEquals(24.sp, MorselTypography.headlineSmall.fontSize)
        assertEquals(22.sp, MorselTypography.titleLarge.fontSize)
        assertEquals(16.sp, MorselTypography.titleMedium.fontSize)
        assertEquals(14.sp, MorselTypography.titleSmall.fontSize)
        assertEquals(16.sp, MorselTypography.bodyLarge.fontSize)
        assertEquals(14.sp, MorselTypography.bodyMedium.fontSize)
        assertEquals(12.sp, MorselTypography.bodySmall.fontSize)
        assertEquals(14.sp, MorselTypography.labelLarge.fontSize)
        assertEquals(12.sp, MorselTypography.labelMedium.fontSize)
        assertEquals(11.sp, MorselTypography.labelSmall.fontSize)

        assertEquals("tnum", MorselTypography.bodySmall.tabularNumbers().fontFeatureSettings)

        assertEquals(RoundedCornerShape(8.dp), MorselShapes.extraSmall)
        assertEquals(RoundedCornerShape(12.dp), MorselShapes.small)
        assertEquals(RoundedCornerShape(16.dp), MorselShapes.medium)
        assertEquals(RoundedCornerShape(20.dp), MorselShapes.large)
        assertEquals(RoundedCornerShape(28.dp), MorselShapes.extraLarge)
    }

    private fun assertSchemeMeetsWcagAa(name: String, scheme: ColorScheme) {
        val textPairs = listOf(
            "onSurface / surface" to (scheme.onSurface to scheme.surface),
            "onSurfaceVariant / surface" to (scheme.onSurfaceVariant to scheme.surface),
            "onSurface / surfaceContainerLowest" to (scheme.onSurface to scheme.surfaceContainerLowest),
            "onSurface / surfaceContainerLow" to (scheme.onSurface to scheme.surfaceContainerLow),
            "onSurfaceVariant / surfaceContainerLow" to (scheme.onSurfaceVariant to scheme.surfaceContainerLow),
            "onSurface / surfaceContainer" to (scheme.onSurface to scheme.surfaceContainer),
            "onSurface / surfaceContainerHigh" to (scheme.onSurface to scheme.surfaceContainerHigh),
            "onSurface / surfaceContainerHighest" to (scheme.onSurface to scheme.surfaceContainerHighest),
            "onPrimary / primary" to (scheme.onPrimary to scheme.primary),
            "onPrimaryContainer / primaryContainer" to (scheme.onPrimaryContainer to scheme.primaryContainer),
            "onSecondary / secondary" to (scheme.onSecondary to scheme.secondary),
            "onSecondaryContainer / secondaryContainer" to (scheme.onSecondaryContainer to scheme.secondaryContainer),
            "onTertiary / tertiary" to (scheme.onTertiary to scheme.tertiary),
            "onTertiaryContainer / tertiaryContainer" to (scheme.onTertiaryContainer to scheme.tertiaryContainer),
            "onError / error" to (scheme.onError to scheme.error),
            "onErrorContainer / errorContainer" to (scheme.onErrorContainer to scheme.errorContainer)
        )
        for ((label, pair) in textPairs) {
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(
                "$name scheme pair [$label] contrast ${"%.2f".format(ratio)}:1 is below WCAG AA 4.5:1",
                ratio >= 4.5
            )
        }
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun channel(v: Float): Double = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }
}
