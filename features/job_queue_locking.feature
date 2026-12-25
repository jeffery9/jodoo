Feature: Cross-process job claiming with PostgreSQL row locks

  Scenario: lockRows uses FOR NO KEY UPDATE SKIP LOCKED inside the active transaction
    Given a PostgreSQL-compatible JDBC store with worker models
    When I lock job rows inside an Env transaction
    Then the executed SQL uses FOR NO KEY UPDATE SKIP LOCKED with bound parameters
    And the locked rows carry id and data
    When I call lockRows on an in-memory store
    Then it returns null

  Scenario: Two independent queues over one JDBC database never claim the same job twice
    Given two independent JdbcStores sharing one PostgreSQL-compatible database
    And three ready jobs enqueued through the first store
    When each queue claims up to two jobs
    Then the claimed ids are disjoint and cover all three jobs
    And a further claim returns no jobs

  Scenario: Lease ownership is enforced across independent queues
    Given two independent queues over one JDBC database with one claimed job
    When the second queue tries to complete the first queue's lease
    Then the completion is rejected
    When the owning queue completes the lease
    Then the completion succeeds

  Scenario: Memory-backed queues fall back to in-process claiming
    Given a memory-backed worker queue with three ready jobs
    When I claim with a limit of two and per-kind capacity of one
    Then only jobs respecting the capacity bounds are claimed
