Feature: Odoo-like JavaScript modularization
  As a jodoo application author
  I want predictable module namespaces, async dependency resolution and ES-module bundles
  So that addons can extend the webclient without fragile script ordering or npm tooling

  Scenario: AMD loader resolves async dependencies with graph diagnostics and per-module error isolation
    Given an Odoo-style AMD module registry with addon-scoped names
    When modules are defined with asynchronous factories and resolved via requireAsync
    Then dependencies resolve in deterministic order with bounded depth
    And duplicate definitions are ignored, while unknown dependencies, unloaded modules and cycles are classified with module names
    And a failing factory is isolated to its module and can be undefined and retried

  Scenario: The module loader keeps one page-lifetime binder and dispatches module-started after storage
    Given the Odoo-style AMD module loader source
    When the loader script is evaluated more than once in the same page
    Then odoo.define and odoo.loader keep one identity and duplicate definitions are ignored
    And module-started fires with moduleName and module only after the loaded map is stored
    And load failures are classified as failed, missing, cycle or unloaded

  Scenario: Ordered patches keep prototype properties non-enumerable and replay on unpatch
    Given layered patches on a class prototype and plain object
    When an earlier patch layer is reverted
    Then remaining patches replay against the once-recorded original descriptor
    And prototype patch properties stay non-enumerable while addon teardown restores the base

  Scenario: Module manifest validation and addon patch teardown are deterministic
    Given a validated module manifest derived from the installed addon asset order
    When an addon is disabled or uninstalled
    Then its patches revert in reverse order across every target and other addons keep their patches
    And the manifest rejects duplicates, unknown dependencies and cycles

  Scenario: Deterministic ES-module bundles bridge legacy AMD modules
    Given the pure-JDK asset bundler resolving installed addon dependencies
    When it generates named ES-module bundles
    Then the bundles are byte-for-byte deterministic with native import/export syntax
    And dynamic imports are restricted to declared bundle names
    And an AMD-to-ESM bridge keeps legacy odoo.define modules usable

  Scenario: Generated ES-module bundles are persisted as ir.attachment and loaded over HTTP
    Given generated ES-module bundles
    When I request /web/bootstrap and load their URLs
    Then each bundle is persisted as a public ir.attachment and loaded over HTTP from /web/content/<id> with immutable cache headers
