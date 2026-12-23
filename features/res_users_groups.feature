Feature: res.users delegation and res.groups implied hierarchy
  As an Odoo base module consumer
  I want res.users to delegate to res.partner and res.groups to propagate implied memberships
  So that login identity and group-based access reflect Odoo semantics

  Scenario: User delegates partner fields through _inherits
    Given a res-enabled server
    When I create a currency "USD" and a company "Acme" and a user with login "alice" and name "Alice" and email "alice@acme.test"
    Then the user's name reads "Alice" from its partner
    And writing the user's email updates the partner email
    And the user's active_partner is true

  Scenario: Login is required and case-insensitively unique
    Given a res-enabled server
    When I create a currency "USD" and a company "Acme" and a user with login "alice" and name "Alice"
    Then creating another user with login "ALICE" and name "Alice 2" is rejected
    And creating a user without login is rejected

  Scenario: Company membership constrains the user's company
    Given a res-enabled server
    When I create currencies "USD" and "EUR" and companies "US Co" and "EU Co" and a user with login "alice" and company "US Co" and allowed companies "US Co"
    Then assigning company "EU Co" to that user is rejected

  Scenario: Implied groups propagate transitively and reject cycles
    Given a res-enabled server
    When I create groups "Employee", "Developer" and "Admin" with Developer implying Employee and Admin implying Developer
    Then Admin all_implied_ids contains Employee and Developer and Admin
    And Employee all_implied_by_ids contains Developer and Admin
    When I make Employee imply Admin
    Then the cycle is rejected

  Scenario: User has_group sees implied groups and share reflects internal group
    Given a res-enabled server
    When I create a currency "USD" and a company "Acme" and groups "Employee" and "Developer" with Developer implying Employee and a user with login "dev" in group Developer
    Then the user has_group Developer and Employee
    And the user has_group a nonexistent group is false
    And the user's all_group_ids contains Employee and Developer
    And the user's share is true
    When I add group "Employee" to base.group_user xmlid and recheck
    Then the user's share is false

  Scenario: Group full_name includes its privilege
    Given a res-enabled server
    When I create a privilege "Technical" and a group "Developer" under it
    Then the group full_name is "Technical / Developer"
