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

  Scenario: Installable flag and exclusions gate module installation
    Given a base runtime
    When I register an uninstallable module and two mutually exclusive modules
    Then installing the uninstallable module is rejected
    And installing one of two mutually exclusive modules is rejected

  Scenario: Sequence determines loading order within a dependency level
    Given a base runtime
    When I register independent modules with different sequences and a dependent module
    Then auto_install orders independent modules by sequence before the dependent module

  Scenario: Demo data stays separate from install data and loads on demand
    Given a runtime with the project addon installed
    When I load the project demo data
    Then project task and project demo rows are created

  Scenario: noupdate flags protect records during module upgrade
    Given a base runtime
    When I parse XML data with a noupdate record and upgrade the module
    Then the protected record is preserved and unprotected records are refreshed

  Scenario: Upgrade promotes an existing xmlid to noupdate
    Given a runtime with a non-noupdate module data row
    When the module upgrade declares the row noupdate
    Then the customized target is preserved and ir.model.data marks it noupdate

  Scenario: Module lifecycle hooks run around install and uninstall
    Given a base runtime
    When I register a module with pre-init, post-init and uninstall hooks
    Then hooks run in pre-init, data, post-init and uninstall order

  Scenario: Manifest and application metadata expose Odoo catalog fields
    Given a runtime with the project addon installed
    When I inspect the project manifest, module info and /web/apps entry
    Then installable, sequence, icon and demo are declared
    And /web/apps exposes the real icon URL, author, license and version

  Scenario: Enabled and disabled module states survive a restart
    Given a runtime with the project addon installed
    When I uninstall the project addon and restore the module catalog from the store
    Then the project addon stays disabled even though it is auto_install
    When I install the project addon again and restore the module catalog from the store
    Then the project addon is installed again

  Scenario: Uninstalling a module removes rows of its own models
    Given a base runtime
    When I install a module with a model, create a record and uninstall it
    Then the record of the removed model is gone after reinstall

  Scenario: Uninstall propagating ondelete across external references
    Given a module owning "x.a" and another model referencing it with set_null, cascade and restrict
    When I uninstall the module with set_null and cascade references
    Then external references are cleared or cascaded while owned rows are deleted
    And a restrict reference blocks the uninstall and leaves the module installed
