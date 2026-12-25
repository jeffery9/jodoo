Feature: ir.ui.menu
  Menus form an ordered hierarchy with reference actions and XML-IDs

  Background:
    Given an IR-enabled runtime

  Scenario: complete_name computes the ancestor path
    Given an application menu "Sales" with no parent
    And a child menu "Orders" under "Sales"
    When I read the complete_name of "Orders"
    Then it is "Sales / Orders"

  Scenario: load_menus returns the active tree with app_id and action
    Given an application menu "Sales" with no parent
    And a child menu "Orders" under "Sales" bound to an act_window action
    And an inactive menu "Archived" under "Sales"
    When I load the menus
    Then the root has child "Sales"
    And "Orders" has app_id "Sales" and an act_window action
    And "Archived" is absent

  Scenario: Parent cycle and invalid reference action are rejected
    Given an application menu "Sales" with no parent
    And a child menu "Orders" under "Sales"
    When I set "Sales" parent to "Orders"
    Then the operation fails with "cyclic"
    And when I bind a menu to a missing action reference
    Then the operation fails with "reference"

  Scenario: Parent menu deletion is restricted
    Given an application menu "Sales" with no parent
    And a child menu "Orders" under "Sales"
    When I unlink "Sales"
    Then the operation fails with "restricted"

  Scenario: res.groups visibility filters the menu tree and web_icon_data is exposed
    Given a res-enabled runtime with a group-restricted menu hierarchy and web_icon_data
    When I load menus as a user in the allowed group
    Then the restricted menu and its children are visible with web_icon_data
    When I load menus as a user without the group
    Then the restricted menu and its children are hidden while public menus stay visible
    When I load menus as superuser
    Then every menu is visible
