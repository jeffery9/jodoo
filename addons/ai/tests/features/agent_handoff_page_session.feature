Feature: Agent Handoff Pages: channel exchange codes, Page Sessions and CSRF validation

  Scenario: Channel exchange code issuance and atomic redemption establish a hashed Page Session
    Given a published handoff page bound to an internal operator and a verified external identity
    When the channel issues a one-time exchange code and redeems it for a Page Session
    Then the exchange code and session and CSRF tokens are stored only as hashes and audited without secrets
    And the exchange code is single-use and creates a session bound to the page, operator, identity and channel

  Scenario: Hostile exchange and session validation attempts are denied and audited
    Given a published page with an active Page Session and a verified external identity
    When exchange codes are replayed, expired, cross-page, blank or used after the identity is revoked, and session validation uses wrong tokens, wrong CSRF, wrong Origin, wrong Sec-Fetch-Site or expired idle and page deadlines
    Then every attempt fails with an operator-safe denial and is audited without secrets
    And expired sessions and exchange codes are marked expired

  Scenario: Session rotation, revocation, completion and page withdrawal invalidate credentials
    Given a published page with an active Page Session and an outstanding exchange code
    When the session rotates, is revoked by a non-operator and the operator, the page completes and later pages are revoked or expired
    Then rotation revokes the previous session and issues new tokens, only the operator or system revokes a session, completion revokes exchange codes but keeps read-only session validation, and page revocation or expiry revokes sessions and exchange codes
