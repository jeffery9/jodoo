Feature: res.company partner mirror, hierarchy and currency
  As an Odoo base module consumer
  I want res.company to mirror its partner and maintain company hierarchy
  So that company data stays consistent with res.partner

  Scenario: Company creation mirrors partner address
    Given a res-enabled server
    When I create a company "Acme HQ" with street "2 Market" and city "Paris" and currency "EUR"
    Then the company partner_id points to a partner named "Acme HQ"
    And the company street is "2 Market" and city is "Paris"
    And updating the company city to "Lyon" updates the partner city to "Lyon"

  Scenario: Company hierarchy computes parent_path
    Given a res-enabled server
    When I create a parent company "Parent" and a child company "Branch" under it
    Then Branch parent_path is "1/"
    And Branch root_id is Parent

  Scenario: Company requires a currency and a partner
    Given a res-enabled server
    When I create a currency "USD" and a company without currency or partner
    Then the company create is rejected

  Scenario: Company partner is protected from deletion
    Given a res-enabled server
    When I create a company "Protected" with currency "USD"
    Then deleting the company's partner is rejected
