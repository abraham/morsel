package fyi.morsel.ui.common

import androidx.compose.ui.unit.dp

/** Caps the width of text-heavy content so lines stay readable on tablets, foldables, and landscape. */
val MaxContentWidth = 600.dp

/**
 * Morsel's 4.dp spacing and bottom-chrome geometry scale (`specs/ui-style.md` §5).
 */
object MorselSpacing {
    val ExtraSmall = 4.dp
    val Small = 8.dp
    val Medium = 12.dp
    val Large = 16.dp
    val SectionGap = 20.dp
    val ExtraLarge = 24.dp

    val TouchTargetMin = 48.dp
    val FloatingSnackbarBottomPadding = 84.dp
    val FloatingListBottomPadding = 96.dp
}
