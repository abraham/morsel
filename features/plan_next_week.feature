@plan_next_week
Feature: Weekly meal planning
  Users can plan meals for the coming week, reuse saved favorite meals across
  days, and save their week plan to the log or shopping list.

  Scenario: Planning a week using a favorite meal adds planned meals to the log
    Given onboarding is already completed
    And I have a favorite meal "Weekday oats" for "Oatmeal with berries"
    When I open Morsel
    And I tap "Log food or drink"
    And I tap "Plan next week"
    And I tap the first "Tap to plan"
    Then I see "Weekday oats"
    When I tap "Weekday oats"
    And I tap "Done"
    Then I see "Oatmeal with berries"
    When I tap "Save (1)"
    Then I see "Meal planned"
    And I see "Oatmeal with berries"

  Scenario: Repeating a planned meal across weekdays and building the shopping list
    Given onboarding is already completed
    When I open Morsel
    And I tap "Log food or drink"
    And I tap "Plan next week"
    And I tap the first "Tap to plan"
    And I enter "Greek yogurt and blueberries" into "What are you planning to eat?"
    And I tap "Weekdays"
    And I tap "Done"
    And I tap "Save & build shopping list"
    Then I see "Shopping list"
    And I see "Greek yogurt"
    And I see "Blueberries"
