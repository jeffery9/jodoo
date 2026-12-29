Feature: Agent Handoff Pages: automatic outbox worker scheduling and multi-database lifecycle

  Scenario: Outbox cron scheduling delivers due results automatically through the host worker pool
    Given a store with worker models where installing the ai addon declares one active ir.cron outbox processor, a completed handoff page whose result outbox event is due, and a second completed page whose result event is not yet due
    When the host WorkerSupervisor cron pool polls
    Then the due event is delivered to the owning session transcript exactly once, the cron job completes and advances nextcall, the future event stays pending until its next attempt time passes, and a later poll does not duplicate the delivery

  Scenario: Multiple worker instances process each due outbox event once
    Given a store with a due handoff result outbox event and a cron worker pool with two instances sharing one queue
    When the pool polls and then stops
    Then one cron job processes the event, the result is delivered once with a single transcript entry, and after stop a newly due outbox event is not processed

  Scenario: Handoff page state is isolated per database and Page Sessions are shared across HTTP workers of one database
    Given a DatabaseManager with isolated alpha and beta databases that both install the ai addon with worker models and hold completed handoff pages, and two HTTP workers sharing alpha's store and session store
    When the supervisor runs per-database cron workers and alpha credentials are presented to beta while a Page Session created on one alpha worker is used and rotated on the other
    Then each database's outbox is delivered only in its own store, cross-database page tokens, exchange codes, delivery references and Page Sessions are denied generically without changing page, session, exchange, delivery or outbox state in either database, and the shared Page Session works and rotates consistently across both alpha workers
