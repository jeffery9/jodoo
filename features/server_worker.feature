Feature: Bounded HTTP server and durable background worker
  A jodoo host serves JSON-RPC and admin traffic under explicit admission limits
  and runs background work through a lease-guarded durable job queue

  Background:
    Given a bounded HTTP server with an attached worker

  Scenario: Health, liveness and readiness report generation and state
    When I request /health, /health/live and /health/ready
    Then the health reports the current generation and model count
    And liveness and readiness both return 200

  Scenario: Every response carries a request identifier
    When I request /health
    Then the response header "X-Request-Id" starts with "req-"

  Scenario: Oversized request bodies are rejected with 413
    When I post an oversized body to /jsonrpc
    Then the response status is 413

  Scenario: Hostile Content-Length framing is rejected without losing the server
    When I send /jsonrpc requests with negative, non-numeric and oversized Content-Length headers
    Then each response is 400 or 413 without a stack trace
    And /health still returns 200 with the same generation

  Scenario: Deeply nested and malformed bodies are rejected under a small body limit
    Given a server with a 256-byte body limit
    When I post deeply nested, truncated and non-object JSON bodies to /jsonrpc
    Then oversized bodies return 413 and small malformed bodies return 400
    And the server still returns request identifiers on /health

  Scenario: Request permit exhaustion returns 503 and recovers
    Given a server with at most 1 concurrent request and 0 ms permit wait
    When I hold the only request permit and send another request
    Then the rejected response status is 503
    And after releasing the permit a new request returns 200

  Scenario: A slow dispatch times out with 504
    Given a server with a 40 ms request timeout
    When I invoke a method that sleeps for 300 ms
    Then the response status is 504

  Scenario: Graceful drain rejects new requests with 503 and completes in-flight work
    When I stop the server while a request is in flight
    Then the in-flight request returns 200
    And a request after drain returns 503
    And the server state is "STOPPED"

  Scenario: Enqueued job transitions from ready to running to done through lease epochs
    Given a job "echo" of kind "echo" with payload {"text":"hello"}
    When I claim the job with owner "w1" at time 1000
    Then the job state is "running" and lease epoch is 1
    When I complete the job with owner "w1" epoch 1 and result "hello"
    Then the job state is "done" and result is "hello"

  Scenario: Claim respects global and per-kind slot limits
    Given 3 jobs of kind "a" and 3 jobs of kind "b"
    When I claim with global capacity 3 and per-kind capacity 2
    Then 3 jobs are claimed with at most 2 of each kind

  Scenario: Singleton key deduplicates active jobs
    Given a job "first" of kind "echo" with singleton key "sync-1"
    When I enqueue another job "second" of kind "echo" with singleton key "sync-1"
    Then the second enqueue returns the first job id
    And only 1 ready job exists

  Scenario: Failed job retries with backoff and dead-letters after max attempts
    Given a job "flaky" of kind "echo" with max attempts 2
    When I claim and retry it twice with errors
    Then the job state is "dead" and the error is recorded

  Scenario: Expired lease is reaped and reassigned with a new epoch
    Given a job "slow" of kind "echo" claimed by owner "w1" at time 1000
    When I reap expired leases at time 31000
    Then the job returns to "ready" with backoff
    When I claim the job with owner "w2" at time 32000
    Then the job lease epoch is 2 and owner is "w2"

  Scenario: Stale epoch completion and retry are rejected
    Given a job "slow" of kind "echo" claimed by owner "w1" at time 1000
    When I complete with stale epoch 99
    Then the completion is rejected and the job stays "running"

  Scenario: Worker executes registered handlers and records results
    Given a handler for kind "upper" that uppercases payload text
    And a job "u1" of kind "upper" with payload {"text":"jodoo"}
    When the worker ticks until the job finishes
    Then the job state is "done" and result is "JODOO"

  Scenario: Cron row is dispatched and its nextcall advances
    Given an active cron "ping" on "sale.order"."ping" with 1 day interval
    And a model method "ping" returning "pong"
    When the worker ticks until the cron job finishes
    Then the cron job state is "done" and result is "pong"
    And the cron nextcall is advanced by 1 day

  Scenario: Generation isolation pins in-flight Env to the old generation
    Given a job "gen" of kind "capture" claimed on generation 1
    When the registry publishes a new field
    And I complete the job using the captured Env
    Then the job completes on generation 1

  Scenario: Admin worker endpoints expose stats, enqueue, pause, resume and tick
    When I post to /admin with {"action":"worker_stats"}
    Then the response status is 200 and contains "queue"
    When I post to /admin with {"action":"worker_enqueue","kind":"echo","name":"via-admin"}
    Then the response status is 200 and contains "id"
    When I post to /admin with {"action":"worker_pause"}
    Then the worker state is "PAUSED"
    When I post to /admin with {"action":"worker_resume"}
    Then the worker state is "RUNNING"
