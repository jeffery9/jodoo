# Web Client surface for the built-in resource calendar addon
# 1:1 correspondence with ResourceCalendarWebBddTest.java

Feature: Resource calendar Web Client surface
  As a Web Client user
  I want calendar, attendance, leave and resource views, actions and menus
  So that working hours and holidays are configurable and visible through first-class QWeb components

  Scenario: Resource addon installs views, actions and root menu
    Given a runtime with the resource addon installed
    Then list, form and search views exist for calendar, attendance, leave and resource models
    And a calendar view for leaves uses date_from as its calendar date field
    And window actions and a root menu with four entries expose those views

  Scenario: Calendar form binds the first-class QWeb weekly panel component
    Given a runtime with the resource addon installed
    Then the calendar form arch selects the resource_calendar widget
    And the addon assets include a QWeb template with a composition slot and token-only styles
