# Base addon system settings UI: a Settings top app and primary views, window
# actions and menus over res.config.settings and the ir.* infrastructure
# models. The addon owns no models or access rules; it only contributes UI data
# over the built-in ir.* and res.* meta models.

Feature: System settings application

  Scenario: Base addon installs the Settings app with ir views, actions and nested menus
    Given the base addon package is installed with its data files and web
    When I load the settings views, window actions and nested menus and uninstall the resource and base addons
    Then primary list, form and search views for res.config.settings and the ir.* models resolve with real fields
    And the Settings root menu is a top-level application with General Settings and ir action menu groups
    And uninstalling base is rejected while the auto-installed resource addon depends on it
    And uninstalling the base addon withdraws the settings views, actions and menus

  Scenario: Settings views expose field metadata and stored ir records are queryable
    Given system parameter, sequence, mail server, asset and module category records
    When I load the settings views metadata and search stored ir records through the web client
    Then the settings views expose selections, comodels and field metadata for the ir models
    And stored parameter, sequence, mail server, asset and category search results match the settings views
