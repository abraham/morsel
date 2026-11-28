package fyi.morsel.data.onboarding

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingPreferencesStoreTest {
    @Test
    fun defaultsToIncompleteAndPersistsVersionAndTimestampAcrossMarkAndClear() = runTest {
        val store = InMemoryOnboardingPreferencesStore()

        val initial = store.getPreferences()
        assertEquals(0, initial.completedVersion)
        assertNull(initial.completedAtEpochMillis)
        assertFalse(initial.isCompleted)

        val completed = store.markCompleted(
            version = OnboardingPreferences.CURRENT_ONBOARDING_VERSION,
            completedAtEpochMillis = 1_763_940_000_000L
        )
        assertEquals(OnboardingPreferences.CURRENT_ONBOARDING_VERSION, completed.completedVersion)
        assertEquals(1_763_940_000_000L, completed.completedAtEpochMillis)
        assertTrue(completed.isCompleted)
        assertEquals(completed, store.preferences.value)

        // Lower version never downgrades an already-completed version.
        val nonDowngraded = store.markCompleted(version = 0, completedAtEpochMillis = 1_763_940_100_000L)
        assertEquals(OnboardingPreferences.CURRENT_ONBOARDING_VERSION, nonDowngraded.completedVersion)
        assertTrue(nonDowngraded.isCompleted)

        val cleared = store.clear()
        assertEquals(0, cleared.completedVersion)
        assertNull(cleared.completedAtEpochMillis)
        assertFalse(cleared.isCompleted)
        assertEquals(cleared, store.getPreferences())
    }
}
