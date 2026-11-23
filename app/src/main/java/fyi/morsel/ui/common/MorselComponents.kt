package fyi.morsel.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.ui.theme.MorselTheme

/**
 * Standard tonal content card (`specs/ui-style.md` §7.2): `shapes.large` (`20.dp`), zero drop
 * shadow, `surfaceContainerLow` fill by default, `16.dp` internal padding, and `10.dp` vertical gap.
 */
@Composable
fun MorselCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentPadding: PaddingValues = PaddingValues(MorselSpacing.Large),
    verticalSpacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(verticalSpacing),
            content = content
        )
    }
}

/**
 * Clickable variant of [MorselCard] for interactive entries, goals, and summaries.
 */
@Composable
fun MorselCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentPadding: PaddingValues = PaddingValues(MorselSpacing.Large),
    verticalSpacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(verticalSpacing),
            content = content
        )
    }
}

/**
 * Standardized section heading (`titleSmall`) with TalkBack `heading()` semantics and optional
 * trailing action (`specs/ui-style.md` §3.1, §9).
 */
@Composable
fun MorselSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trailingContent: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = color,
            modifier = Modifier.semantics { heading() }
        )
        trailingContent?.invoke()
    }
}

/**
 * Calm, centered empty state (`specs/ui-style.md` §7.4) with optional tinted 48.dp icon,
 * `titleLarge` headline, concise `bodyMedium` copy, single primary `FilledTonalButton` CTA,
 * and optional supplementary content (such as starter template chips).
 */
@Composable
fun MorselEmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    extraContent: (@Composable ColumnScope.() -> Unit)? = null
) {
    Box(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MorselSpacing.ExtraLarge, vertical = MorselSpacing.Large),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = MaxContentWidth),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MorselSpacing.Medium)
        ) {
            icon?.invoke()
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (primaryActionLabel != null && onPrimaryAction != null) {
                Spacer(modifier = Modifier.height(MorselSpacing.ExtraSmall))
                FilledTonalButton(
                    onClick = onPrimaryAction,
                    modifier = Modifier.heightIn(min = MorselSpacing.TouchTargetMin)
                ) {
                    Text(text = primaryActionLabel)
                }
            }
            extraContent?.invoke(this)
        }
    }
}

/**
 * Inline tonal error surface (`specs/ui-style.md` §7.4) using `errorContainer`, `shapes.medium`,
 * polite live-region announcements, and an optional 48.dp action button.
 */
@Composable
fun MorselErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MorselSpacing.Medium, vertical = MorselSpacing.Small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MorselSpacing.Small)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = MorselSpacing.ExtraSmall)
            )
            if (actionLabel != null && onAction != null) {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.defaultMinSize(minHeight = MorselSpacing.TouchTargetMin)
                ) {
                    Text(
                        text = actionLabel,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun MorselComponentsPreview() {
    MorselTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.padding(MorselSpacing.Large),
                verticalArrangement = Arrangement.spacedBy(MorselSpacing.Medium)
            ) {
                MorselSectionHeader(title = "Active")
                MorselCard {
                    Text(
                        text = "Eat out at most twice per week",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "1/2 (max) · This week · 4 days left",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MorselErrorBanner(
                    message = "Could not save changes. Please try again.",
                    actionLabel = "Dismiss",
                    onAction = {}
                )
                MorselEmptyState(
                    title = "Set calm, measurable habit goals",
                    body = "Track eating out, breakfast consistency, or evening cutoffs privately.",
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_target),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(48.dp)
                        )
                    },
                    primaryActionLabel = "Create goal",
                    onPrimaryAction = {}
                )
            }
        }
    }
}
