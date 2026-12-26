Feature: Concurrent store and high-throughput HTTP serving
  jodoo removes the global store lock and provides bounded multi-threaded HTTP
  request workers plus an optional direct-dispatch high-throughput path

  Background:
    Given a fresh in-memory store

  Scenario: Concurrent reads and writes preserve every row
    When 8 threads each write 100 distinct rows and read them back
    Then all 800 rows are present with intact field values

  Scenario: Concurrent ID allocation produces unique identifiers
    When 8 threads each allocate 100 IDs from the same model
    Then all 800 IDs are unique

  Scenario: Store rows are immutable snapshots shared across reads
    When I attempt to mutate a map returned by store.get
    Then mutation is rejected and the stored row is unchanged

  Scenario: Server config exposes high-throughput and role flags
    Then directDispatch defaults to false and httpEnabled defaults to true
    And WorkerConfig instances defaults to 2 and enabled defaults to true

  Scenario: High-concurrency HTTP requests all succeed
    Given a bounded HTTP server with 32 request permits and 32 accept workers
    When 16 clients each send 50 JSON-RPC requests
    Then all 800 responses have status 200
    And the server reports 800 completed requests and zero rejections

  Scenario: Direct-dispatch mode serves requests without the dispatch thread handoff
    Given a bounded HTTP server with directDispatch enabled
    When a JSON-RPC request is posted
    Then the response has status 200
    And the server stats report directDispatch true

  Scenario: Server stats expose concurrency capacity
    Given a bounded HTTP server with 12 request permits and 8 accept workers
    Then the stats report maxRequests 12 and acceptThreads 8
    And the stats report dispatchThreads 12 and maxConnections 256

  Scenario: Configuration keys cover scaling and role enablement
    When I resolve properties with server.directDispatch, server.httpEnabled, worker.enabled and worker.instances
    Then directDispatch and httpEnabled are true
    And worker enabled is false and instances is 4

  Scenario: Opt-in parallel shards isolate environments and keep results in id order
    Given an Env with 12 sale.order records
    When a business method is explicitly sharded over 4 shards
    Then each shard has its own Env pinned to the caller's registry generation, uid and context
    And the merged results follow the original id order

  Scenario: Parallel shard count is bounded by ids and CPU cores
    Given an Env with 3 sale.order records
    When a business method requests 16 shards
    Then only 3 non-empty shards run and an empty id list starts no shard
    And a non-positive shard count is rejected

  Scenario: A failing parallel shard rolls back every shard
    Given an Env with 12 sale.order records
    When one of 4 shards throws after writing
    Then no record is changed and the original exception propagates

  Scenario: Batch order confirmation shards confirmation transactions across cores
    Given an Env with 12 draft sale.order records
    When action_confirm is explicitly sharded over 4 shards
    Then every order is confirmed through the ordered method chain on its own Env
    And shard results are merged in id order

  Scenario: A failing order confirmation rolls back every confirmation transaction
    Given an Env with 12 draft sale.order records and a confirmation that fails on one order
    When action_confirm is explicitly sharded over 4 shards
    Then every order remains draft and the original exception propagates

  Scenario: Heavy independent subtasks are dispatched to worker threads in input order
    Given 8 independent subtasks that each cost more than the dispatch overhead
    When tasks is called with the subtask list
    Then the first subtask runs on the calling thread and the rest run on worker threads
    And results are merged in input order

  Scenario: Trivial subtasks stay on the calling thread
    Given 8 trivial independent subtasks
    When tasks is called with the subtask list
    Then every subtask runs on the calling thread
    And results are merged in input order

  Scenario: A failing pure-computation subtask propagates the original exception
    Given a subtask that throws
    When tasks is called with the subtask list
    Then the original exception propagates and no record is written

  Scenario: A caller transaction survives a failing shard rollback
    Given a caller Env with an open transaction and 12 sale.order records
    When one of 4 shards throws and the caller commits
    Then only the caller's own write is committed and no shard write leaks

  Scenario: Successful shard commits are independent of the caller transaction
    Given a caller Env with an open transaction and 12 sale.order records
    When all shards commit and the caller rolls back its own transaction
    Then shard writes survive and only the caller's write is undone

  Scenario: Adaptive tasks fan-out leaves the caller transaction state untouched
    Given a caller Env with an open transaction and heavy independent subtasks
    When tasks forks subtasks and the caller rolls back
    Then the caller's write is undone and no store transaction was disturbed

  Scenario: An interrupted shard worker rolls back every shard
    Given an Env with 12 sale.order records and a worker that interrupts itself
    When one shard is interrupted at the commit barrier
    Then the interruption propagates and no shard write is committed
