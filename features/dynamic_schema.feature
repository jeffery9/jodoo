Feature: Dynamic models and fields
  Models evolve at runtime without generated Java classes or DDL

  Background:
    Given a base runtime

  Scenario: Add a model and a field in one generation
    When I add model "x.ticket" with a field "title" of type "char"
    Then the generation is 2
    And the model "x.ticket" has field "title" of type "char"

  Scenario: Backfill defaults for existing rows after adding a field
    Given a partner "P1"
    When I add a field "vip_level" of type "integer" with default "3" to "res.partner"
    And I start a new environment
    Then the generation is 2
    And the partner "P1" has "vip_level" equal to "3"

  Scenario: Incremental composition reuses unaffected models and stays equivalent to full composition
    When I add a mixin "x.tagged" and apply it to "res.partner"
    Then unaffected models keep their composed instances and the new generation matches a full compose

  Scenario Outline: Reject invalid model names without publishing a generation
    When I attempt to add model "<name>" with a field "title" of type "char"
    Then the operation fails with "invalid model name"
    And the generation is 1

    Examples:
      | name     |
      | Bad Name |
      | 9start   |
