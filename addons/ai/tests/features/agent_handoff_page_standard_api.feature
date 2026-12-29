Feature: Agent Handoff Pages: operator standard API surface within the page grant

  Scenario: Operator standard API operations read_group, name_search, name_create, default_get and onchange stay within the page grant
    Given a published handoff page bound to an operator with a grant over partner fields and standard API actions
    When the bound operator calls read_group, name_search, name_create, default_get and onchange
    Then every call runs under the bound operator within the grant, responses contain only granted fields, onchange does not persist changes, and each operation is audited

  Scenario: Standard API operations deny ungranted fields, domains, operators and models and audit denials
    Given a published page grant restricted by domain, fields and standard API actions
    When the operator requests read_group, name_search, name_create, default_get and onchange outside the granted fields, domain, operators or models
    Then every out-of-grant call fails with an operator-safe denial, rolls back partial writes and is audited without page content
