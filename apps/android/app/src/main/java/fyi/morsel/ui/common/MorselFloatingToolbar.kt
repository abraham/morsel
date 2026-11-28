package fyi.morsel.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.theme.tabularNumbers

enum class MorselFloatingTab {
    LOG,
    MEALS,
    SHOPPING
}

/**
 * Material 3 Expressive floating toolbar switching between the primary [MorselFloatingTab.LOG],
 * [MorselFloatingTab.MEALS], and [MorselFloatingTab.SHOPPING] screens.
 */
@Composable
fun MorselFloatingToolbar(
    selectedTab: MorselFloatingTab,
    onSelectLog: () -> Unit,
    onSelectShopping: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onSelectMeals: (() -> Unit)? = null,
    shoppingBadgeCount: Int = 0,
    hasFabBeside: Boolean = false
) {
    val logLabel = stringResource(R.string.nav_tab_log)
    val mealsLabel = stringResource(R.string.nav_tab_meals)
    val shoppingLabel = stringResource(R.string.nav_tab_shopping)
    val shoppingCd = if (shoppingBadgeCount > 0) {
        val itemsText = pluralStringResource(
            R.plurals.shopping_list_items_count,
            shoppingBadgeCount,
            shoppingBadgeCount
        )
        stringResource(R.string.nav_tab_shopping_badge_cd, itemsText)
    } else {
        shoppingLabel
    }

    val tabCount = 1 + (if (onSelectMeals != null) 1 else 0) + (if (onSelectShopping != null) 1 else 0)
    val density = LocalDensity.current
    val containerWidthDp = with(density) { LocalWindowInfo.current.containerSize.width.toDp().value }
    val fontScale = density.fontScale
    // On compact widths or large font scales (especially alongside the Log FAB), show labels only
    // for the selected tab so all 3 tabs preserve 48.dp touch targets without overlapping the FAB.
    val compactUnselectedLabels = tabCount >= 3 && (
        (hasFabBeside && (containerWidthDp < 410f || fontScale >= 1.25f)) ||
            containerWidthDp < 360f ||
            fontScale >= 1.5f
        )

    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
        modifier = modifier.selectableGroup()
    ) {
        FloatingToolbarTabItem(
            selected = selectedTab == MorselFloatingTab.LOG,
            label = logLabel,
            showLabel = !compactUnselectedLabels || selectedTab == MorselFloatingTab.LOG,
            contentDescriptionText = logLabel,
            iconRes = R.drawable.ic_food,
            badgeCount = 0,
            onClick = onSelectLog
        )
        if (onSelectMeals != null) {
            FloatingToolbarTabItem(
                selected = selectedTab == MorselFloatingTab.MEALS,
                label = mealsLabel,
                showLabel = !compactUnselectedLabels || selectedTab == MorselFloatingTab.MEALS,
                contentDescriptionText = mealsLabel,
                iconRes = R.drawable.ic_meals,
                badgeCount = 0,
                onClick = onSelectMeals
            )
        }
        if (onSelectShopping != null) {
            FloatingToolbarTabItem(
                selected = selectedTab == MorselFloatingTab.SHOPPING,
                label = shoppingLabel,
                showLabel = !compactUnselectedLabels || selectedTab == MorselFloatingTab.SHOPPING,
                contentDescriptionText = shoppingCd,
                iconRes = R.drawable.ic_shopping_cart,
                badgeCount = shoppingBadgeCount,
                onClick = onSelectShopping
            )
        }
    }
}

@Composable
private fun FloatingToolbarTabItem(
    selected: Boolean,
    label: String,
    showLabel: Boolean,
    contentDescriptionText: String,
    iconRes: Int,
    badgeCount: Int,
    onClick: () -> Unit
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = CircleShape,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick
            )
            .semantics(mergeDescendants = true) {
                contentDescription = contentDescriptionText
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (showLabel) 12.dp else 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            if (showLabel) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (badgeCount > 0) {
                Badge(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        style = MaterialTheme.typography.labelSmall.tabularNumbers()
                    )
                }
            }
        }
    }
}
