Feature: ORM queries, computed fields and constraints
  Records obey domain filters, rank-ordered computation and transactional rollback

  Background:
    Given a base runtime

  Scenario: Computed line subtotal and order total
    Given a partner "P1"
    And a sale order "SO1" for partner "P1"
    And a sale order line for "SO1" with qty 2 and price 10
    Then the line subtotal is 20.0
    And the order "SO1" total is 20.0

  Scenario: Computed fields follow dotted dependencies across related models
    Given a partner "P1"
    And a sale order "SO1" for partner "P1"
    And a sale order line for "SO1" with qty 2 and price 10
    When I write name "P1 Renamed" on partner "P1"
    Then the computed partner label on order "SO1" reflects "P1 Renamed"

  Scenario: Constraint failure rolls back the write
    Given a partner "P1"
    And a sale order "SO1" for partner "P1"
    And a sale order line for "SO1" with qty 2 and price 10
    When I attempt to write qty 0 on the line
    Then the operation fails with "qty must be positive"
    And the line qty remains 2

  Scenario: Domain search filters records by field value
    Given a partner "P1"
    And a partner "P2"
    When I search "res.partner" where "name" = "P2"
    Then the search returns 1 record

  Scenario: Domain search filters by the id pseudo-field
    Given a partner "P1"
    And a partner "P2"
    When I search "res.partner" where "id" = "2"
    Then the search returns 1 record

  Scenario: Explicit many2many inverse fields stay symmetric on writes, unlink and rollback
    Given two many2many models with explicit inverse fields and a document linked to two tags
    When I remove one tag, write the inverse side, abort a transaction and unlink the document
    Then both sides stay symmetric and rollback restores the previous links

  Scenario: JDBC transactions commit and roll back atomically with the Env undo boundary
    Given a JdbcStore-backed runtime
    When I commit partners in one transaction and abort another transaction with partners
    Then only committed partners are visible on a separate connection and all borrowed connections are returned

  Scenario: JDBC id allocation stays atomic across independent stores sharing one database
    Given two JdbcStore instances over separate connection pools on one database
    When both stores allocate ids concurrently and one transaction is rolled back
    Then all allocated ids are unique and cover the full sequence without gaps

  Scenario: Concurrent JDBC writes to the same record detect revision conflicts
    Given a JdbcStore row with a tracked revision
    When two writers upsert the same row from the same expected revision and a third tries to create an existing id
    Then only the first writer succeeds and the stale writers receive a revision conflict

  Scenario: Long-running Env transactions track start revisions and detect stale cross-process writes
    Given two JdbcStore instances over separate connection pools on one database
    When a long-running transaction reads a row before another store commits a write to it
    Then the stale transaction's write fails with a revision conflict and the committed value survives

  Scenario: Env.lockRows acquires FOR UPDATE row locks and releases them on commit and rollback
    Given two JdbcStore instances over separate connection pools on one database
    When one transaction locks a row with FOR UPDATE NOWAIT and another transaction tries to lock it
    Then the second lock fails fast until the first transaction commits or rolls back

  Scenario: Blocking FOR UPDATE waits for the owning transaction to commit
    Given two JdbcStore instances over separate connection pools on one database
    When a second transaction waits for a row locked by the first transaction
    Then the wait resumes after commit and observes the committed revision

  Scenario: With-context propagates active_test and default field values
    Given a partner model with active and vip fields
    When I create records with context default_vip and archive one partner
    Then search excludes archived partners by default and active_test false includes them
    And explicit create values override default_ context and query active_test overrides context

  Scenario: default_get and name_create honour field defaults and context
    Given a partner model with active and vip fields
    When I request default_get with context default_vip and name_create a partner
    Then default_get returns field defaults overridden by context
    And name_create creates the partner and returns its id and display name

  Scenario: child_of and parent_of evaluate self-referential hierarchy domains
    Given a tree model with a self-referential parent_id
    When I create a four-level hierarchy and a cycle back to the root
    Then child_of returns the root and all descendants and parent_of returns ancestors
    And non-relational child_of domains are rejected

  Scenario: Named decimal precision lookup, fallback and validation
    Given a decimal precision model with rounded numeric and monetary fields
    When I look up named precisions and register an invalid precision digits value
    Then named precision uses the decimal.precision row or Odoo base default
    And unknown precision names and invalid digits are rejected without changing generation

  Scenario: Half-up rounding applies on create, write and compute without retroactive rewrite
    Given a decimal precision model with rounded numeric and monetary fields
    When I create, write and compute rounded values and later change a precision row
    Then FLOAT and MONETARY values are rounded half-up at write and compute time
    And changing a precision row does not rewrite previously stored values

  Scenario: Monetary fields resolve digits against their currency_id precision
    Given a decimal precision model with rounded numeric and monetary fields
    When I create monetary values with three-decimal and zero-decimal currencies
    Then each value is rounded to its currency decimal_places
    And a later currency decimal_places change affects only new writes

  Scenario: Odoo-style cursor executes parameterized SQL and invalidates the JDBC read cache
    Given a JdbcStore-backed runtime
    When I run cursor queries, fetch rows as lists and dicts, and write a row directly through the cursor
    Then cursor close returns the connection to the pool and direct writes invalidate the cached row

  Scenario: TestCursor pins one connection and rolls back nested savepoints and the outer transaction
    Given a test-scoped connection pool with a pinned TestCursor and a seeded partner
    When I insert rows inside nested savepoints, roll back one savepoint, and close the cursor
    Then only the inner savepoint rows are rolled back before close
    And outer teardown rollback leaves no row leakage for the next test

  Scenario: TransientModel declares _transient limits and projects to ir.model
    Given a _transient wizard model with max hours and max count
    Then create_date and _transient_vacuum are present and ir.model records transient true

  Scenario: TransientModel vacuum expires aged and excess rows through Env.unlink
    Given a _transient wizard model with cascading wizard lines and normal partner rows
    When I run age and count vacuum and abort a failing vacuum transaction
    Then aged wizard rows and their lines are removed, count limit keeps the newest rows
    And normal models remain untouched and a failed vacuum rolls back all deletions

  Scenario: ir.sequence formats prefix, suffix, date placeholders, padding and increment
    Given an ir.sequence with prefix, suffix, padding 5 and increment 3
    When I allocate two numbers on 2026-12-22
    Then the numbers are zero padded, carry the date placeholders and advance by 3

  Scenario: ir.sequence validates definitions and rolls date ranges over years
    Given an ir.sequence using date ranges
    When I allocate across 2025-12-31, 2026-01-01 and 2026-01-02
    Then each year starts its own range at 1
    And invalid padding, increment or date placeholders are rejected without changing generation

  Scenario: ir.sequence next_by_code respects company scope and assignment stays unique across stores
    Given global and company-specific sequences sharing one code, and two stores on one database
    When users in different allowed_company_ids call next_by_code and two stores allocate concurrently
    Then each scope selects its own sequence and every allocated number is unique
    And a rolled-back transaction leaves a number gap rather than reusing a number

  Scenario: Materialized parent_path tracks hierarchy mutations and accelerates child_of and parent_of
    Given a self-referential model declaring parent_path
    When I create, reparent, roll back a reparent and unlink a parent node
    Then parent_path stays consistent for the whole subtree, cycles are rejected
    And child_of and parent_of domains agree between JDBC and MemoryStore

  Scenario: mail.thread message_post records a message with subtype and author
    Given a mail.thread model and a user linked to a partner
    When I call message_post with a body and subtype
    Then a mail.message row stores the body, subtype, subject, model, res_id and author

  Scenario: message_track records tracked diffs and rolls back with the transaction
    Given tracked fields on a mail.thread record
    When I write changed values and call message_track with the previous snapshot
    Then a notification message records each field old and new value
    And aborting the transaction removes the tracked messages

  Scenario: FieldDef.track emits automatic tracked chatter diffs on Env.write
    Given a mail.thread model with tracked, masked, protected and untracked fields
    When I write changed values through Env.write
    Then only tracked fields emit notification messages with masked values
    And skip_automation, unchanged writes and aborted transactions emit no tracked messages
    And installing the mail addon wires the generation-scoped tracked-diff hook

  Scenario: message_subscribe and message_unsubscribe tombstone and reactivate follower rows
    Given two partners and a mail.thread record
    When I subscribe both partners, unsubscribe one and subscribe that partner again
    Then active follower rows reflect the subscription state without deleting tombstones

  Scenario: activity_schedule, action_done and action_cancel transition activity state
    Given a mail.activity.type with days_to_deadline
    When I schedule an activity, mark it done and cancel it
    Then its deadline follows the type offset and its state moves planned to done to cancelled

  Scenario: The mail addon package installs through ModuleManager
    Given the discovered mail addon package declaring code, data and security
    When ModuleManager installs and uninstalls mail
    Then mail.thread, chatter models, methods and ACL declarations become live and are withdrawn on uninstall

  Scenario: Nested explicit transactions keep one undo-log boundary
    Given a base runtime with a res.partner model
    When an inner transaction commits and the outer transaction rolls back, then both commit
    Then no row survives the outer rollback and both rows survive the full commit

  Scenario: sudo, withUser and withContext views share the caller's transaction state
    Given a base runtime with a res.partner model
    When one view opens a transaction and another view commits or rolls it back
    Then writes made through any view follow the shared undo-log boundary

  Scenario: A constraint failure inside an explicit transaction does not abort the outer boundary
    Given a base runtime with a sale order line constraint
    When a write violates the constraint inside an open transaction and the caller commits
    Then the constraint write is undone but earlier writes in the same transaction survive

  Scenario: Nested operations share exactly one store transaction handle
    Given a counting Store.Tx backend and a base runtime
    When nested creates, a failed inner write and the outer commit all run in one boundary
    Then the handle is opened once and committed once with the failed write undone

  Scenario: An outer rollback closes the one store transaction without committing it
    Given a counting Store.Tx backend and a base runtime
    When nested creates run and the caller rolls the outer boundary back
    Then the handle is opened once, closed once and never committed

  Scenario: A failing store commit is wrapped and leaves no residual transaction state
    Given a counting Store.Tx backend whose first commit fails
    When the commit fails and later transactions commit and roll back
    Then the error is wrapped, the handle is released and every later boundary opens exactly one handle

  Scenario: Interleaved transactions on one store keep separate undo logs
    Given two environments sharing one memory store
    When both write concurrently and one commits while the other rolls back
    Then only the committed row survives and no undo log is shared

  Scenario: A rolled-back transaction releases pinned row revisions and locks
    Given a JdbcStore row and an explicit transaction that pins it with FOR UPDATE
    When that transaction rolls back and a fresh transaction locks and writes the same row
    Then the lock is acquired twice and the committed value is visible with no borrowed connection left

  Scenario: A revision conflict inside an explicit transaction rolls back the whole boundary
    Given two environments on separate JdbcStore pools and a long-running explicit transaction
    When an external write invalidates the pinned revision and the stale write fails
    Then the earlier write in the same transaction is also undone and the external value survives

  Scenario: Repeated mixed boundaries over several models leave no residual state
    Given a counting Store.Tx backend and a base runtime
    When twelve rounds of multi-model writes alternate between commit and rollback
    Then each round opens exactly one handle and only committed rounds survive

  Scenario: Deep savepoint marks restore exactly one layer and undo replays in reverse
    Given a counting Store.Tx backend and a base runtime
    When one nested inTransaction aborts and a rolled-back row was written three times
    Then outer layers survive, the aborted layer vanishes and the original value is restored

  Scenario: Queued compute and constraint work is discarded by a failed inner write
    Given a base runtime with a computed order total and a line constraint
    When a valid write, a failing inner write and another valid write share one transaction
    Then totals follow the surviving writes and no stale computation is replayed

  Scenario: A failing store rollback still replays the undo log
    Given a counting Store.Tx backend whose close fails
    When an explicit transaction rolls back after a write
    Then the close error is wrapped, the handle is released and every row is restored

  Scenario: An Error propagating from inTransaction does not leak an open boundary
    Given a counting Store.Tx backend and a base runtime
    When an Error escapes inTransaction and a later transaction commits
    Then the failing boundary is aborted and the later boundary opens exactly one handle

  Scenario: A create validation failure after begin keeps the outer transaction atomic
    Given a base runtime with required partner fields
    When a required-field create fails inside an open transaction and the caller commits
    Then no row from the failed create survives and earlier writes remain

  Scenario: A rolled-back transaction undoes rank-ordered compute writes
    Given a base runtime with a computed order total
    When a line write recomputes the total and the explicit transaction rolls back
    Then both the line and the computed total are restored and the compute chain still works

  Scenario: An explicit flush inside a transaction opens no extra store handle
    Given a counting Store.Tx backend with a computed order total
    When a line write, an explicit flush and an outer rollback share one boundary
    Then the handle is opened once, never committed and the compute writes are undone

  Scenario: Bootstrap settles default backfill in one store transaction
    Given a counting Store.Tx backend and a newly added default field
    When bootstrap runs and then runs again with a ledger
    Then the first bootstrap opens exactly one handle and the ledger skips the second

  Scenario Outline: Interleaved boundaries behave identically across store backends
    Given a "<backend>" store backend and a base runtime
    When six interleaved boundaries commit or roll back batches of partners
    Then only committed rows survive in id order and no handle or connection leaks

    Examples:
      | backend  |
      | memory   |
      | counting |
      | jdbc     |

  Scenario: Large id sets restore in exact order after a rolled-back batch
    Given a counting Store.Tx backend with 24 partners
    When 24 rows are rewritten in one explicit transaction that rolls back
    Then ids and values are restored in the original order with one handle closed

  Scenario: RecordSet batch reads reuse one prefetched store lookup
    Given a counting store and a RecordSet of several sale orders
    When I read several fields, map a relational field and check record existence
    Then results match per-record reads and each batch uses one getAll without per-cell reads
