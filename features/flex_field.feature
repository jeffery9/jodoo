Feature: R32 Flex Field (key flexfield, revision-safe properties, company-dependent JSON)
  Scenario: Key flexfield segments form canonical combinations bound to immutable structure revisions
    Given a key flexfield structure with ordered segments and a value set
    When I allocate a combination, repeat it, reject invalid segment values and publish a new structure revision
    Then the same combination id is reused, invalid values are rejected, historical combinations stay readable and combination rows are immutable

  Scenario: Container-driven properties bucket values by definition revision and context
    Given a container definition revision with typed attributes and defaults
    When I write child values in two contexts, publish a new definition and restore an earlier bucket
    Then defaults merge with values, each context bucket stays intact, the active view changes without deleting prior values and restore copies without destroying history

  Scenario: Definition evolution migrates buckets atomically and preserves tombstones
    Given child property buckets written under one definition revision
    When I evolve the definition with rename, retype and drop migrations
    Then values are renamed, retyped and dropped values are archived as tombstones
    And a failed migration leaves generation and all buckets unchanged

  Scenario: Company-dependent JSON attributes resolve through allowed_company_ids and defaultGet
    Given a company-dependent field with per-company and global values
    When defaultGet resolves under different allowed_company_ids
    Then each company sees its own value with deterministic global fallback
    And a user cannot write a value for a company outside allowed_company_ids

  Scenario: Invalid flex definitions leave generation and stored values unchanged
    Given an active flex definition and a recorded generation
    When I publish a definition with an unsupported type or duplicate attribute
    Then the definition is rejected and generation and stored values are unchanged
