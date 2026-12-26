# R43 addon incremental model definition: an addon extends an existing core
# model with fields, overrides inherited methods with invokeSuper, and withdraws
# only its own delta on uninstall. No generated model Java classes are involved.

Feature: Addon incremental model definition
  As an addon author extending a core model
  I want an _inherit-style extension declaration and method overrides
  So that foreign models gain fields and behaviour through the ordinary module lifecycle

  Scenario: An addon adds a field to an existing core model
    Given a registered extension addon that declares a field on res.partner
    When the addon is installed through ModuleManager
    Then the composed partner model exposes the field and reads and writes it under the caller's ACL

  Scenario: An addon overrides an inherited base method with invokeSuper
    Given the installed extension addon with a method layer on res.partner
    When the inherited method is invoked through the composed registry
    Then the outermost addon layer delegates to the base layer and decorates its result

  Scenario: Uninstall withdraws the extension delta
    Given an installed extension addon with a field, a method layer and a partner record
    When the addon is uninstalled
    Then the field, method layer and addon module metadata are withdrawn while the partner record survives
    And a fresh generation is published without the addon delta

  Scenario: Declared model-level and record-level method kinds govern dispatch
    Given an installed extension addon declaring both method kinds
    When the methods are called through Env, JSON-RPC, the webclient protocol and addon controller routes
    Then model methods dispatch once with an empty recordset and no self field reads
    And record methods receive the caller ids, reject an empty recordset and preserve the kind through invokeSuper
