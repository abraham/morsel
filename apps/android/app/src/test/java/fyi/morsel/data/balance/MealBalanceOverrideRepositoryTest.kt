package fyi.morsel.data.balance

import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MealBalanceOverrideRepositoryTest {
    private val clock = MutableClock(Instant.parse("2026-11-23T12:00:00Z"), ZoneOffset.UTC)

    @Test
    fun itemOverrides_validateDescriptionHashAndPreventAiFromOverwritingUserOverride() = runTest {
        val dao = FakeMealBalanceDao()
        val repo = MealBalanceOverrideRepository(dao, RecordingTransactionRunner(), clock)

        val userSpan = ParsedFoodSpan(
            startIndex = 0,
            endIndex = 5,
            text = "Toast",
            normalizedPhrase = "toast",
            categories = listOf(PlateCategory.WHOLE_GRAINS),
            source = ParseSource.USER_OVERRIDE
        )
        assertTrue(
            repo.saveLoggedItemOverride(
                itemId = 10L,
                description = "Toast",
                spans = listOf(userSpan),
                source = ParseSource.USER_OVERRIDE
            )
        )

        // Matching description resolves the override.
        val stored = repo.observeOverrides().first()
        val active = stored.forLoggedItems(mapOf(10L to "Toast"))
        assertEquals(ParseSource.USER_OVERRIDE, active.itemOverrides[10L]?.source)

        // Editing the description invalidates stale cached overrides automatically via SHA-256 hash.
        val stale = stored.forLoggedItems(mapOf(10L to "Toast with jam"))
        assertTrue(stale.itemOverrides.isEmpty())

        // ON_DEVICE_AI must never overwrite an active USER_OVERRIDE for the same description.
        val aiSpan = userSpan.copy(categories = listOf(PlateCategory.REFINED_GRAINS), source = ParseSource.ON_DEVICE_AI)
        assertFalse(
            repo.saveLoggedItemOverride(
                itemId = 10L,
                description = "Toast",
                spans = listOf(aiSpan),
                source = ParseSource.ON_DEVICE_AI
            )
        )
        val afterAiAttempt = repo.observeOverrides().first().forLoggedItems(mapOf(10L to "Toast"))
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), afterAiAttempt.itemOverrides[10L]?.spans?.single()?.categories)

        // Clearing removes the override.
        repo.clearLoggedItemOverride(10L)
        assertTrue(repo.observeOverrides().first().loggedItemOverrides.isEmpty())
    }

    @Test
    fun phraseOverrides_persistIgnoreDeleteAndRestoreCleanly() = runTest {
        val dao = FakeMealBalanceDao()
        val repo = MealBalanceOverrideRepository(dao, RecordingTransactionRunner(), clock)

        repo.savePhraseOverride("Sourdough toast", listOf(PlateCategory.WHOLE_GRAINS))
        repo.savePhraseOverride("Hot sauce", emptyList())

        val snapshot = repo.observeOverrides().first()
        assertEquals(2, snapshot.phraseOverrides.size)
        val phraseMap = snapshot.phraseOnly().phraseOverrides
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), phraseMap["sourdough toast"])
        assertEquals(emptyList<PlateCategory>(), phraseMap["hot sauce"])

        val toastRule = snapshot.phraseOverrides.first { it.normalizedPhrase == "sourdough toast" }
        repo.deletePhraseOverride("sourdough toast")
        assertEquals(1, repo.observeOverrides().first().phraseOverrides.size)

        repo.restorePhraseOverride(toastRule)
        assertEquals(2, repo.observeOverrides().first().phraseOverrides.size)
    }
}
