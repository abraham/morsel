package fyi.morsel.ui.cucumber

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import kotlinx.coroutines.runBlocking

/**
 * Generic, reusable Cucumber step definitions for app lifecycle, seeding, UI interaction, and
 * visibility assertions across all shared feature files.
 */
class CommonSteps(private val harness: CucumberComposeHarness) {
    @Given("a fresh installation of Morsel")
    fun aFreshInstallationOfMorsel() {
        // Fresh in-memory database and preferences are created per scenario in @Before.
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
        val node = findByLabel(label)
        runCatching { node.performScrollTo() }
        node.performClick()
        harness.composeRule.waitForIdle()
    }

    @When("I enter {string} into {string}")
    fun iEnterInto(text: String, fieldLabel: String) {
        val node = findByLabel(fieldLabel)
        runCatching { node.performScrollTo() }
        node.performTextInput(text)
        harness.composeRule.waitForIdle()
    }

    @Then("I see {string}")
    fun iSee(label: String) {
        findByLabel(label).assertIsDisplayed()
    }

    @Then("I do not see {string}")
    fun iDoNotSee(label: String) {
        harness.composeRule.onNode(hasText(label) or hasContentDescription(label)).assertDoesNotExist()
    }

    private fun findByLabel(label: String) = harness.composeRule.onNode(hasText(label) or hasContentDescription(label))
}
