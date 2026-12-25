Feature: Industrial IoT (IIoT) support
  As an industrial SolidCraft application developer
  I want device/asset/measure/telemetry models, protocol adapter and time-series SPIs, alerting and neutralization
  So that telemetry ingestion shares ORM ACL, undo/commit, message channels and test-database safety

  Scenario: Scripted adapter ingest decodes telemetry with idempotent replay and hostile payload rejection
    Given a scripted protocol adapter and declared device, asset and measure records
    When valid telemetry and a duplicate idempotency key are ingested
    Then only one set of telemetry rows is stored and device shadow tracks the latest value
    And hostile payloads, unknown codes and non-finite values are rejected
    And out-of-order timestamps are accepted and ordered by timestamp on query

  Scenario: Time-series queries, retention and downsampling run through Env
    Given telemetry samples across several hourly buckets
    When time-series query, retention and downsampling are executed
    Then bounded ordered rows are returned and old samples are removed through Env undo/commit
    And downsampling replaces raw rows with daily aggregated averages

  Scenario: Device-to-asset linkage and ACL and field masking apply through Env
    Given a device linked to an asset with a masked device token
    When a restricted user reads the device and its asset and token
    Then the asset link is visible while the token stays masked
    And a role without model access cannot read telemetry

  Scenario: Alert rules fan out through R33 message channels and R30 realtime bus
    Given an active alert rule bound to a message channel and a user
    When a telemetry value crosses the threshold
    Then a delivery receipt is recorded by the message channel and the bus notification is emitted

  Scenario: Neutralization blocks both inbound telemetry and outbound device commands
    Given a neutralized database with a scripted adapter
    When ingest, webhook accept and command publishing are attempted
    Then all of them are rejected before any payload is decoded or command is sent

  Scenario: HTTP webhook ingest requires HMAC or token authentication
    Given an opt-in HTTP webhook adapter with an HMAC secret and bearer token
    When signed or token-authenticated payloads arrive and invalid signatures arrive
    Then only authenticated payloads are decoded and no listener is opened by default

  Scenario: Minimal MQTT 3.1.1 adapter decodes bounded publish frames and encodes commands without opening sockets
    Given an opt-in MQTT 3.1.1 adapter with a configured command topic
    When CONNECT and CONNACK frames are validated and QoS 0/1 PUBLISH frames are decoded
    Then telemetry samples ingest through Env with neutralization gating
    And hostile or truncated frames are rejected and outbound commands stay bound to the command topic
