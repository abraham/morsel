package fyi.morsel.data.signals

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalsPreferencesTest {
    @Test
    fun normalization_clampsInvalidWindowDaysAndLateNightHourToDefaults() {
        assertEquals(7, SignalsPreferences.normalizeWindowDays(7))
        assertEquals(30, SignalsPreferences.normalizeWindowDays(30))
        assertEquals(90, SignalsPreferences.normalizeWindowDays(90))
        assertEquals(30, SignalsPreferences.normalizeWindowDays(14))
        assertEquals(30, SignalsPreferences.normalizeWindowDays(-1))

        assertEquals(19, SignalsPreferences.normalizeLateNightHour(19))
        assertEquals(23, SignalsPreferences.normalizeLateNightHour(23))
        assertEquals(21, SignalsPreferences.normalizeLateNightHour(18))
        assertEquals(21, SignalsPreferences.normalizeLateNightHour(24))
    }

    @Test
    fun inMemoryStore_normalizesUpdatesAndResetsOnClear() = runTest {
        val store = InMemorySignalsPreferencesStore(
            SignalsPreferences(actionCollectionEnabled = true, selectedWindowDays = 999, lateNightHour = 12)
        )
        assertEquals(SignalsPreferences(true, 30, 21), store.getPreferences())

        store.setActionCollectionEnabled(false)
        store.setSelectedWindowDays(90)
        store.setLateNightHour(22)
        assertFalse(store.preferences.value.actionCollectionEnabled)
        assertEquals(90, store.preferences.value.selectedWindowDays)
        assertEquals(22, store.preferences.value.lateNightHour)

        store.setSelectedWindowDays(45)
        store.setLateNightHour(25)
        assertEquals(30, store.preferences.value.selectedWindowDays)
        assertEquals(21, store.preferences.value.lateNightHour)

        store.clear()
        assertTrue(store.preferences.value.actionCollectionEnabled)
        assertEquals(SignalsPreferences(), store.getPreferences())
    }
}
