Feature: Agent Handoff Pages: attachment and server-action operator surfaces and Page API rate limits

  Scenario: Attachment access runs under the page grant and the operator ACL
    Given a published handoff page whose grant allows the attachment action on ir.attachment and a partner record
    When the operator lists, reads, uploads and removes attachments through the Page API call_kw contract
    Then attachment creates and writes use attachment validation with derived checksum, size and mimetype, ungranted or out-of-domain attachments and attachments without operator ACL are denied and audited, and every attachment operation is audited without attachment content

  Scenario: Granted server actions execute as the bound operator and ungranted actions are denied
    Given a published handoff page whose grant allows server_action on one ir.actions.server record and call on its target model
    When the operator runs the granted server action and attempts ungranted, out-of-domain, forbidden-target and generic ir.actions.server CRUD operations through call_kw
    Then the granted action runs in the operator environment with ACL enforcement and returns its result, while every ungranted or forbidden attempt fails without executing side effects and is audited

  Scenario: Page API rate limits return 429 Problem Details with Retry-After and audit without secrets
    Given a published handoff page and a configured Page API request budget per credential, page and network origin
    When requests exceed the budget for one credential and origin
    Then responses return 429 Problem Details with Retry-After and non-cacheable isolation headers without performing the operation, the rate limit is audited without page token, session token or CSRF secrets, and another page, credential or network origin keeps its own budget
