package fyi.morsel.ui.plan

import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import fyi.morsel.R
import fyi.morsel.ui.common.DateTimeFormatting
import java.time.LocalDate

/** Picks the first of the 7 planned days, between [earliest] and [latest]. */
@Composable
internal fun PlanStartDateDialog(
    startDate: LocalDate,
    earliest: LocalDate,
    latest: LocalDate,
    onSelect: (LocalDate) -> Unit,
    onDismiss: () -> Unit
) {
    val selectableDates = remember(earliest, latest) {
        val selectableMillis = DateTimeFormatting.toDatePickerUtcMillis(
            earliest
        )..DateTimeFormatting.toDatePickerUtcMillis(latest)
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis in selectableMillis
        }
    }
    val state = rememberDatePickerState(
        // The current week can start in the past, which can't be picked.
        initialSelectedDateMillis = DateTimeFormatting.toDatePickerUtcMillis(maxOf(startDate, earliest)),
        yearRange = earliest.year..latest.year,
        selectableDates = selectableDates
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    state.selectedDateMillis?.let { onSelect(DateTimeFormatting.fromDatePickerUtcMillis(it)) }
                },
                enabled = state.selectedDateMillis != null
            ) {
                Text(text = stringResource(R.string.action_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.action_cancel))
            }
        }
    ) {
        DatePicker(state = state)
    }
}
