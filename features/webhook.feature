# R41 built-in webhook subsystem, first slice: declarative endpoints, event fan-out,
# delivery audit and a bounded inbound replay window. Outbound delivery reuses the
# R33 message channel registry; no new event bus or network client is introduced.

Feature: Declarative webhook endpoints
  As a jodoo operator integrating external systems
  I want declarative, signed and auditable webhook endpoints
  So that ORM events can reach machine callers without hard-coded channel registration

  Scenario: Endpoint records are allowlisted and descriptors stay secret-free
    Given an Env-backed webhook registry and a loopback HTTP receiver
    When I register a signed endpoint and hostile endpoint declarations
    Then only the loopback allowlisted endpoint is registered
    And descriptors and ordinary reads never expose the signing secret

  Scenario: One event fans out to matching endpoints with independent receipts and audit
    Given two active endpoints for the same event plus a filtered and an inactive one
    When the event fires against the loopback receiver
    Then each active matching endpoint receives one signed request
    And one delivery audit row per endpoint records status, signature id and idempotency key
    And deactivating an endpoint withdraws its channel from further fan-out

  Scenario: Inbound webhooks require a valid signature and a bounded replay window
    Given a signed endpoint and an inbound router
    When a timestamped and nonced webhook is ingested and then replayed
    Then the first request is routed once and every replay or stale timestamp is rejected
    And a wrong signature is rejected without reaching the router or consuming the nonce

  Scenario: Neutralization and hostile inputs fail closed before delivery
    Given an active signed endpoint on a neutralized database
    When I fire an event or ingest a webhook and then clear neutralization
    Then both directions are blocked before the loopback receiver is touched
    And oversized payloads and forged event identifiers are rejected

  Scenario: Endpoint-declared retries and backoff are bounded and audited
    Given endpoints with declared retry policies and a receiver failing its first attempts
    When the event fires with hostile retry declarations and then with valid ones
    Then hostile policies are rejected and each bounded attempt produces its own audit row

  Scenario: An HTTP webhook route verifies signatures and replay headers
    Given a real JodooServer with an opt-in webhook ingestor and a signed endpoint
    When signed, replayed, forged and hostile HTTP requests are posted to the webhook route
    Then only the first valid request routes, every rejection is a bounded JSON error and the disabled route stays closed

  Scenario: The webhook route requires a token identity when tokens are enabled
    Given a signed endpoint and a JodooServer with the token opt-in enabled
    When the same signed request is posted without, with a forged and with a valid bearer token
    Then only the valid token reaches the ingestor and neutralization still blocks it beforehand

  Scenario: Endpoint secrets rotate and endpoint scopes constrain fan-out
    Given a signed endpoint with a declared scope
    When its secret is rotated and events fire with matching and mismatching scopes
    Then only the new secret signs deliveries and verifies ingress, and only the matching scope fans out

  Scenario: Endpoint secrets resolve from config sources without leaking into descriptors
    Given an endpoint declared with an env secret reference and an injectable lookup
    When the secret is resolved, rotated and hostile references are rejected
    Then signing uses only resolved values and descriptors and diagnostics stay credential-free

  Scenario: Endpoint secrets are protected at rest
    Given a registered masking key and a signed endpoint
    When the stored row, the decrypted raw value and ordinary reads are inspected
    Then the store holds an AES-GCM envelope and no descriptor, audit row or restricted read exposes plaintext

  Scenario: Webhook writes follow the caller's ACL
    Given an endpoint registry with access control attached
    When a restricted user registers an endpoint or fires an event
    Then both operations are denied without creating endpoint or delivery rows

  Scenario: ORM writes fan out through host-composed persisted endpoints
    Given persisted active endpoint records and a fresh host-composed webhook event source
    When a business record is created, written and unlinked through Env
    Then each ORM trigger produces one signed delivery with bounded ids and fields
    And the base.automation delegate still runs and webhook internal writes never recurse

  Scenario: Bus notifications drive webhook fan-out without leaking secrets
    Given a bus-backed webhook event source with a bus.notification endpoint
    When a write emits a bus notification and neutralization or skip_automation is set
    Then only the authorized, non-neutralized write fans out and no secret or chatter body leaks

  Scenario: A strict startup key composes persisted webhooks in the real host
    Given a strict server.webhooksEnabled key and persisted signed endpoint records
    When the host composition opt-in is applied and an ORM write and signed ingress occur
    Then persisted channels, event fan-out, replay-window ingress and default-off behavior are verified
