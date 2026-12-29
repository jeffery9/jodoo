Feature: Agent Handoff Pages: channel contract, dynamic external identity resolution and shadow operator principals

  Scenario: Registered channels declare and enforce capabilities and withdraw with their generation
    Given the ai addon installed with generation-scoped handoff channels and declared capabilities and delivery modes
    When delivery and redemption use a registered channel and supported modes, an unregistered channel, an unsupported mode for the channel or a channel without the required capability
    Then registered channels expose their declared capabilities and modes, unregistered channels, unsupported modes and missing capabilities fail closed with generic denial and audit without secrets, and uninstalling the ai addon withdraws all channel adapters with its generation

  Scenario: Verified channel assertions resolve and match external identities with shadow operator principals
    Given a registered signed-callback channel with a configured callback secret and an external-operator profile bound to the channel and tenant
    When verified assertions arrive for a new subject, a repeated subject, another subject and a channel or tenant without a profile, and a page is bound to the resolved identity
    Then a unique external identity is recorded per channel, tenant and subject, a non-interactive shadow res.users principal with no password takes its groups and company only from the profile without copying internal user groups, repeated verification matches the same identity and principal, missing profiles and invalid assertions fail closed with audited rejections and no writes, and the bound page operates under the shadow principal's ACL intersected with the page grant

  Scenario: Shadow principals stay non-interactive and deactivate when their identity is revoked
    Given external identities resolved to shadow operator principals with active and completed pages
    When the identity is revoked while an active page remains and again after no active page remains, and replayed, expired or tampered assertions are presented
    Then the active page denies access including read-only receipt once the identity is revoked, the shadow principal is deactivated rather than deleted only when no active page remains, provisioning, matching and deactivation are audited without secrets, and replayed, expired or tampered assertions are rejected and audited
