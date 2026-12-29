Feature: Agent Handoff Pages: Interaction Surface delivery paths, HTTP Idempotency-Key and delivery status reporting

  Scenario: Interaction Surface delivery paths deliver inline descriptors to the authenticated bound operator with HTTP Idempotency-Key
    Given a published handoff page bound to an operator and an authenticated interaction surface session
    When the operator's surface requests delivery over HTTP with the Idempotency-Key header, channel and modes and repeats the request with the same header
    Then the response carries a versioned additive handoff_page descriptor with no token, session secret or exchange code, the repeat reuses the delivery record with a rotated reference, and missing, mismatched or oversized Idempotency-Key headers are rejected without delivery
    And anonymous, other-operator, unpublished-page and recipient-override requests fail closed with a generic 404 Problem Details and audited denial without secrets

  Scenario: Delivery statuses are explicitly reported to the Creator
    Given handoff pages in pending, delivered, denied, undelivered and expired delivery states
    When the Creator session, the bound operator and the system path request delivery status through the agent tool and the surface route
    Then each caller receives the explicit delivery status without secrets and unrelated callers are denied and audited

  Scenario: Embedded Interaction Surface rendering exchanges the one-time code for an isolated runtime shell
    Given a delivered page bound to an operator and a verified external identity with embed mode
    When the bound operator redeems the reference over the surface route and the surface opens the isolated embed route with the one-time exchange code
    Then the redemption returns a one-time exchange code without a page link, token or session secret, the embed shell renders the sandboxed runtime shell with boot data and isolation headers, Page Operations work through the issued Page Session, and replay or invalid codes fail closed and are audited
