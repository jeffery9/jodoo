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
