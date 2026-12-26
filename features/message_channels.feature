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

  Scenario: Concrete SMTP and HTTP gateway adapters work against loopback endpoints
    Given opt-in SMTP email and HMAC-signed SMS/webhook channels pointed at loopback servers
    When I send an email and an SMS and ingest a signed inbound webhook
    Then the loopback servers receive the exact payloads and the inbound router sees the normalized message
    And channel descriptors never expose credentials or headers

  Scenario: Neutralization stops concrete adapters before any socket is opened
    Given opt-in SMTP email and HTTP gateway channels on a neutralized database
    When I send or ingest through those adapters
    Then both fail before connecting and the loopback servers record zero requests

  Scenario: ir.mail_server SMTP host records drive outbound channels
    Given active and inactive ir.mail_server rows with a loopback SMTP host
    When the transport registry loads them and an envelope is sent
    Then only the active record registers a channel using its host, port and from address
    And the loopback server sees the exact envelope and no credential appears in descriptors

  Scenario: POP3 and IMAP mailboxes poll into normalized inbound envelopes
    Given fetchmail-style POP3 and IMAP mailboxes served on loopback
    When MessageService polls each channel
    Then sender, subject, body, mailbox uid and message id normalize into one envelope each
    And idempotency keys are stable, keep=true leaves messages untouched and descriptors expose no password

  Scenario: Mailbox polling obeys neutralization before connecting
    Given a fetchmail.server record registered as an IMAP channel
    When the database is neutralized or the config override is set
    Then polling fails before any socket is opened and the loopback server records zero connections
    And a successful poll with keep=false marks the message seen

  Scenario: An inbound alias creates a mail.thread record
    Given a mail.alias bound to a thread model with defaults
    When an envelope addressed to the alias is routed
    Then a new record and an email-type mail.message with its Message-ID are created

  Scenario: A reply is routed back to its existing thread
    Given a chatter message with a stored Message-ID and a catchall alias parameter
    When an inbound reply carries that Message-ID in In-Reply-To or References
    Then the same thread receives the reply instead of a new record

  Scenario: Alias contact policies reject unknown senders
    Given an alias with an alias_contact policy
    When an envelope from a sender outside that policy arrives
    Then the route is rejected and no thread record is created

  Scenario: Mail credentials stay out of descriptors, receipts, audits and ordinary reads
    Given an ir.mail_server row with a masked smtp_pass and a registered SMTP channel
    When a delivery succeeds and a hostile recipient is rejected before connecting
    Then descriptors, receipt details, delivery audits and normal reads never echo the password

  Scenario: The R33 inbound router chain delivers into R26 chatter
    Given a scripted inbound channel and a registered mail inbound router
    When MessageService polls the channel
    Then the aliased thread receives the normalized chatter message
