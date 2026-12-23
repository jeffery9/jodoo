Feature: ir.module* module catalog metadata
  Odoo exposes installed and available business modules through ir.module.category,
  ir.module.module, ir.module.module.dependency and ir.module.module.exclusion.
  These records mirror the ModuleManager catalog and drive install/uninstall/upgrade.

  Scenario: ir.module* models are declared and projected into ir.model
    Given an IR-enabled runtime with a ModuleManager
    Then ir.module.category, ir.module.module, ir.module.module.dependency and ir.module.module.exclusion are registered
    And each ir.module* model has an ir.model row

  Scenario: Module categories form a hierarchy and reject parent cycles
    Given an IR-enabled runtime with a ModuleManager
    When I create a parent category and a child category
    Then child_ids of the parent contains the child
    And setting the parent as a child of its own descendant is rejected

  Scenario: Category xml_id is derived from ir.model.data
    Given an IR-enabled runtime with a ModuleManager
    When I register base.module_category_sales for a category and refresh xml ids
    Then the category xml_id is base.module_category_sales

  Scenario: Registering a manifest projects ir.module.module rows
    Given an IR-enabled runtime with a ModuleManager
    When I register a module mrp with depends base_setup and summary Manufacturing
    Then an ir.module.module row for mrp exists with state uninstalled and summary Manufacturing
    And an ir.module.module.dependency row for base_setup exists with state unknown

  Scenario: Dependency rows carry depend_id and state derived from the target module
    Given an IR-enabled runtime with a ModuleManager
    When I register modules base_setup and mrp depending on base_setup
    Then the mrp dependency row points to base_setup with state uninstalled
    And installing mrp changes the dependency state to installed

  Scenario: Exclusion rows carry exclusion_id and state derived from the excluded module
    Given an IR-enabled runtime with a ModuleManager
    When I register modules a and b where a excludes b
    Then the a exclusion row points to b with state uninstalled
    And installing b changes the exclusion state to installed

  Scenario: Pending state buttons do not change installation
    Given an IR-enabled runtime with a ModuleManager and a registered module mrp
    When I call button_install, button_upgrade and button_uninstall on mrp
    Then the module state becomes to install, to upgrade and to remove in turn
    And mrp is not installed in the ModuleManager

  Scenario: button_immediate_install installs the module and refreshes state
    Given an IR-enabled runtime with a ModuleManager and a registered module mrp
    When I call button_immediate_install on mrp
    Then mrp is installed in the ModuleManager
    And its ir.module.module state is installed

  Scenario: button_immediate_uninstall refuses when installed dependents exist
    Given an IR-enabled runtime with installed modules base_setup and mrp depending on base_setup
    When I call button_immediate_uninstall on base_setup
    Then uninstall is rejected and base_setup remains installed

  Scenario: button_immediate_upgrade keeps the installed state
    Given an IR-enabled runtime with an installed module mrp
    When I call button_immediate_upgrade on mrp
    Then the module state stays installed and mrp remains installed

  Scenario: all_dependencies returns the transitive direct-dependency map
    Given an IR-enabled runtime with a registered chain a depends on b depends on c
    When I call all_dependencies for a
    Then the result maps a to b, b to c and c to nothing

  Scenario: /admin and /jsonrpc expose ir.module* rows
    Given an IR-enabled RPC server with a registered module mrp
    When I request get_ir_models on /admin and search_read on ir.module.module
    Then both responses contain ir.module.module and mrp

  Scenario: ir.module.module rejects duplicate names and invalid states
    Given an IR-enabled runtime with a ModuleManager
    When I create two ir.module.module rows named mrp or one with state bogus
    Then both writes are rejected

  Scenario: ir.module* declarations survive meta_reload
    Given a meta-enabled runtime with IR and ModuleManager
    When I sync meta models and reload declarations
    Then ir.module.category and ir.module.module are still registered

  Scenario: Uninstallable modules project state and Odoo catalog fields
    Given an IR-enabled runtime with a ModuleManager
    When I register an uninstallable module with a sequence and icon
    Then the ir.module.module row carries state uninstallable, sequence and icon
