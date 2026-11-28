@planning @shopping
Feature: Meal planning and shopping list
  Users can plan upcoming meals, view and check off generated grocery items
  on their shopping list, add trip items, and log planned meals in one tap.

  Scenario: Planning a meal populates the shopping list and can be logged as planned
    Given onboarding is already completed
    When I open Morsel
    And I tap "Log food or drink"
    And I tap "Plan meal"
    And I enter "Greek yogurt and blueberries" into "What are you planning to eat?"
    And I tap "Save"
    Then I see "Planned"
    And I see "Greek yogurt and blueberries"
    When I tap "Shopping"
    Then I see "Greek yogurt"
    And I see "Blueberries"
    When I tap "Greek yogurt"
    Then I see "Checked (1)"
    When I tap "Log"
    And I tap "Log planned Breakfast"
    Then I see "Greek yogurt and blueberries"
    And I do not see "Planned"

  Scenario: Adding a manual item to the shopping list
    Given onboarding is already completed
    When I open Morsel
    And I tap "Shopping"
    And I enter "Paper towels" into "Add item for this trip…"
    And I tap "Add item"
    Then I see "Paper towels"
