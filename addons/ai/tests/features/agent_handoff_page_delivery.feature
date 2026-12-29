Feature: Agent Handoff Pages: system-mediated delivery descriptors, delivery references and Page Links

  Scenario: System-mediated delivery returns a validated descriptor and is idempotent
    Given a published handoff page bound to an internal operator and a verified external identity
    When the system delivers a descriptor to the bound operator with url and embed modes and repeats the delivery with the same Idempotency-Key
    Then the descriptor validates against JSON Schema 2020-12 and carries no token, session secret or exchange code
    And the delivery reference is stored only as a hash, the repeat reuses the same delivery record with a rotated reference, and delivery status and version are recorded and audited without secrets

  Scenario: Recipient verification fails closed for mismatched or unsupported deliveries
    Given a published page bound to an internal operator and a verified external identity
    When delivery is attempted for another operator, another identity, a wrong channel, a missing idempotency key, an unsupported mode, an unpublished page or a revoked identity
    Then every attempt fails closed without a descriptor, records no delivery reference and is audited as denied without secrets

  Scenario: Delivery reference redemption returns a Page Link or one-time exchange code and is single-use
    Given delivered pages bound to an internal operator and a verified external identity
    When the bound operator redeems the reference in url and embed modes and hostile callers replay, cross-page, wrong-channel, wrong-operator or expire the reference
    Then redemption consumes the reference, rotates and hashes the page token and returns a Page Link or one-time exchange code without storing plaintext
    And replays, cross-page, wrong-channel, wrong-operator and expired references are denied and audited, and expired references are marked expired

  Scenario: Page Link opening requires a page token plus a matching authenticated session
    Given a delivered page whose Page Link token was issued by redemption
    When the bound operator opens the page, and anonymous, token-only, forwarded, wrong-identity, wrong-token, expired-token and revoked-token callers attempt to open it, and the operator rotates or revokes the token
    Then only the valid token with a matching authenticated session opens the page at the delivered version
    And denied attempts are audited without secrets, rotation invalidates the previous token, revocation denies access, completed pages open only as a read-only receipt, and page revocation or expiry invalidates the token and delivery references

  Scenario: Descriptor schema rejects malformed or capability-bearing descriptors and non-RFC 3339 expiry
    Given a valid handoff page descriptor for a bound operator
    When descriptor validation is invoked with a missing required field, an extra transferable capability field, an unsupported mode, a non-positive page id and a non-RFC 3339 expires_at
    Then validation rejects each malformed descriptor with an error and the valid descriptor is accepted
