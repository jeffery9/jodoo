Feature: CSV import/export and automated actions

  Scenario: CSV round trip with quoted fields and xmlid matching
    Given a model with char, integer and boolean fields
    When I import a CSV with quoted values and xmlids
    Then records and xmlids are created with parsed types
    When I export and re-import the CSV using its xmlid column
    Then existing records are updated instead of duplicated

  Scenario: CSV dry run and row errors roll back atomically
    Given a model with char, integer and boolean fields
    When I dry-run a CSV import
    Then no records are created
    When I import a CSV containing a required-field error
    Then all rows are rolled back and errors are reported

  Scenario: Automation triggers on create, write and unlink with field filtering
    Given a model with automation rules for create, write and unlink
    When a record is created and written on watched and unwatched fields
    Then only matching rules execute
    And skip_automation bypasses all rules
    When a record is unlinked
    Then the unlink rule executes

  Scenario: Cyclic automation is guarded and distinct-rule chains hit the recursion bound
    Given a model with a cyclic automation rule
    When the rule fires
    Then the active-action guard prevents infinite recursion
    Given a chain of distinct automation rules
    When the recursion bound is exceeded
    Then an error is raised and the originating write rolls back

  Scenario: Hostile CSV import payloads fail closed without mutating records
    Given a model with char, integer and boolean fields
    When I import unterminated quotes, unknown columns, invalid typed values and formula payloads
    Then each malformed import is rejected with no records created
    And formula payloads are neutralized on export and a following well-formed import still succeeds

  Scenario: Automation respects ACL without implicit sudo
    Given an automation action that writes to a group-restricted field
    When a restricted user triggers that automation
    Then the ACL error rolls back the originating write
