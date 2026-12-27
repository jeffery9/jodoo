# Mail addon inbound message management: persistent envelopes, idempotent
# ingestion, alias-thread routing through MessageService, dead-lettering and
# bounded replay. All routing remains inside the caller's Env.

Feature: Inbound message management

  Scenario: An inbound alias envelope is persisted and routed to its thread through MessageService
    Given a mail alias bound to a thread model and a MessageService with the mail inbound router
    When I ingest one inbound envelope through MessageService
    Then one inbound message row is stored as routed with its model, record and envelope fields
    And the thread and its email chatter message exist

  Scenario: Duplicate inbound envelopes are idempotent across service instances
    Given an alias and an inbound envelope with an idempotency key
    When the same logical envelope is processed twice outside the in-memory receipt cache
    Then the same inbound row is returned and only one thread and one email message exist

  Scenario: Unroutable inbound messages dead-letter and replay after the alias exists
    Given an inbound envelope with no matching alias
    When it is processed and then replayed after the alias is created
    Then the first attempt stores a dead-letter row without business records
    And replay routes the same row through the alias and increments its retry count
    And replaying an already routed row is refused

  Scenario: Failing inbound routing dead-letters atomically and neutralization blocks before persistence
    Given an alias whose routing fails and a neutralized database
    When I process the failing envelope and then process an envelope while neutralized
    Then the failure stores a dead-letter row with a bounded reason and no partially created record
    And neutralization rejects before any inbound row is stored

  Scenario: Replay is bounded and the dead-letter listing exposes only safe fields
    Given a dead-letter inbound message whose route keeps failing
    When I replay it up to the bound and then once more
    Then the replay count stops at the declared bound and the next replay is rejected
    And the dead-letter listing contains only envelope id, channel, sender, reason and retry count

  Scenario: Mail addon installs and withdraws the persistent inbound message model
    Given the mail addon package is registered
    When ModuleManager installs it and then uninstalls it
    Then mail.inbound.message is live with persisted envelope fields while installed
    And the model is withdrawn after uninstall
