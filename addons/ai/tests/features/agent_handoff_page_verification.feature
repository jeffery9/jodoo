Feature: Agent Handoff Pages: verification challenge target binding and agent participation

  Scenario: System resolves verification targets and rejects agent-selected targets
    Given the ai addon installed with a verification-capable agent session, a signed-callback channel with a configured secret and an external-operator profile bound to the channel and tenant
    When an agent starts verification for an authorized business record and repeats the request with the same Idempotency-Key, and then attempts to supply a target subject, an operator or an identity, uses an unregistered or non-verifying channel, references a record without a channel address or acts from another session
    Then the challenge is bound to the channel address resolved by the system from the authorized record, the idempotent replay returns the same single-use handle and one challenge exists, start responses and audits contain no subject or secrets, every agent-selected target, channel, record and ownership failure fails closed and is audited, and the five verification tools are registered

  Scenario: Challenge verification binds only the system-resolved target and rejects mismatches
    Given a target-bound verification challenge for a signed-callback partner address and an external-operator profile
    When a valid signed assertion arrives for another subject, then for the bound subject, and later replayed, expired, tampered and aborted assertions are presented
    Then the mismatched challenge is denied without creating any identity or operator principal, the bound assertion verifies exactly one external identity and shadow principal for the bound subject only, the agent observes only non-secret state and the verified principal reference, resuming consumes the handle and replaying it is rejected, expired, tampered and aborted challenges fail closed with audit, and no verification secret or assertion appears in responses or audits

  Scenario: Agent participation covers start, present, observe, resume and abort without secrets and operator binding stays immutable
    Given a verified human interaction target and a paused owning agent session with a configured signed-callback channel
    When the agent starts verification for the interaction target, presents the prompt, observes status, aborts a challenge, verifies another challenge and resumes the paused session, and a page write tries to rebind the operator or an inactive operator accesses the page
    Then presentation, status, abort and resume return only non-secret fields and are audited, resuming verified interaction verification resumes the paused session and binds the existing operator without creating a shadow principal, the page operator binding cannot be changed and inactive operator access is denied and audited
