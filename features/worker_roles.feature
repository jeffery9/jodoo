Feature: HTTP and cron worker roles
  jodoo runs two distinct worker roles: bounded HTTP request workers and a
  multi-instance durable cron/job worker pool, each independently scalable
  and supervised from one startup configuration

  Background:
    Given a worker registry with worker models

  Scenario: Server and worker pool declare distinct role kinds
    When I inspect the roles of a JodooServer and a WorkerPool
    Then the HTTP role kind is "http"
    And the cron role kind is "cron"

  Scenario: HTTP-only deployment disables the cron role
    Given a supervisor config with HTTP enabled and cron worker disabled
    When I start the supervisor
    Then only the "http" role is active
    And the HTTP endpoint responds with status 200
    And the supervisor stats contain no "cron" entry

  Scenario: Cron-only deployment disables the HTTP role
    Given a supervisor config with HTTP disabled and cron worker enabled
    When I start the supervisor
    Then only the "cron" role is active
    And a cron job executes to completion

  Scenario: Combined deployment starts both roles and exposes them through admin
    Given a supervisor config with both roles enabled
    When I start the supervisor and post "worker_roles" to /admin
    Then the response contains "http" and "cron" role entries
    And the roles list contains "http" and "cron"

  Scenario: Multi-instance cron worker pool shares one durable queue
    Given a cron worker pool with 4 instances and 2 threads each
    Then the pool reports 4 instances and 8 maxWorkers
    And all 4 instances share the same JobQueue
    And the 4 ownerIds are distinct

  Scenario: Cron worker instances claim jobs in parallel with unique lease owners
    Given a cron worker pool with 3 instances and 2 threads each
    And 9 jobs whose handler waits for a latch
    When I tick every pool member
    Then at least 2 distinct lease owners appear among the claimed jobs
    And all 9 jobs complete after the latch is released

  Scenario: Pause and resume control the cron worker pool
    Given a started cron worker pool with 2 instances
    When I pause the pool
    Then all members report PAUSED
    And a newly enqueued job is not claimed on tick
    When I resume the pool and tick
    Then the job completes

  Scenario: Stopping the cron worker pool drains in-flight jobs
    Given a started cron worker pool with 2 instances
    And a job whose handler waits 60 milliseconds
    When I tick the pool and immediately stop it
    Then all members report STOPPED
    And the job completes

  Scenario: Handler registration propagates to every cron worker instance
    Given a cron worker pool with 3 instances
    When I register a "echo" handler on the pool
    Then every member exposes the "echo" handler
    And every member exposes the built-in "ir.cron" handler

  Scenario: Admin worker actions work against a multi-instance cron pool
    Given a started cron worker pool with 2 instances
    When I call worker_enqueue, worker_stats, worker_job and worker_roles
    Then the enqueued job is visible and the role stats report 2 instances
