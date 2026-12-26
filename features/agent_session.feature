Feature: Durable agent session with pause/resume and human handoff

  Scenario: A running session survives a process restart and a fresh driver resumes from persisted state
    Given a persisted agent session with a scripted provider and an approval-gated write tool
    When the driver advances one step and a fresh driver reloads the session
    Then the iteration count and message history match the persisted state
    And the next step continues without re-executing already committed tool calls

  Scenario: An approval-gated tool call pauses for human approve revise or reject
    Given a session awaiting human approval of a pending write tool call
    When a human approves the pending call
    Then the call executes once with the persisted arguments and the decision is appended with actor uid
    When a second awaiting session is revised and a third is rejected
    Then revised arguments are used and the rejected session ends without executing the tool

  Scenario: Failure timeout and max_iterations sessions resume without repeating committed tools
    Given a session with one committed tool call and an exhausted provider step
    When the session reaches max_iterations and a fresh driver advances it again
    Then the committed tool call is not repeated and the transcript retains every prior message

  Scenario: Lease epoch fencing blocks a stale driver and Error or rollback leaves no dangling running row
    Given a claimed session pinned to lease epoch one
    When a stale driver with an older epoch attempts to commit a step
    Then the stale step is fenced and the session state is unchanged
    When the provider raises an Error or the caller business transaction rolls back
    Then the session leaves running state with the transcript preserved and a rolled_back marker

  Scenario: Cross-uid ACL-denied resume and neutralization are blocked with unchanged generation and data
    Given a durable session pinned to a registry generation
    When a different uid or an ACL-denied human attempts to hand off the session
    Then the handoff is refused with unchanged generation and data
    When neutralization is enabled for a restricted caller
    Then the step is blocked with unchanged generation and data

  Scenario: A generation change pauses the session until a human chooses migrate or reject
    Given a durable session pinned to an older registry generation
    When a driver advances the session against the current generation
    Then the session pauses with pending_tool_call and transcript intact
    And human migration re-validates the pending call against the new generation before resuming
