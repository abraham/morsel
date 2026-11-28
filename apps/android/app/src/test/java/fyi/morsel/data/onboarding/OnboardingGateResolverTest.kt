package fyi.morsel.data.onboarding

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingGateResolverTest {
    private val fixedInstant = Instant.parse("2026-11-23T23:30:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    @Test
    fun freshInstallWithNoUserData_resolvesToShowOnboardingAndCachesResult() = runTest {
        val store = InMemoryOnboardingPreferencesStore()
        var dbChecks = 0
        val resolver = OnboardingGateResolver(
            preferencesStore = store,
            hasExistingUserData = {
                dbChecks += 1
                false
            },
            clock = fixedClock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        assertEquals(OnboardingGateState.CHECKING, resolver.state.value)
        assertEquals(OnboardingGateState.SHOW_ONBOARDING, resolver.resolve())
        assertEquals(OnboardingGateState.SHOW_ONBOARDING, resolver.state.value)
        assertFalse(store.getPreferences().isCompleted)

        // Second call reuses resolved state without re-querying.
        assertEquals(OnboardingGateState.SHOW_ONBOARDING, resolver.resolve())
        assertEquals(1, dbChecks)
    }

    @Test
    fun returningCompletedUser_resolvesImmediatelyWithZeroDatabaseQueries() = runTest {
        val store = InMemoryOnboardingPreferencesStore(
            OnboardingPreferences(
                completedVersion = OnboardingPreferences.CURRENT_ONBOARDING_VERSION,
                completedAtEpochMillis = fixedInstant.toEpochMilli()
            )
        )
        var dbChecks = 0
        val resolver = OnboardingGateResolver(
            preferencesStore = store,
            hasExistingUserData = {
                dbChecks += 1
                false
            },
            clock = fixedClock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        assertEquals(OnboardingGateState.COMPLETED, resolver.resolve())
        assertEquals(0, dbChecks)
    }

    @Test
    fun upgradingUserWithExistingData_autoMarksCompletedAndSkipsOnboarding() = runTest {
        val store = InMemoryOnboardingPreferencesStore()
        val resolver = OnboardingGateResolver(
            preferencesStore = store,
            hasExistingUserData = { true },
            clock = fixedClock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        assertEquals(OnboardingGateState.COMPLETED, resolver.resolve())
        val prefs = store.getPreferences()
        assertTrue(prefs.isCompleted)
        assertEquals(fixedInstant.toEpochMilli(), prefs.completedAtEpochMillis)
    }

    @Test
    fun resetAfterCompletion_clearsPreferencesAndReResolvesToShowOnboarding() = runTest {
        val store = InMemoryOnboardingPreferencesStore()
        var hasData = true
        val resolver = OnboardingGateResolver(
            preferencesStore = store,
            hasExistingUserData = { hasData },
            clock = fixedClock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        assertEquals(OnboardingGateState.COMPLETED, resolver.resolve())
        assertTrue(store.getPreferences().isCompleted)

        hasData = false
        resolver.reset()
        assertEquals(OnboardingGateState.CHECKING, resolver.state.value)
        assertFalse(store.getPreferences().isCompleted)

        assertEquals(OnboardingGateState.SHOW_ONBOARDING, resolver.resolve())
    }

    @Test
    fun markCompleted_updatesStateAndPersistsTimestamp() = runTest {
        val store = InMemoryOnboardingPreferencesStore()
        val resolver = OnboardingGateResolver(
            preferencesStore = store,
            hasExistingUserData = { false },
            clock = fixedClock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        assertEquals(OnboardingGateState.SHOW_ONBOARDING, resolver.resolve())
        assertEquals(OnboardingGateState.COMPLETED, resolver.markCompleted())
        assertEquals(OnboardingGateState.COMPLETED, resolver.state.value)
        assertEquals(fixedInstant.toEpochMilli(), store.getPreferences().completedAtEpochMillis)
    }

    @Test
    fun cancellationDuringExistingDataCheck_propagatesWithoutAdvancingGateState() = runTest {
        val store = InMemoryOnboardingPreferencesStore()
        val resolver = OnboardingGateResolver(
            preferencesStore = store,
            hasExistingUserData = { throw CancellationException("cancelled") },
            clock = fixedClock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val job = launch { resolver.resolve() }
        advanceUntilIdle()
        assertTrue(job.isCancelled)
        assertEquals(OnboardingGateState.CHECKING, resolver.state.value)
    }
}
