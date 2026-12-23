Feature: res.partner contact hierarchy, address and company semantics
  As an Odoo base module consumer
  I want res.partner to preserve Odoo contact semantics
  So that hierarchical names, commercial entities, addresses and constraints behave consistently

  Scenario: Contact hierarchy computes complete_name
    Given a res-enabled server
    When I create a company partner "Acme" and a child contact "Alice" under it
    Then the child complete_name is "Acme / Alice"
    And the parent complete_name is "Acme"

  Scenario: Parent cycle is rejected
    Given a res-enabled server
    When I create two partners and link each as the other's parent
    Then the second link is rejected

  Scenario: Commercial partner resolves to the top company
    Given a res-enabled server
    When I create a company partner "Acme" with a child contact "Alice" and a grandchild contact "Bob"
    Then Bob's commercial_partner_id is Acme
    And Alice's commercial_partner_id is Acme
    And Acme's commercial_partner_id is Acme

  Scenario: Company type and is_company stay in sync
    Given a res-enabled server
    When I create a partner with company_type "company"
    Then is_company is true
    When I write is_company false on that partner
    Then company_type is "person"

  Scenario: Contact address follows the country address format
    Given a res-enabled server
    When I create country "US" with code "US" and state "CA" and a partner with street "1 Main", city "SF", zip "94105", state "CA" and country "US"
    Then the partner contact_address contains "1 Main" and "SF CA 94105" and "United States"

  Scenario: Contact without a name is rejected
    Given a res-enabled server
    When I create a partner with type "contact" and no name
    Then the create is rejected

  Scenario: Partner name_search matches complete_name and email
    Given a res-enabled server
    When I create a company partner "Acme" with a child contact "Alice" having email "alice@acme.test"
    Then name_search for "Acme / Alice" returns Alice
    And name_search for "alice@acme.test" returns Alice
