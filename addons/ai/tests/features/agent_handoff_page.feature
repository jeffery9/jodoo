Feature: Agent Handoff Pages: artifact, validation, lifecycle and audit

  Scenario: Creating a handoff page persists an immutable version, validates the document and audits creation
    Given the ai addon installed with an internal operator and creator context
    When I create a draft handoff page with a self-contained HTML5 document, grant and result contract
    Then the page record stores state draft, operator binding, creator, checkpoint, target, version 1 and content hash
    And the version row is immutable and the audit trail records a CloudEvents page.created event without secrets

  Scenario: Updating a page document appends an immutable version and rejects invalid documents and contracts
    Given a draft handoff page
    When I update its document and also submit malformed documents, grants or result contracts
    Then each valid update creates a new version with a new hash while prior versions remain unchanged
    And invalid documents, external subresources, oversized documents, wildcard grants and unsupported schemas are rejected with explicit errors

  Scenario: Bounded document limits and hostile input are rejected without partial writes
    Given a draft handoff page and configurable limits
    When I submit oversized documents, too many script or style blocks, invalid formats, malformed JSON grants or invalid JSON Schema contracts
    Then every hostile input fails explicitly and the page versions, state and audit trail stay unchanged

  Scenario: Page lifecycle enforces state transitions, delivered-version freeze and one-time completion
    Given a draft handoff page with a result contract
    When I publish, deliver, update, complete, revoke and expire the page across allowed and disallowed transitions
    Then only allowed transitions change state with audited actor, timestamp and reason
    And updates after delivery, duplicate completion and mutations of completed or revoked pages are rejected and audited

  Scenario: Completed pages expose an immutable read-only receipt only to the bound operator
    Given a published handoff page completed with a valid result payload
    When the bound operator, an unrelated user and a denied attempt read the receipt or try operations
    Then only the bound operator reads the receipt snapshot with version, document, result and completion metadata
    And receipt access is audited and denied attempts are audited without page content

  Scenario: Retention cleanup removes expired page content while preserving and pruning the audit trail
    Given completed, revoked and expired pages with versions and audit events older than retention
    When retention cleanup runs with configured retention windows
    Then page content, versions and receipts are removed and the page record and audit trail remain with audited deletion
    And audit events older than the audit retention are pruned with an audited pruning event

  Scenario: Active page limits are enforced per creator and per operator
    Given a creator and an operator with the configured maximum number of active pages
    When another draft page is created for the same creator or operator
    Then creation is rejected explicitly while completed, revoked and expired pages do not count toward the limit

  Scenario: External identities bind to a verified Operator Principal and invalid bindings are denied
    Given an external identity record with an Operator Principal
    When a page is created bound to that external identity and operator, and when the identity or operator is inactive, unverified or mismatched
    Then the valid binding is recorded and invalid bindings are rejected with explicit errors

  Scenario: Uninstalling the ai addon withdraws handoff models, records and immutable rows
    Given installed handoff pages, versions and audit events
    When the ai addon is uninstalled
    Then handoff models and records are withdrawn and the previous generation stays immutable
