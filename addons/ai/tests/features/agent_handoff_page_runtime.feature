Feature: Agent Handoff Pages: Page Runtime host shell, Page API routes and isolated browser context

  Scenario: Host shell, document and static runtime serve an isolated page with strict isolation headers
    Given a published handoff page for the bound internal operator with a valid page token and jodoo session
    When the operator requests the Page Runtime host shell, the page document and the static runtime assets
    Then the shell is a minimal standalone HTML page loading only same-origin runtime assets with a sandboxed allow-scripts iframe and no webclient bundle, strict CSP, Referrer-Policy no-referrer, nosniff and no-store headers, the document route serves the stored self-contained HTML with its own restrictive CSP blocking external origins and network access, and the shell HTML carries no page token or document content while the boot data holds only the page id and one-time session and CSRF tokens

  Scenario: Page API describe and call_kw execute as the bound operator under CSRF, Origin and Sec-Fetch-Site checks
    Given a published handoff page with a page grant over a model and the operator has opened the host shell and received the boot session and CSRF tokens
    When the operator calls describe and call_kw with the session and CSRF headers and then repeats state-changing calls with invalid CSRF, Origin or Sec-Fetch-Site headers
    Then describe returns the page metadata, grant and result contract, call_kw returns the existing result and generation payload filtered by the page grant and operator ACL, and the invalid state-changing calls return 403 Problem Details without performing the operation

  Scenario: Completion, revocation and read-only receipt follow terminal state rules
    Given published handoff pages for the bound operator with the host shell session and CSRF tokens
    When the operator completes a page with a valid result, requests the completed shell and receipt, attempts further Page Operations, revokes another page and accesses a page with an expired token
    Then completion records the result and returns the completion payload, the completed shell is a static receipt without script and the receipt route returns the immutable snapshot, further Page Operations on completed pages are denied, revocation transitions the page to revoked, and revoked or expired access returns generic 404 Problem Details without page metadata

  Scenario: Denied access returns generic 404 Problem Details, oversized payloads 413, unsupported methods 405 and every response is non-cacheable
    Given a published handoff page for the bound internal operator and an external-identity page
    When anonymous, token-only, wrong-operator, wrong-token, revoked, expired-token, oversized-payload and wrong-method requests reach the Page Runtime and Page API
    Then denied access returns generic 404 Problem Details with type, title, status, detail and a token-redacted instance and no page metadata, oversized payloads return 413 Problem Details, unsupported methods return 405 Problem Details with Allow, every response is non-cacheable with nosniff and Referrer-Policy no-referrer, and audit records contain no page token, session token or CSRF token

  Scenario: MessageChannel bridge validates sources and exposes only describe, call_kw, complete and revoke
    Given the static Page Runtime host script and the host shell
    When the host shell loads the sandboxed page document and exchanges bridge messages
    Then the host transfers a MessageChannel port only to the sandboxed iframe after load, ignores messages from other sources, accepts only the describe, call_kw, complete and revoke bridge methods, replies with ok result or ok error envelopes, and never exposes arbitrary HTTP requests, storage, cookies or privileged routes
