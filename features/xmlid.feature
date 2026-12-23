Feature: External identifiers
  ir.model.data provides stable module-qualified references to records

  Background:
    Given a meta-enabled runtime

  Scenario: Register and resolve an XML-ID
    Given a partner "P1"
    When I register xmlid "base.partner_p1" for the partner "P1"
    Then env.ref("base.partner_p1") resolves to the partner "P1"
    And the external ID of the partner "P1" is "base.partner_p1"

  Scenario: Registration is idempotent until the target changes
    Given a partner "P1"
    When I register xmlid "base.partner_p1" for the partner "P1"
    And I register xmlid "base.partner_p1" for the partner "P1" again
    Then the generation is 1
    And env.ref("base.partner_p1") resolves to the partner "P1"

  Scenario: Register retargets a non-noupdate XML-ID
    Given a partner "P1"
    And a partner "P2"
    When I register xmlid "base.partner_p1" for the partner "P1"
    And I register xmlid "base.partner_p1" for the partner "P2"
    Then env.ref("base.partner_p1") resolves to the partner "P2"

  Scenario: Protect noupdate records from retargeting
    Given a partner "P1"
    And a partner "P2"
    When I register noupdate xmlid "base.partner_p1" for the partner "P1"
    And I attempt to register xmlid "base.partner_p1" for the partner "P2"
    Then the operation fails with "noupdate"
    And env.ref("base.partner_p1") resolves to the partner "P1"
