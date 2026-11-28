@food_logging
Feature: Food and drink logging
  Users can log food and drinks, edit existing entries, delete and undo them,
  and filter their log timeline by type.

  Scenario: Logging, editing, deleting, and undoing a food entry
    Given onboarding is already completed
    When I open Morsel
    And I tap "Log food or drink"
    And I tap "Log food"
    And I enter "Avocado toast with eggs" into "What did you eat?"
    And I tap "Entry slot"
    And I tap "Breakfast"
    And I tap "Save"
    Then I see "Avocado toast with eggs"
    And I see "Breakfast"
    When I tap "Avocado toast with eggs"
    And I replace "Avocado toast with eggs" with "Sourdough toast with poached eggs"
    And I tap "Save"
    Then I see "Sourdough toast with poached eggs"
    When I tap "Sourdough toast with poached eggs"
    And I tap "Delete entry"
    Then I do not see "Sourdough toast with poached eggs"
    When I tap "Undo"
    Then I see "Sourdough toast with poached eggs"

  Scenario: Logging a drink and filtering the log timeline
    Given I have logged food "Lentil soup"
    When I open Morsel
    And I tap "Log food or drink"
    And I tap "Log drink"
    And I enter "Oat milk cortado" into "What did you drink?"
    And I tap "Save"
    Then I see "Lentil soup"
    And I see "Oat milk cortado"
    When I tap "Food"
    Then I see "Lentil soup"
    And I do not see "Oat milk cortado"
    When I tap "Drinks"
    Then I see "Oat milk cortado"
    And I do not see "Lentil soup"
    When I tap "All"
    Then I see "Lentil soup"
    And I see "Oat milk cortado"
