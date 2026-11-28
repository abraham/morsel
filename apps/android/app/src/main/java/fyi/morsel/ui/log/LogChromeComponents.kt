package fyi.morsel.ui.log

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalPeriodStatus
import fyi.morsel.ui.theme.tabularNumbers

@Composable
internal fun LogFabMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onPlanNextWeek: (() -> Unit)?,
    onPlanMeal: (() -> Unit)?,
    onAddDrink: () -> Unit,
    onAddFood: () -> Unit,
    modifier: Modifier = Modifier
) {
    val openLogMenuCd = stringResource(R.string.action_log_menu_open_cd)
    val closeLogMenuCd = stringResource(R.string.action_log_menu_close_cd)

    // FloatingActionButtonMenu includes its own 16.dp horizontal and bottom padding; an extra 4.dp
    // vertically centers the 56.dp ToggleFloatingActionButton with the 64.dp HorizontalFloatingToolbar.
    FloatingActionButtonMenu(
        expanded = expanded,
        modifier = modifier,
        button = {
            ToggleFloatingActionButton(
                checked = expanded,
                onCheckedChange = onExpandedChange,
                modifier = Modifier.semantics {
                    contentDescription = if (expanded) closeLogMenuCd else openLogMenuCd
                }
            ) {
                val iconVector = if (checkedProgress > 0.5f) Icons.Filled.Close else Icons.Filled.Add
                Icon(
                    imageVector = iconVector,
                    contentDescription = null,
                    modifier = Modifier.animateIcon({ checkedProgress })
                )
            }
        }
    ) {
        onPlanNextWeek?.let { planNextWeek ->
            FloatingActionButtonMenuItem(
                onClick = {
                    onExpandedChange(false)
                    planNextWeek()
                },
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_calendar_plan),
                        contentDescription = null
                    )
                },
                text = { Text(text = stringResource(R.string.action_plan_next_week)) }
            )
        }
        onPlanMeal?.let { planMeal ->
            FloatingActionButtonMenuItem(
                onClick = {
                    onExpandedChange(false)
                    planMeal()
                },
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_calendar_plan),
                        contentDescription = null
                    )
                },
                text = { Text(text = stringResource(R.string.action_plan_meal)) }
            )
        }
        FloatingActionButtonMenuItem(
            onClick = {
                onExpandedChange(false)
                onAddDrink()
            },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.ic_drink),
                    contentDescription = null
                )
            },
            text = { Text(text = stringResource(R.string.action_log_drink)) }
        )
        FloatingActionButtonMenuItem(
            onClick = {
                onExpandedChange(false)
                onAddFood()
            },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.ic_food),
                    contentDescription = null
                )
            },
            text = { Text(text = stringResource(R.string.action_log_food)) }
        )
    }
}

@Composable
internal fun PinnedGoalsStrip(
    pinnedGoals: List<GoalEvaluation>,
    onOpenGoal: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        pinnedGoals.forEach { evaluation ->
            val period = evaluation.currentPeriod
            val containerColor = when (period.status) {
                GoalPeriodStatus.MET, GoalPeriodStatus.COMPLETED -> MaterialTheme.colorScheme.primaryContainer

                GoalPeriodStatus.OVER_LIMIT, GoalPeriodStatus.NOT_MET -> MaterialTheme.colorScheme.errorContainer

                GoalPeriodStatus.AT_LIMIT -> MaterialTheme.colorScheme.tertiaryContainer

                GoalPeriodStatus.ON_TRACK, GoalPeriodStatus.UNLIKELY, GoalPeriodStatus.NO_DATA ->
                    MaterialTheme.colorScheme.secondaryContainer
            }
            val labelColor = when (period.status) {
                GoalPeriodStatus.MET, GoalPeriodStatus.COMPLETED -> MaterialTheme.colorScheme.onPrimaryContainer

                GoalPeriodStatus.OVER_LIMIT, GoalPeriodStatus.NOT_MET -> MaterialTheme.colorScheme.onErrorContainer

                GoalPeriodStatus.AT_LIMIT -> MaterialTheme.colorScheme.onTertiaryContainer

                GoalPeriodStatus.ON_TRACK, GoalPeriodStatus.UNLIKELY, GoalPeriodStatus.NO_DATA ->
                    MaterialTheme.colorScheme.onSecondaryContainer
            }
            val statusLabel = stringResource(
                when (period.status) {
                    GoalPeriodStatus.ON_TRACK, GoalPeriodStatus.NO_DATA -> R.string.goals_status_on_track
                    GoalPeriodStatus.AT_LIMIT -> R.string.goals_status_at_limit
                    GoalPeriodStatus.OVER_LIMIT -> R.string.goals_status_over_limit
                    GoalPeriodStatus.MET -> R.string.goals_status_met
                    GoalPeriodStatus.NOT_MET -> R.string.goals_status_not_met
                    GoalPeriodStatus.UNLIKELY -> R.string.goals_status_unlikely
                    GoalPeriodStatus.COMPLETED -> R.string.goals_status_completed
                }
            )
            val chipLabel = stringResource(
                R.string.goals_pinned_chip_label,
                evaluation.goal.title,
                period.actualCount,
                period.targetCount
            )
            val chipCd = stringResource(
                R.string.goals_pinned_chip_cd,
                evaluation.goal.title,
                period.actualCount,
                period.targetCount,
                statusLabel
            )
            AssistChip(
                onClick = { onOpenGoal(evaluation.goal.id) },
                label = {
                    Text(
                        text = chipLabel,
                        style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_target),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = containerColor,
                    labelColor = labelColor,
                    leadingIconContentColor = labelColor
                ),
                border = null,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = chipCd }
            )
        }
    }
}

@Composable
internal fun JumpToTodayButton(dayOfMonth: Int, onClick: () -> Unit) {
    val jumpCd = stringResource(R.string.calendar_jump_to_today_cd)
    IconButton(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = jumpCd }
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = Modifier.size(26.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = dayOfMonth.toString(),
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
internal fun ZoomLevelMenuButton(currentLevel: CalendarZoomLevel, onSelectLevel: (CalendarZoomLevel) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = stringResource(zoomLevelLabelRes(currentLevel))
    val selectorCd = stringResource(R.string.calendar_zoom_selector_cd, currentLabel)

    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = selectorCd }
        ) {
            Text(text = currentLabel, style = MaterialTheme.typography.labelLarge)
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            CalendarZoomLevel.entries.forEach { level ->
                DropdownMenuItem(
                    text = { Text(text = stringResource(zoomLevelLabelRes(level))) },
                    trailingIcon = if (level == currentLevel) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSelectLevel(level)
                    }
                )
            }
        }
    }
}

private fun zoomLevelLabelRes(level: CalendarZoomLevel): Int = when (level) {
    CalendarZoomLevel.DAY -> R.string.calendar_zoom_day
    CalendarZoomLevel.WEEK -> R.string.calendar_zoom_week
    CalendarZoomLevel.MONTH -> R.string.calendar_zoom_month
}

@Composable
internal fun ItemTypeFilterBar(
    selectedFilter: ItemType?,
    onFilterChange: (ItemType?) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    ) {
        ToggleButton(
            checked = selectedFilter == null,
            onCheckedChange = { if (it) onFilterChange(null) },
            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_all))
        }
        ToggleButton(
            checked = selectedFilter == ItemType.FOOD,
            onCheckedChange = { if (it) onFilterChange(ItemType.FOOD) },
            shapes = ButtonGroupDefaults.connectedMiddleButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_food))
        }
        ToggleButton(
            checked = selectedFilter == ItemType.DRINK,
            onCheckedChange = { if (it) onFilterChange(ItemType.DRINK) },
            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_drinks))
        }
    }
}

@Composable
internal fun EmptyFilteredLogState(filter: ItemType?, onShowAll: () -> Unit, modifier: Modifier = Modifier) {
    val titleRes = when (filter) {
        ItemType.FOOD -> R.string.empty_filter_food_title
        ItemType.DRINK -> R.string.empty_filter_drink_title
        null -> R.string.empty_log_title
    }
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        if (filter != null) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onShowAll) {
                Text(text = stringResource(R.string.action_show_all))
            }
        }
    }
}

@Composable
internal fun EmptyLogState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(96.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_launcher_monochrome),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(72.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.empty_log_title),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.empty_log_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}
