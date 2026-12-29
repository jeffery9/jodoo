Feature: Agent Handoff Pages: operator authority, grant evaluation and operator-scoped operations

  Scenario: Operator-scoped page operations run under the bound operator within the page grant
    Given a published handoff page bound to an internal operator with an ACL-granted partner model
    When the bound operator describes the page and performs search, search_count, search_read, read, create, write, unlink, fields_get and allowed method calls within the grant
    Then every operation executes in an environment whose uid is the bound operator
    And responses contain only granted fields and related models, and each operation is audited

  Scenario: Page grant narrowing and operator ACL intersection deny operations outside the grant
    Given a page grant with intersecting entries, domains, field restrictions and company restrictions
    When the operator attempts operations outside the grant or on a model the operator ACL denies
    Then default-deny grant evaluation rejects missing actions, out-of-domain records, ungranted fields and ungranted related models
    And the operator ACL still denies operations that the grant allows

  Scenario: Hostile and forbidden page operations are denied and audited
    Given a published page and a grant that tries to reach forbidden control models and mutate the page itself
    When callers mismatch the operator or use superuser, private or mutating methods, forbidden models, ungranted fields, out-of-domain creates, unpublished pages or inactive operator bindings
    Then every hostile attempt fails explicitly with an operator-safe denial, rolls back partial writes and is audited without page content or secrets

  Scenario: Bound operator self-revocation and completion run through the operator authority
    Given published pages bound to an internal operator
    When non-operators and superusers attempt completion or revocation, and the bound operator completes with invalid and valid payloads or revokes their own page
    Then only the bound operator completes or revokes the page, invalid payloads roll back, and inactive operator or revoked identity bindings deny completion and receipt
