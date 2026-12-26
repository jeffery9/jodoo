Feature: JSON-RPC and admin endpoints
  HTTP endpoints expose Odoo-style methods over the dynamic registry

  Background:
    Given a JSON-RPC server with meta models

  Scenario: Resolve an XML-ID through JSON-RPC
    Given a partner "P1"
    When I register xmlid "base.partner_p1" for the partner "P1"
    And I call JSON-RPC "ir.model.data"."xmlid_to_res_id" with ["base.partner_p1"]
    Then the response status is 200
    And the response result is the partner "P1"

  Scenario: Reject a duplicate XML-ID through JSON-RPC
    Given a partner "P1"
    And a partner "P2"
    When I register xmlid "base.partner_p1" for the partner "P1"
    And I call JSON-RPC "ir.model.data"."create" with a duplicate of "base.partner_p1"
    Then the response status is 400
    And the generation is unchanged

  Scenario: Admin endpoint describes meta models
    When I post to /admin with {"action":"get_meta_models"}
    Then the response status is 200
    And the response contains "ir.model.data"

  Scenario: Settle each registry generation once per store across JSON-RPC requests
    Given a meta-enabled server with a partner "P1"
    When I call JSON-RPC "read" on the partner twice
    Then the second request performs no bootstrap store scans
    And publishing a new field with a default backfills it on the next request

  Scenario: JSON-RPC context propagates active_test and default field values
    Given a partner model with active and vip fields
    When I create partners with context default_vip and archive one partner
    Then create applies default_vip and search excludes the archived partner by default
    And context active_test false includes the archived partner

  Scenario: JSON-RPC exposes default_get, name_create and onchange
    Given a server with a partner model
    When I call default_get with context default_vip, name_create and onchange
    Then default_get merges field defaults with context, name_create returns id and display name, and onchange returns value

  Scenario: JSON-RPC exposes decimal precision_get
    Given a res-enabled server with a decimal.precision row for Account
    When I call precision_get for Account and for an unknown name
    Then Account returns the configured digits and the unknown name returns an error

  Scenario: JSON-RPC name_search honors an allowlisted operator
    Given a res-enabled server with partners named Acme and Acme Tools
    When I call name_search with ilike, = and an unsupported operator
    Then ilike matches both partners, = matches only the exact name, and the unsupported operator returns an error

  Scenario: Hostile JSON-RPC envelopes fail closed with a bounded error
    Given a JSON-RPC server with meta models
    When I post envelopes with truncated escapes, trailing content, non-object roots and deep nesting
    Then every response is 400 with a parseable JSON error and no stack trace or hostile echo
    And the generation is unchanged and a well-formed request still returns 200

  Scenario: Non-finite numbers and malformed escapes never produce invalid JSON
    Given a JSON-RPC server with an echo method
    When I echo non-finite numbers, raw control characters and unicode escapes
    Then non-finite numbers and raw control characters are rejected
    And every response body is valid JSON without bare Infinity or NaN tokens
