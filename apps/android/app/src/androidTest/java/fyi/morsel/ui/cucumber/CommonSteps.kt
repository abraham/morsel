package fyi.morsel.ui.cucumber

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.onboarding.OnboardingPreferences
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue

/**
 * Generic, reusable Cucumber step definitions for app lifecycle, seeding, UI interaction, and
 * visibility assertions across all shared feature files.
 */
class CommonSteps(private val harness: CucumberComposeHarness) {
    @Given("a fresh installation of Morsel")
    fun aFreshInstallationOfMorsel() {
        // Fresh in-memory database and preferences are created per scenario in @Before.
    }

    @Given("onboarding is already completed")
    fun onboardingIsAlreadyCompleted() {
        runBlocking {
            harness.onboardingPreferencesStore.markCompleted(
                version = OnboardingPreferences.CURRENT_ONBOARDING_VERSION,
                completedAtEpochMillis = harness.clock.millis()
            )
        }
    }

    @Given("I have logged food {string}")
    fun iHaveLoggedFood(description: String) {
        runBlocking {
            harness.entryRepository.createEntry(
                slot = EntrySlot.BREAKFAST,
                consumedAt = harness.clock.instant(),
                items = listOf(NewItemInput(type = ItemType.FOOD, description = description)),
                zoneId = harness.zoneId
            )
        }
    }

    @Given("I have logged food {string} {int} times")
    fun iHaveLoggedFoodTimes(description: String, count: Int) {
        runBlocking {
            for (dayOffset in 1..count) {
                harness.entryRepository.createEntry(
                    slot = EntrySlot.LUNCH,
                    consumedAt = harness.clock.instant().minus(dayOffset.toLong(), ChronoUnit.DAYS),
                    items = listOf(NewItemInput(type = ItemType.FOOD, description = description)),
                    zoneId = harness.zoneId
                )
            }
        }
    }

    @Given("I have a favorite meal {string} for {string}")
    fun iHaveAFavoriteMealFor(name: String, description: String) {
        runBlocking {
            harness.savedMealRepository.saveMeal(
                name = name,
                description = description,
                isFavorite = true,
                defaultSlot = EntrySlot.BREAKFAST
            )
        }
    }

    @When("I open Morsel")
    fun iOpenMorsel() {
        harness.launchApp()
    }

    @When("I reopen Morsel")
    fun iReopenMorsel() {
        harness.launchApp()
    }

    @When("I tap {string}")
    fun iTap(label: String) {
        val (node, matchedByText) = waitAndFindClickableByLabel(label)
        runCatching { node.performScrollTo() }
        // Click the exact text node when the clickable target matched by visible text so tapping
        // a card's meal title hits the title itself rather than a hint row near the card's center.
        val unmergedTextNodes = if (matchedByText) {
            harness.composeRule.onAllNodes(hasText(label), useUnmergedTree = true).fetchSemanticsNodes()
        } else {
            emptyList()
        }
        if (unmergedTextNodes.size == 1) {
            harness.composeRule.onNode(hasText(label), useUnmergedTree = true).performClick()
        } else {
            node.performClick()
        }
        harness.composeRule.waitForIdle()
    }

    @When("I tap the first {string}")
    fun iTapTheFirst(label: String) {
        val textMatcher = hasText(label)
        val combinedMatcher = textMatcher or hasContentDescription(label)
        harness.composeRule.waitUntil(WAIT_TIMEOUT_MS) {
            harness.composeRule.onAllNodes(combinedMatcher).fetchSemanticsNodes().isNotEmpty()
        }
        val textNodes = harness.composeRule.onAllNodes(textMatcher).fetchSemanticsNodes()
        val matcher: SemanticsMatcher = if (textNodes.isNotEmpty()) textMatcher else hasContentDescription(label)
        val firstNode = harness.composeRule.onAllNodes(matcher).onFirst()
        runCatching { firstNode.performScrollTo() }
        firstNode.performClick()
        harness.composeRule.waitForIdle()
    }

    @When("I enter {string} into {string}")
    fun iEnterInto(text: String, fieldLabel: String) {
        val node = waitAndFindEditableByLabel(fieldLabel)
        runCatching { node.performScrollTo() }
        node.performTextInput(text)
        harness.composeRule.waitForIdle()
    }

    @When("I replace {string} with {string}")
    fun iReplaceWith(fieldLabel: String, text: String) {
        val node = waitAndFindEditableByLabel(fieldLabel)
        runCatching { node.performScrollTo() }
        node.performTextReplacement(text)
        harness.composeRule.waitForIdle()
    }

    @Then("I see {string}")
    fun iSee(label: String) {
        val textMatcher = hasText(label)
        val combinedMatcher = textMatcher or hasContentDescription(label)
        if (harness.composeRule.onAllNodes(combinedMatcher).fetchSemanticsNodes().isEmpty()) {
            // Scroll lazy lists if the target card sits below the current viewport.
            runCatching {
                harness.composeRule.onAllNodes(hasScrollToNodeAction()).onFirst()
                    .performScrollToNode(combinedMatcher)
            }
        }
        harness.composeRule.waitUntil(WAIT_TIMEOUT_MS) {
            harness.composeRule.onAllNodes(combinedMatcher).fetchSemanticsNodes().isNotEmpty()
        }
        val targetMatcher: SemanticsMatcher =
            if (harness.composeRule.onAllNodes(textMatcher).fetchSemanticsNodes().isNotEmpty()) {
                textMatcher
            } else {
                hasContentDescription(label)
            }
        val firstNode = harness.composeRule.onAllNodes(targetMatcher).onFirst()
        runCatching { firstNode.performScrollTo() }
        firstNode.assertIsDisplayed()
    }

    @Then("I see {string} before {string}")
    fun iSeeBefore(firstLabel: String, secondLabel: String) {
        val firstNode = waitAndFindByLabel(firstLabel).assertIsDisplayed().fetchSemanticsNode()
        val secondNode = waitAndFindByLabel(secondLabel).assertIsDisplayed().fetchSemanticsNode()
        assertTrue(
            "Expected '$firstLabel' (top=${firstNode.boundsInRoot.top}) to appear before " +
                "'$secondLabel' (top=${secondNode.boundsInRoot.top})",
            firstNode.boundsInRoot.top < secondNode.boundsInRoot.top
        )
    }

    @Then("I do not see {string}")
    fun iDoNotSee(label: String) {
        val matcher = hasText(label) or hasContentDescription(label)
        harness.composeRule.waitUntil(WAIT_TIMEOUT_MS) {
            harness.composeRule.onAllNodes(matcher).fetchSemanticsNodes().isEmpty()
        }
        harness.composeRule.onNode(matcher).assertDoesNotExist()
    }

    private fun waitAndFindByLabel(label: String): SemanticsNodeInteraction {
        val textMatcher = hasText(label)
        val combinedMatcher = textMatcher or hasContentDescription(label)
        harness.composeRule.waitUntil(WAIT_TIMEOUT_MS) {
            harness.composeRule.onAllNodes(combinedMatcher).fetchSemanticsNodes().isNotEmpty()
        }
        // Prefer an exact visible text match when present so buttons like "Food" do not collide
        // with unrelated cards whose accessibility descriptions also contain the word "Food".
        val targetMatcher: SemanticsMatcher =
            if (harness.composeRule.onAllNodes(textMatcher).fetchSemanticsNodes().isNotEmpty()) {
                textMatcher
            } else {
                hasContentDescription(label)
            }
        return harness.composeRule.onNode(targetMatcher)
    }

    private fun waitAndFindClickableByLabel(label: String): Pair<SemanticsNodeInteraction, Boolean> {
        val textMatcher = hasText(label)
        val cdMatcher = hasContentDescription(label)
        val combinedMatcher = textMatcher or cdMatcher
        harness.composeRule.waitUntil(WAIT_TIMEOUT_MS) {
            harness.composeRule.onAllNodes(combinedMatcher).fetchSemanticsNodes().isNotEmpty()
        }
        val clickableText = textMatcher and hasClickAction()
        val clickableCd = cdMatcher and hasClickAction()
        return when {
            harness.composeRule.onAllNodes(clickableText).fetchSemanticsNodes().isNotEmpty() ->
                harness.composeRule.onNode(clickableText) to true

            harness.composeRule.onAllNodes(clickableCd).fetchSemanticsNodes().isNotEmpty() ->
                harness.composeRule.onNode(clickableCd) to false

            harness.composeRule.onAllNodes(textMatcher).fetchSemanticsNodes().isNotEmpty() ->
                harness.composeRule.onNode(textMatcher) to true

            else -> harness.composeRule.onNode(cdMatcher) to false
        }
    }

    private fun waitAndFindEditableByLabel(label: String): SemanticsNodeInteraction {
        val matcher = (hasText(label) or hasContentDescription(label)) and hasSetTextAction()
        harness.composeRule.waitUntil(WAIT_TIMEOUT_MS) {
            harness.composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        return harness.composeRule.onNode(matcher)
    }

    private companion object {
        const val WAIT_TIMEOUT_MS = 5_000L
    }
}
