Feature: Agent Handoff Pages: checkpoint attachment, result outbox and termination delivery

  Scenario: Completion atomically records the result and result outbox and delivers approval decisions to the owning session
    Given a handoff page attached to a paused owning agent session with a pending approval checkpoint
    When the bound operator completes the page with a valid approval decision and the system processes the outbox
    Then the completion records the immutable result and an idempotent outbox event keyed by page:<id>:result in the same transaction, the consumer delivers the result to the owning session transcript and feeds the existing session handoff with the decision and replacement content, and repeated processing does not duplicate the transcript entry
    And invalid completion payloads, non-operator callers and rejected approval decisions are handled explicitly without forging an approval

  Scenario: Confirmation, input, selection and exception results drive the owning session explicitly
    Given handoff pages attached to paused owning sessions for confirmation, input, selection and exception checkpoints
    When the bound operator completes each page and the system processes the outbox
    Then confirmation confirm resumes the session, confirmation cancel records the decision without resuming, and input, selection and exception results are delivered as human transcript messages carrying the validated values
    And completion payloads that violate the page result contract are rejected without writing an outbox event

  Scenario: Missing, terminated or generation-mismatched owning executions retry with bounded backoff and dead-letter until redelivered
    Given completed handoff pages whose owning execution is missing, terminated or generation-mismatched
    When the system processes the outbox repeatedly across the bounded retry budget
    Then the recorded result stays immutable and audited, the owning execution is never resumed as approved, failure events record each attempt with bounded exponential backoff, a dead-letter event is recorded after the budget is exhausted, and explicit administrative re-delivery delivers the result once
    And a paused owning execution receives the redelivered result and resumes according to its checkpoint mapping

  Scenario: Revocation and expiry termination events use the same outbox and never resume the owning execution
    Given published handoff pages attached to paused owning sessions
    When a page is revoked or expires and the system processes the outbox
    Then a non-completed termination event is recorded keyed by page:<id>:termination and delivered to the owning session transcript without resuming it, repeated processing does not duplicate the transcript entry, and a terminated owning execution reports termination delivery failure
    And completion after revocation is rejected without writing a result outbox event
