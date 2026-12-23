Feature: Odoo-style business modules
  Modules install on demand in dependency order and clean up their declared data on uninstall

  Background:
    Given a base runtime

  Scenario: Install and uninstall a module
    Given module "mrp" with a model "x.workorder" and field "x_code"
    When I install module "mrp"
    Then the module "mrp" is installed
    And the model "x.workorder" has field "x_code" of type "char"
    When I uninstall module "mrp"
    Then the module "mrp" is not installed
    And the model "x.workorder" is no longer available

  Scenario: Dependency topology publishes a single generation
    Given module "mrp_base" with a model "x.workorder" and field "x_code"
    And module "mrp_ext" depends on "mrp_base" and extends "x.workorder" with field "x_note"
    When I install module "mrp_ext"
    Then the generation is 2
    And the model "x.workorder" has field "x_code" of type "char"
    And the model "x.workorder" has field "x_note" of type "char"

  Scenario: Reject a missing dependency without changing the generation
    Given module "mrp_ext" depends on "mrp_base" and extends "x.workorder" with field "x_note"
    When I attempt to install module "mrp_ext"
    Then the operation fails with "missing dependency"
    And the generation is 1
