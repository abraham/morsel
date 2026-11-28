package fyi.morsel.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.PlateSection

@Immutable
data class PlateCategoryColors(val container: Color, val onContainer: Color, val accent: Color)

@Immutable
data class MorselPlateColors(
    val vegetables: PlateCategoryColors,
    val fruits: PlateCategoryColors,
    val wholeGrains: PlateCategoryColors,
    val healthyProtein: PlateCategoryColors,
    val healthyOils: PlateCategoryColors,
    val healthyDrink: PlateCategoryColors,
    val moderation: PlateCategoryColors
) {
    fun forCategory(category: PlateCategory): PlateCategoryColors = when (category) {
        PlateCategory.VEGETABLES -> vegetables

        PlateCategory.FRUITS -> fruits

        PlateCategory.WHOLE_GRAINS -> wholeGrains

        PlateCategory.HEALTHY_PROTEIN -> healthyProtein

        PlateCategory.HEALTHY_OILS -> healthyOils

        PlateCategory.HEALTHY_DRINK -> healthyDrink

        PlateCategory.POTATOES,
        PlateCategory.REFINED_GRAINS,
        PlateCategory.RED_OR_PROCESSED_MEAT,
        PlateCategory.DAIRY,
        PlateCategory.FRUIT_JUICE,
        PlateCategory.SUGARY_DRINK,
        PlateCategory.ALCOHOL,
        PlateCategory.SWEETS_OR_TREATS -> moderation
    }

    fun forSection(section: PlateSection): PlateCategoryColors = when (section) {
        PlateSection.VEGETABLES_AND_FRUITS -> vegetables
        PlateSection.WHOLE_GRAINS -> wholeGrains
        PlateSection.HEALTHY_PROTEIN -> healthyProtein
    }
}

val MorselLightPlateColors = MorselPlateColors(
    vegetables = PlateCategoryColors(
        container = Color(0xFFD6F0DC),
        onContainer = Color(0xFF0F3D1E),
        accent = Color(0xFF2A7540)
    ),
    fruits = PlateCategoryColors(
        container = Color(0xFFF9DCEA),
        onContainer = Color(0xFF4F1430),
        accent = Color(0xFFA83268)
    ),
    wholeGrains = PlateCategoryColors(
        container = Color(0xFFF9E8C4),
        onContainer = Color(0xFF473100),
        accent = Color(0xFF946600)
    ),
    healthyProtein = PlateCategoryColors(
        container = Color(0xFFFBDCD2),
        onContainer = Color(0xFF4F1D0E),
        accent = Color(0xFFB54A2A)
    ),
    healthyOils = PlateCategoryColors(
        container = Color(0xFFECF0C8),
        onContainer = Color(0xFF343B00),
        accent = Color(0xFF687312)
    ),
    healthyDrink = PlateCategoryColors(
        container = Color(0xFFD2EEF7),
        onContainer = Color(0xFF083544),
        accent = Color(0xFF1D6F8A)
    ),
    moderation = PlateCategoryColors(
        container = Color(0xFFE5E3DD),
        onContainer = Color(0xFF363B37),
        accent = Color(0xFF626863)
    )
)

val MorselDarkPlateColors = MorselPlateColors(
    vegetables = PlateCategoryColors(
        container = Color(0xFF194326),
        onContainer = Color(0xFFC2ECCB),
        accent = Color(0xFF7ED496)
    ),
    fruits = PlateCategoryColors(
        container = Color(0xFF521C38),
        onContainer = Color(0xFFFFD6E8),
        accent = Color(0xFFF28BB9)
    ),
    wholeGrains = PlateCategoryColors(
        container = Color(0xFF4A370A),
        onContainer = Color(0xFFFFE7B3),
        accent = Color(0xFFE9BD54)
    ),
    healthyProtein = PlateCategoryColors(
        container = Color(0xFF562315),
        onContainer = Color(0xFFFFDBD0),
        accent = Color(0xFFF39B80)
    ),
    healthyOils = PlateCategoryColors(
        container = Color(0xFF363D0B),
        onContainer = Color(0xFFE4EAAC),
        accent = Color(0xFFC2CE5E)
    ),
    healthyDrink = PlateCategoryColors(
        container = Color(0xFF123C4A),
        onContainer = Color(0xFFC6ECFA),
        accent = Color(0xFF78C7E2)
    ),
    moderation = PlateCategoryColors(
        container = Color(0xFF2E322F),
        onContainer = Color(0xFFD3D7D2),
        accent = Color(0xFF9AA19B)
    )
)

val LocalMorselPlateColors = staticCompositionLocalOf { MorselLightPlateColors }
