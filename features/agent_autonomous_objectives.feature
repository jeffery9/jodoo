Feature: Autonomous agent-user objectives and event-driven execution

  Scenario: An ORM or authenticated inbound event creates a deduplicated job and a durable agent session for the declared objective
    Given a declared agent objective with an ORM trigger and a verifiable completion assertion
    When an ORM event matching the objective fires twice
    Then one deduplicated jodoo.job and one durable agent session are created for the objective

  Scenario: A durable session advances autonomously through multiple steps to a verified business state with evidence pointers
    Given a declared agent objective whose provider writes the target record across two steps
    When the objective job is driven to completion
    Then the session completes without per-step human prompting and the completion assertion cites rule and record evidence pointers

  Scenario: Delegated ACL intersection denies writes outside either the agent user's or the delegating user's rights
    Given an objective delegated on behalf of a human user with restricted rights
    When the agent attempts a write outside the delegated intersection
    Then the write is denied with unchanged generation and record data

  Scenario: Session total budget, generation change and neutralization pause or dead-letter with no dangling running row
    Given a declared agent objective with a bounded total tool-call budget
    When the budget is exhausted or the registry generation changes or neutralization is enabled
    Then the session pauses or dead-letters with no dangling running row and unchanged generation and data

  Scenario: Write gates and unknown reasoning pause as awaiting human and resume after approval
    Given an objective whose provider requests an approval-gated write
    When the job is driven until the write gate
    Then the session pauses as awaiting_human and resumes only after human approval

  Scenario: Duplicate events do not duplicate business effects and agent-user writes carrying skip_agent_trigger do not re-enter the objective
    Given an objective with an ORM trigger and a self-trigger guard
    When duplicate events arrive and the agent writes the triggering model with skip_agent_trigger
    Then the business effect occurs once and the objective is not re-entered beyond MAX_DEPTH

  Scenario: A host WorkerPool claims and completes an enqueued objective job without manual claiming
    Given a declared agent objective, an enabled AI host config and a cron WorkerPool attached with the objective handler
    When an ORM event enqueues the objective job and the worker pool polls
    Then the pool claims the job automatically and drives the durable session to the verified completion state
