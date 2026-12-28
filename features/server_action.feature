Feature: server actions executing business code
  Server actions dispatch compiled Java handlers and model methods under the caller's environment

  Background:
    Given an IR-enabled runtime with a compiled server action handler

  Scenario: A code server action runs a registered Java handler on active records
    Given a server action "Archive" for res.partner with state "code" and code "test.archive_partner"
    And a partner "Alice"
    When I execute the server action "Archive" on "Alice"
    Then "Alice" is archived
    And the execution result is 1

  Scenario: An object server action invokes a compiled model method
    Given a server action "Confirm" for sale.order with state "object" and method "action_confirm"
    And a sale order "SO1" in state "draft"
    When I execute the server action "Confirm" on "SO1"
    Then "SO1" is in state "confirmed"

  Scenario: A formula server action evaluates a safe expression
    Given a server action "Is VIP" for res.partner with state "formula" and value "vip"
    And a VIP partner "Bob"
    When I execute the server action "Is VIP" on "Bob"
    Then the execution result is true

  Scenario: A multi server action runs its child actions in sequence
    Given a server action "Chain" with state "multi" and children "Archive" and "Flag"
    And a partner "Cara"
    When I execute the server action "Chain" on "Cara"
    Then "Cara" is archived and flagged

  Scenario: A server action returns an action descriptor for the webclient
    Given a server action "Open Partners" with state "code" and code "test.open_partners"
    When I execute the server action "Open Partners"
    Then the execution result is an act_window descriptor for res.partner

  Scenario: A compiled addon handler is published on install and withdrawn on uninstall
    Given the project addon is installed
    Then the registry exposes the server action handler "project.archive_done"
    When I uninstall the project addon
    Then executing a server action with code "project.archive_done" fails with "unknown server action handler"

  Scenario: Malformed server actions and cyclic multi chains are rejected
    When I create a server action with state "code" and blank code
    Then the operation fails with "code"
    When I create a server action with state "object" and blank method
    Then the operation fails with "method"
    When I create a server action with state "formula" and invalid value "1 +"
    Then the operation fails with "formula"
    When I link a multi server action to itself as a child
    Then the operation fails with "cycle"

  Scenario: Unsupported states and missing handlers fail without changing records
    Given a server action "Unsupported Email" with state "email"
    And a server action "Missing Handler" with state "code" and code "test.absent"
    And a partner "Dave"
    When I execute "Unsupported Email" on "Dave"
    Then the operation fails with "not supported"
    And when I execute "Missing Handler" on "Dave"
    Then the operation fails with "unknown server action handler"
    And "Dave" is not archived

  Scenario: Server action execution respects access control
    Given a restricted user without write access to res.partner
    And a server action "Archive" with state "code" and code "test.archive_partner"
    And a partner "Eve"
    When the restricted user executes "Archive" on "Eve"
    Then the operation fails with access denied
    And "Eve" is not archived

  Scenario: HTTP action run executes a server action and returns its result
    Given a server action "Archive" with state "code" and code "test.archive_partner"
    And a partner "Frank"
    When I POST /web/action/run for "Archive" on "Frank"
    Then the response is false because the handler result is not an action descriptor
    And "Frank" is archived

  Scenario: The action endpoint returns the server action descriptor and the webclient dispatches its result
    Given a server action "Archive" with state "code" and code "test.archive_partner"
    When I request GET /web/action/load for "Archive"
    Then the response carries the server action descriptor
    And the web SDK action manager runs server actions through /web/action/run

  Scenario: A code block executes conditional statements and record writes
    Given a server action "Archive VIP" with a conditional code block
    And a VIP partner "Grace"
    When I execute the server action "Archive VIP" on "Grace"
    Then "Grace" is archived
    And the execution result contains "archived"

  Scenario: A code block loops over searched records and calls built-in functions
    Given a server action "Escalate" with a for-loop code block
    And two partners "Heidi" and "Ivan" with vip false
    When I execute the server action "Escalate" on "Heidi"
    Then both partners are vip
    And the execution result is 2

  Scenario: A code block returns an action descriptor for the webclient
    Given a server action "Open" with a code block returning an action descriptor
    When I execute the server action "Open"
    Then the return value is an act_window descriptor for res.partner

  Scenario: Malformed code blocks are rejected and runtime errors leave records unchanged
    When I create a server action with code block "if record:"
    Then the operation fails with "server action code"
    When I create a server action with code block "return unknown_name"
    Then the operation fails with "server action code"
    Given a server action "Bad Code" with a failing code block
    And a partner "Judy"
    When I execute "Bad Code" on "Judy"
    Then the operation fails with "has no method"
    And "Judy" is not archived

  Scenario: A code block obeys the caller's access control
    Given a restricted user without write access to res.partner
    And a server action "Archive Code" with code block "records.write({'active': False})"
    And a partner "Karl"
    When the restricted user executes "Archive Code" on "Karl"
    Then the operation fails with access denied
    And "Karl" is not archived

  Scenario: HTTP action run executes an authored code block
    Given a server action "Archive Code" with a code block returning the active count
    And a partner "Liam"
    When I POST /web/action/run for "Archive Code" on "Liam"
    Then the response is false because the handler result is not an action descriptor
    And "Liam" is archived

  Scenario: HTTP action run returns a cleaned act_window descriptor
    Given a server action "Open Partners" with state "code" and code "test.open_partners"
    When I POST /web/action/run for "Open Partners" with uid 1
    Then the response is a cleaned act_window descriptor with defaults and no envelope
