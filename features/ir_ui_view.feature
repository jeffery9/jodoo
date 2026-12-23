Feature: ir.ui.view
  Views declare Odoo view architecture and compose inheritance specs at runtime

  Background:
    Given an IR-enabled runtime

  Scenario: Default view is selected by lowest priority
    Given a form view "V1" for res.partner with priority 16
    And a form view "V2" for res.partner with priority 8
    When I ask for the default form view of res.partner
    Then the resolved view is "V2"

  Scenario: Extension view applies xpath specs to the base arch
    Given a form view "V1" for res.partner with arch "<form><sheet><field name='name'/></sheet></form>"
    And an extension view "V2" inheriting "V1" with xpath "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"
    When I ask for the combined arch of "V1"
    Then the arch contains field "name" before field "email"

  Scenario: Extension xpath supports replace and attributes positions
    Given a form view "V1" for res.partner with arch "<form><sheet><field name='name'/></sheet></form>"
    And an extension view "V2" inheriting "V1" with xpath "<xpath expr='//field[@name=\"name\"]' position='attributes'><attribute name='required' value='1'/></xpath>"
    And an extension view "V3" inheriting "V1" with xpath "<xpath expr='//sheet' position='replace'><group><field name='email'/></group></xpath>"
    When I ask for the combined arch of "V1"
    Then the arch has required="1" on field "name" and no sheet element

  Scenario: Inactive extension view is excluded from combined arch
    Given a form view "V1" for res.partner with arch "<form><sheet><field name='name'/></sheet></form>"
    And an inactive extension view "V2" inheriting "V1" adding field "email"
    When I ask for the combined arch of "V1"
    Then the arch contains field "name" and not field "email"

  Scenario: Malformed arch and invalid inheritance are rejected
    Given a form view "V1" for res.partner with arch "<form><sheet><field name='name'/></sheet></form>"
    When I create a view with malformed arch "<form><sheet>"
    Then the operation fails with "arch"
    And when I create an extension view inheriting itself
    Then the operation fails with "cyclic"
