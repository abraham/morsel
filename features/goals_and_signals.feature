@goals @signals
Feature: Goals and signals
  Users can create and pin habit goals from Settings and view calm,
  on-device Signals summaries derived from their logged entries.

  Scenario: Creating and pinning a goal shows its progress on the log
    Given onboarding is already completed
    When I open Morsel
    And I tap "Settings"
    And I tap "Goals"
    And I tap "Create goal"
    And I enter "Eat out at most twice per week" into "Quick input (optional)"
    And I tap "Parse goal phrase"
    And I tap "Pin progress chip to Log"
    And I tap "Save"
    Then I see "Eat out at most twice per week"
    And I see "On track"
    When I tap "Back"
    And I tap "Back"
    Then I see "Eat out at most twice per week: 0/2"

  Scenario: Signals summarizes logged entries privately on device
    Given I have logged food "Oatmeal with berries" 3 times
    When I open Morsel
    And I tap "Settings"
    And I tap "Signals"
    Then I see "Meal timing consistency"
    And I see "Logging rhythm"
