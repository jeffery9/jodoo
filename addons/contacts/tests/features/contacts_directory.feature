# Contacts addon UI: views, actions, menus and directory components over
# res.partner and its related res.* reference, bank, country, company and user
# models. The addon owns no models or access rules; it only contributes UI data
# and browser assets over the built-in res.* meta-model.

Feature: Contacts directory

  Scenario: Contacts addon installs partner and related model views, client action, menus and assets
    Given the contacts addon package is installed with its data files and web
    When I load the contacts views, window and client actions, menus and declared addon assets
    Then the partner kanban view selects the partner board renderer and list, form and search views cover res.partner and its related models
    And the contacts directory client action and nested contacts menus resolve
    And declared CSS and JavaScript assets are served while tests and traversal paths return 404
    And uninstalling the contacts addon withdraws its views, actions and menus

  Scenario: Partner views expose stored contact fields and directory models resolve
    Given country, state, company, tag, industry, bank and partner records
    When I load the partner directory views and search stored contacts through the web client
    Then the partner views expose selection labels and real fields for list, form, search and kanban
    And stored partner, tag, industry, bank and country search results match the contacts directory
