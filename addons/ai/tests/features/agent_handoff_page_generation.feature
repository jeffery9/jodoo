Feature: Agent Handoff Pages: agent create, publish, update, revoke and immediate bound delivery

  Scenario: Agent creation requires an allowed capability and a verified human operator and is idempotent
    Given an installed ai addon with an operator, a handoff-capable agent role, a limited agent role and durable agent sessions
    When a handoff-capable agent session creates a page with an Idempotency-Key and repeats the same request
    Then the page is bound to the verified human operator with the session as Creator, the response carries page id, state, version and delivery status without secrets, one page exists, and the created audit event records Creator identity, Operator, page id and version
    And a role without the handoff capability, a caller passing another session id, an agent session with no verified human identity and an explicit operator not authorized for the actor are rejected without creating a page

  Scenario: Immediate publish and bound delivery are atomic and idempotent
    Given an agent-capable system path and a verified external identity bound to the operator
    When a page is created with immediate publication and delivery to the bound operator and the request is repeated with the same Idempotency-Key
    Then the page is published and delivered in the same operation, the response carries page id, state, version, delivery status and a non-transferable delivery reference without token, session secret or link, the repeated request reuses the page with a rotated reference, and the reference redeems to a Page Link
    And publication fails closed when the external identity is unverified, and a delivery that cannot bind to the bound operator leaves the page as a recorded undelivered draft with audited failure

  Scenario: Update, publish and revoke enforce creator, operator and system authorization with idempotency and the delivered freeze
    Given a page created by a creator agent session and a published page
    When the Creator session updates and publishes the page, the bound Operator revokes their own page, the Creator revokes a page and the system path revokes a page
    Then updates create new versions, publication transitions draft to published, all operations are audited with Creator identity, Operator, page id and version, and repeated requests with the same Idempotency-Key do not repeat the mutation
    And an unrelated agent session or user cannot update, publish or revoke, missing Idempotency-Keys are rejected, and an update after delivery is rejected by the delivered-version freeze

  Scenario: Agent tools run in the owning session context and reject session and recipient override attempts
    Given an agent session allowed to create and deliver handoff pages
    When the agent tool loop creates and delivers pages without supplying a session id in the tool arguments and also attempts another session id and a recipient override
    Then the tools run with the owning session context, deliver only to the bound operator, return non-transferable delivery references without token, session secret or link, and reject the session mismatch and recipient override attempts
