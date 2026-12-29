Feature: Agent Handoff Pages: Page Link version resolution and replacement-page invalidation

  Scenario: A Page Link resolves the latest published version before delivery and the delivered version afterwards
    Given a published handoff page updated to a newer version before delivery and a delivered handoff page
    When the bound operator opens the Page Link before delivery and after delivery, and the page document and describe routes are read
    Then before delivery the Page Link resolves the latest published version's immutable document and content hash
    And after delivery it resolves the delivered version even if the page row changed, and completion records that resolved version

  Scenario: Replacing a delivered page creates a new page instance and invalidates the previous page's credentials
    Given a delivered page with an active delivery reference, page token, exchange code and Page Session
    When the Creator replaces the delivered page with a new document
    Then a new page instance is created with the previous page reference and re-delivered through the delivery contract
    And the previous page is revoked as replaced with its delivery references, page token, exchange codes and Page Sessions invalidated
    And the replacement is audited with Creator identity, Operator, page id and version without secrets

  Scenario: Replacement authorization, idempotency and failed delivery fail closed
    Given delivered pages and unrelated or non-creator callers
    When the Creator replaces a page repeatedly with the same Idempotency-Key, an unrelated session, the operator or a missing Idempotency-Key attempts replacement, an undelivered page is replaced, or the replacement delivery fails
    Then repeated requests return the same replacement page without repeating the mutation
    And unauthorized and missing-key attempts are rejected and audited without secrets, and undelivered pages are not replaced
    And failed delivery rolls back the replacement leaving the previous page and its credentials intact
