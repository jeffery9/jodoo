Feature: Business process and rule reasoning for agent users

  Scenario: Explanation of a record's process position and trigger rules cites generation-pinned source pointers
    Given a generation-pinned rule snapshot with a model field compute and an automation trigger
    When the agent explains a record through the reasoning tool
    Then the explanation cites verifiable source pointers for the process position and trigger rules

  Scenario: ACL or constraint denial is explained without leaking hidden fields or rule secrets
    Given a restricted caller Env with hidden fields and an ACL denial
    When the agent explains the denied record
    Then the explanation reports the denial with source pointers and no hidden field names or rule secrets

  Scenario: Simulate change predicts compute constraint cascade and automation hits with zero side effects and rejects non-pure tools
    Given a sandbox Env with a computed field, a constraint and an automation trigger
    When the agent simulates a write through the reasoning tool
    Then the predicted diff, hits and evidence pointers are returned with complete rollback and zero external I/O
    And non-pure tools such as execute_server_action are rejected in sandbox mode

  Scenario: Generation change or neutralization invalidates the snapshot and out-of-bounds cases report unknown and hand off
    Given a reasoning session pinned to a registry generation
    When the generation changes or neutralization is enabled
    Then the snapshot is invalidated or blocked with unchanged generation and data
    When an out-of-bounds or ambiguous reasoning request occurs
    Then the result reports unknown and pauses the session for human handoff

  Scenario: Reasoning conclusions never perform business writes without approval
    Given a durable session with a reasoning tool and a write-capable tool
    When the provider calls a reasoning tool and then a write tool
    Then only the reasoning artifact is persisted until a human approves the write
