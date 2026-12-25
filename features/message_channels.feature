Feature: External message channels and multi-channel delivery
  As an application integrator
  I want a channel-neutral send/receive contract before vendor-specific adapters
  So that notifications can fan out and inbound messages can be normalized safely

  Scenario: One logical notification fans out to several channels with independent receipts
    Given a message registry with email and sms scripted channels
    When I send one envelope to both channels and the sms channel fails once before succeeding
    Then each channel has its own delivery receipt and the retry is bounded
    And no secret is exposed by channel descriptors

  Scenario: Inbound messages from multiple channels normalize and reject replays
    Given a message registry with email and sms scripted channels
    When I ingest two inbound envelopes with the same idempotency key
    Then only one delivery receipt is created and the router sees one message
    And hostile oversized or blank payloads are rejected

  Scenario: Neutralized database blocks all outbound and inbound channel traffic
    Given a message registry with scripted channels on a neutralized database
    When a superuser sends an envelope or ingests an inbound callback
    Then both are blocked by the shared neutralization choke point
    And local ORM reads and writes remain available
