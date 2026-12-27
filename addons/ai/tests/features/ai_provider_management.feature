Feature: AI model provider management

  Scenario: The ai addon manages provider records through validated views, actions and menus
    Given the ai addon package is installed with web
    When I load the provider views, window action and menu and manage providers through the webclient
    Then list, form and search views expose provider fields without listing access tokens
    And the provider window action and nested AI menu resolve
    And valid providers store normalized URLs, model defaults and timeouts while invalid or conflicting providers are rejected without writes

  Scenario: Provider access tokens are encrypted at rest, masked on reads and fail closed without the masking key
    Given the ai addon installed with the provider masking key and an ACL-granted restricted reader
    When providers are created with and without access tokens and read by superuser and restricted users
    Then stored access tokens contain only AES-GCM envelopes and diagnostics never render plaintext tokens
    And restricted reads return masked placeholders while superuser reads resolve the original token
    And removing the masking key makes protected token reads, writes and stored provider resolution fail closed

  Scenario: Stored providers resolve and drive agent runs and durable sessions
    Given the ai addon installed with a validated active stored provider pointing at a loopback endpoint
    When the runtime resolves the stored provider by name and advances an agent run and durable session through it
    Then the OpenAI-compatible client posts the stored model and bearer access token to the stored URL
    And the run and durable session record the stored provider name and return its answer
    And inactive stored providers are hidden from resolution

  Scenario: Uninstalling the ai addon withdraws provider management and stored provider resolution
    Given the ai addon installed with an active stored provider and provider management UI
    When the ai addon is uninstalled
    Then the provider model, views, action and menu are withdrawn and stored providers no longer resolve
