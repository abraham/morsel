package fyi.morsel.ui.common

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Origin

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
fun Origin.labelRes(): Int = when (this) {
    Origin.HOMEMADE -> R.string.origin_homemade
    Origin.PRE_MADE -> R.string.origin_pre_made
    Origin.TAKEOUT -> R.string.origin_takeout
    Origin.DINING_OUT -> R.string.origin_dining_out
}
