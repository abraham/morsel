package fyi.morsel.ui.common

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation

@StringRes
fun EntrySlot.labelRes(): Int = when (this) {
    EntrySlot.BREAKFAST -> R.string.entry_slot_breakfast
    EntrySlot.MORNING_SNACK -> R.string.entry_slot_morning_snack
    EntrySlot.LUNCH -> R.string.entry_slot_lunch
    EntrySlot.AFTERNOON_SNACK -> R.string.entry_slot_afternoon_snack
    EntrySlot.DINNER -> R.string.entry_slot_dinner
}

@PluralsRes
fun EntrySlot.countPluralsRes(): Int = when (this) {
    EntrySlot.BREAKFAST -> R.plurals.entry_slot_count_breakfast
    EntrySlot.MORNING_SNACK -> R.plurals.entry_slot_count_morning_snack
    EntrySlot.LUNCH -> R.plurals.entry_slot_count_lunch
    EntrySlot.AFTERNOON_SNACK -> R.plurals.entry_slot_count_afternoon_snack
    EntrySlot.DINNER -> R.plurals.entry_slot_count_dinner
}

@StringRes
fun Preparation.labelRes(): Int = when (this) {
    Preparation.HOMEMADE -> R.string.preparation_homemade
    Preparation.PRE_MADE -> R.string.preparation_pre_made
    Preparation.TAKEOUT -> R.string.preparation_takeout
    Preparation.DINING_OUT -> R.string.preparation_dining_out
}
