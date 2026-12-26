Feature: Model, field and record access control
  As an Odoo-style runtime operator
  I want model ACLs, field group restrictions and record rules enforced on every ORM path
  So that non-superuser access is denied by default and granted only by explicit rules

  Background:
    Given a res-enabled runtime with an ACL-protected document model

  Scenario: ACL models are declared and projected onto ir.model
    Then ir.model.access and ir.rule are registered with their permission flags
    And both ACL models have ir.model rows

  Scenario: Superuser bypasses all three ACL layers
    When superuser creates a document with a secret field
    Then superuser can read, write and unlink the document including secret

  Scenario: A user without model ACL rules is denied every operation
    When an unprivileged user reads documents
    Then access is denied with an AccessError mentioning read and the model name
    And an unprivileged user is denied create, write, unlink and search

  Scenario: Model ACL permission bits are checked independently
    Given a global model ACL granting read and create but not write and unlink
    When the user creates a document and reads it
    Then the user can create and read the document
    And the user is denied write and unlink on the document

  Scenario: A group-scoped model ACL grants access through implied groups
    Given a model ACL granted to a parent user group
    When a user belongs only to a child group implying that parent group
    Then the user can read documents
    And a user in an unrelated group is denied read

  Scenario: An inactive model ACL does not grant access
    Given an inactive global read ACL for the document model
    When the unprivileged user reads documents
    Then access is denied

  Scenario: Field-level groups restrict fields_get and read
    Given a global read ACL for the document model
    When superuser creates a document with a secret field
    And the unprivileged user calls fields_get and reads the document
    Then fields_get omits the secret field
    And reading the secret field is denied
    And search_read returns the document without the secret field

  Scenario: Field-level groups restrict create and write and roll back on denial
    Given a global read and create ACL for the document model
    When the unprivileged user creates a document containing the secret field
    Then the create is denied by field access control
    And no document row remains
    And writing the secret field on an existing document is denied

  Scenario: Field-level groups are satisfied by implied group membership
    Given a global read ACL and a secret field restricted to a parent group
    When a user in an implied child group reads the document
    Then the secret field is readable

  Scenario: A global record rule is AND-ed for every user
    Given a global read and write ACL for the document model
    And a global record rule requiring company_id to equal user.company_id.id
    When superuser creates one document in each of two companies
    Then a user of the first company reads only the first company's document
    And updating the other company's document is denied
    And search and search_count return only the first company's document

  Scenario: Group record rules are OR-ed and combined with global rules
    Given a global read ACL for the document model
    And a global record rule requiring amount to differ from 7
    And a group record rule requiring amount to be at most 5 granted to the reviewer group
    And a group record rule requiring amount to be at least 10 granted to the auditor group
    When superuser creates documents with amounts 3, 7 and 20
    Then a user in the reviewer group reads only the document with amount 3
    And a user in both groups reads the documents with amounts 3 and 20

  Scenario: Record rules are enforced on create and roll back denied rows
    Given a global create and read ACL for the document model
    And a global record rule requiring amount to be at least 10
    When the user creates a document with amount 3
    Then the create is denied by record rules
    And no document row remains

  Scenario: Record rules are enforced on unlink
    Given a global read and unlink ACL for the document model
    And a global record rule requiring amount to be at least 10
    When superuser creates a document with amount 3 and another with amount 20
    Then the user is denied unlinking the document with amount 3
    And the user can unlink the document with amount 20

  Scenario: Domain fields must be readable by the current user
    Given a global read ACL for the document model
    When the unprivileged user searches on the secret field
    Then access is denied because the domain references a restricted field

  Scenario: Sudo bypasses all three ACL layers
    Given a global read ACL and a global record rule requiring amount to be at least 10
    When superuser creates a document with amount 3
    Then the user's sudo environment reads and unlinks that document

  Scenario: JSON-RPC applies the caller uid from context
    Given a global read ACL for the document model
    And superuser created a document with a secret field
    When JSON-RPC calls fields_get and search_read with the unprivileged uid
    Then the JSON-RPC result omits the secret field
    And JSON-RPC calling read on the secret field returns an error

  Scenario: Access error messages list groups that grant the requested operation
    Given a model ACL granting read to the named reader group
    When the unprivileged user attempts to read documents
    Then the AccessError message lists the reader group name

  Scenario: Company-dependent creation defaults company_id from allowed_company_ids
    Given a multi-company runtime with a company-bound document model and company record rules
    When a user with allowed_company_ids Beta and Alpha creates a document without company_id
    Then the document is created with company_id Beta
    And default_get returns Beta for company_id

  Scenario: allowed_company_ids must be a non-empty subset of the user's company_ids
    Given a user allowed only for company Alpha
    When the user sets allowed_company_ids to Alpha and Beta, or to an empty list
    Then the context is rejected without changing the registry generation

  Scenario: Switching allowed_company_ids changes record-rule results
    Given a company-scoped record rule over documents in Alpha and Beta
    When the multi-company user switches allowed_company_ids from Alpha to Beta to both
    Then the user reads only Alpha documents, then only Beta documents, then both

  Scenario: check_company rejects cross-company references and company changes
    Given a company-bound document referencing another company-bound model
    When a user allowed for Alpha references a Beta record or writes a company outside allowed_company_ids
    Then the write is rejected as a cross-company or out-of-scope company error
    And check_company false in context permits the write explicitly

  Scenario: sudo bypasses company consistency checks
    Given a company-bound document created by a user allowed for Alpha
    When the user's sudo environment writes company Beta and a Beta reference
    Then the write succeeds and the rows remain consistent

  Scenario: PBKDF2 password hashing and session lifecycle
    Given res.users with a PBKDF2-HMAC-SHA256 password hash
    When I authenticate with valid and invalid passwords, inspect session info and destroy the session
    Then only the valid login returns an opaque HttpOnly cookie, and expiry or destroy invalidates it

  Scenario: A sudo view switching back to a non-superuser keeps the caller ACL
    Given a global read ACL for the document model
    And superuser created a document with a secret field
    When the unprivileged user switches to sudo and back to its own uid
    Then the secret field and the model remain protected
    And the original user view and the round-tripped view share one transaction state

  Scenario: An ACL denial inside a nested transaction rolls back only the denied operation
    Given a global read, create and write ACL for the document model
    And a global record rule requiring amount to be at least 10
    When the user creates an allowed document in an outer transaction and a denied one in a nested transaction
    Then only the denied operation is rolled back and the outer commit keeps the allowed document

  Scenario: Record rules and field groups hold across aggregates and compute flush
    Given a global read ACL for the document model
    And a global record rule requiring amount to be at least 10
    When the unprivileged user calls read_group, search_read and a compute-triggering write
    Then aggregates and reads include only allowed rows and never the secret field
    And the compute flush leaves no denied row behind

  Scenario: Session authentication enforces route access and blocks uid elevation
    Given a JodooServer with authMode user and an ACL-protected partner model
    When protected web, JSON-RPC and admin routes are called without a session or with a forged uid
    Then every unauthenticated or elevated request is rejected with 401
    And an authenticated session propagates its uid into AclService
