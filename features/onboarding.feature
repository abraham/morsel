@onboarding
Feature: First-time onboarding
  New users are introduced to Morsel's privacy model, meal balance highlights,
  and optional meal reminders before entering their food log.

  Scenario: Completing onboarding opens the food log and does not reappear
    Given a fresh installation of Morsel
    When I open Morsel
    Then I see "A calm, private food journal"
    When I tap "Next"
    Then I see "Balance your plate, gently"
    When I tap "Next"
    Then I see "Gentle meal reminders"
    When I tap "Next"
    Then I see "You’re ready to begin"
    When I tap "Go to my log"
    Then I see "Nothing logged yet"
    When I reopen Morsel
    Then I see "Nothing logged yet"

  Scenario: Skipping onboarding opens the food log immediately
    Given a fresh installation of Morsel
    When I open Morsel
    Then I see "A calm, private food journal"
    When I tap "Skip"
    Then I see "Nothing logged yet"
    When I reopen Morsel
    Then I see "Nothing logged yet"

  Scenario: Existing users bypass onboarding on launch
    Given I have logged food "Oatmeal with berries"
    When I open Morsel
    Then I see "Oatmeal with berries"
