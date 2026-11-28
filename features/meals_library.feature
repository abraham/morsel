@meals
Feature: Meals library
  Users can view their logged foods ranked by frequency, favorite and name
  recurring meals, and quickly pick saved meals when logging.

  Scenario: Frequency-ranked foods can be favorited, named, and picked when logging
    Given I have logged food "Grilled salmon, brown rice, and steamed broccoli" 3 times
    And I have logged food "Avocado toast" 1 times
    When I open Morsel
    And I tap "Meals"
    Then I see "Grilled salmon, brown rice, and steamed broccoli" before "Avocado toast"
    And I see "×3"
    When I tap "Favorite Grilled salmon, brown rice, and steamed broccoli"
    And I tap "Grilled salmon, brown rice, and steamed broccoli"
    And I enter "Salmon bowl" into "Meal name (optional)"
    And I tap "Save"
    Then I see "Salmon bowl"
    When I tap "Log"
    And I tap "Log food or drink"
    And I tap "Log food"
    Then I see "Salmon bowl"
    When I tap "Salmon bowl"
    And I tap "Save"
    Then I see "Grilled salmon, brown rice, and steamed broccoli"

  Scenario: Unfavoriting an unnamed meal can be undone
    Given I have logged food "Avocado toast" 2 times
    When I open Morsel
    And I tap "Meals"
    And I tap "Favorite Avocado toast"
    And I tap "Favorites"
    Then I see "Avocado toast"
    When I tap "Remove Avocado toast from favorites"
    Then I see "No favorite meals yet"
    When I tap "Undo"
    Then I see "Avocado toast"
