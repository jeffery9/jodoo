Feature: ir.actions family
  Action records describe window, URL, client, server, report and close actions

  Background:
    Given an IR-enabled runtime

  Scenario: act_window views obey view_ids precedence over view_mode
    Given a form view "F1" for res.partner
    And a search view "S1" for res.partner
    And an act_window action "A1" for res.partner with view_mode "list,form"
    And an act_window.view binding for "A1" to "F1" with mode "form"
    When I compute views of "A1"
    Then the views are [(False, "list"), (F1, "form")]

  Scenario: act_window view_id is placed first among missing modes
    Given a form view "F1" for res.partner
    And an act_window action "A1" for res.partner with view_mode "list,form" and view_id "F1"
    When I compute views of "A1"
    Then the views are [(F1, "form"), (False, "list")]

  Scenario: Action descriptor resolves through xmlid
    Given an act_window action "A1" for res.partner with xmlid "base.action_partner"
    When I resolve the action "base.action_partner"
    Then the descriptor has type "ir.actions.act_window" and res_model "res.partner"

  Scenario: Duplicate or malformed view_mode is rejected
    Given an IR-enabled runtime
    When I create an act_window action with view_mode "form, form"
    Then the operation fails with "view_mode"
    And when I create an act_window action with view_mode "bogus"
    Then the operation fails with "view_mode"

  Scenario: Uninstalling an act_window cascades its view bindings
    Given an act_window action "A1" for res.partner
    And an act_window.view binding for "A1" to a form view
    When I unlink "A1"
    Then no act_window.view binding remains

  Scenario: Other action types are queryable and validate their fields
    Given an IR-enabled runtime
    When I create an act_url action with url "/web/login"
    And I create a client action with tag "web.home"
    And I create a server action for res.partner
    And I create a report action for res.partner
    Then the action registry contains all four action types

  Scenario: ir.actions.client validates tag, context, params and res_model
    Given an ir.actions.client with context, params and target
    When I create and validate it
    Then the descriptor exposes a dict and hostile values are rejected

  Scenario: ir.actions.client resolves by xmlid and path
    Given an ir.actions.client with xmlid and path
    When I resolve it
    Then the webclient receives a structured descriptor
