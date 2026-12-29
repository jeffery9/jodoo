Feature: Agent Handoff Pages: channel-agnostic Interaction Surface

  Scenario: External channel Page Sessions authenticate Interaction Surface delivery, redemption and status
    Given a published handoff page bound to an external operator identity and a verified channel Page Session
    When the external operator's surface requests delivery, redeems the delivery reference for a Page Link and reads delivery status using the Page Session, and also attempts requests without a Page Session, without a CSRF token, on another channel and with a session bound to another page
    Then the Page Session requests succeed without returning page tokens, Page Session secrets or exchange codes, and every missing, CSRF-invalid, cross-channel or cross-page attempt fails closed with generic Problem Details and audited denial without secrets

  Scenario: Interaction Surface authentication is channel-agnostic and keeps internal cookie sessions
    Given a published handoff page bound to an external operator identity on the api channel and a published handoff page bound to an internal operator
    When the external operator uses the cookie Page Session and the internal operator uses the jodoo session cookie on the surface delivery, redemption and status routes, and a foreign operator attempts surface delivery
    Then both the external channel and the internal cookie session succeed, the foreign operator is denied and audited, and no token, Page Session secret or exchange code appears in audits
