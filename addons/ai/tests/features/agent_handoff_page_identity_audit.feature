Feature: Agent Handoff Pages: identity verification and rejection audit events
  Page audit events include identity verification and rejection so the audit
  trail records when a bound external identity is verified or refused.

  Scenario: Identity verification and rejection append secret-free page audit events
    Given an active external identity resolved through a signed-callback channel bound to a page
    When the bound identity verifies an interaction-target challenge and later rejects a mismatched challenge
    Then the page audit trail records identity verification and rejection CloudEvents with page id, version, operator, channel, outcome and reason and no verification secrets

  Scenario: Revoked identity refusal is audited on the page
    Given a published handoff page bound to an active external identity and its verification event
    When the identity is revoked and page delivery and Page Session creation are attempted
    Then the page audit trail records identity rejection events without delivery or secrets
