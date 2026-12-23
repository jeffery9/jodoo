# Cross-worker (multi-node) registry generation synchronization.
# Multiple worker nodes share one Store (e.g. a JDBC database) and keep their own
# RegistryManager. Declarative model evolution on one node is published to a durable
# jodoo.registry_log journal; other nodes catch up to the same global generation.

Feature: Cross-worker registry generation synchronization
  As a jodoo deployment running several http/cron worker nodes against one shared Store
  I want declarative registry generations to synchronize across nodes
  So that every worker serves the same model schema after an online evolution

  Background:
    Given two registry nodes share one Store with the baseline model set

  Scenario: Explicit sync brings a lagging node to the journal head
    Given node A has published a declarative model extension to the journal
    When node B runs an explicit registry sync
    Then node B generation equals the journal head
    And node B composes the published field

  Scenario: Local evolution on one node is published and applied by the peer
    When node A add a new dynamic model with a required field
    Then the journal head advances by one with node A as publisher
    When node B runs an explicit registry sync
    Then node B has the new model with its required field
    And node B generation equals node A generation

  Scenario: Global generation is monotonic across alternating node mutations
    When node A add a dynamic field and node B add another dynamic field
    Then the journal generations are consecutive from the initial generation
    And node A and node B converge to the same composed fields after both sync

  Scenario: In-flight Env stays pinned to its generation while a peer catches up
    Given node A has published a declarative model extension to the journal
    And node B holds an Env created before sync
    When node B runs an explicit registry sync
    Then the pinned Env still reads the old registry generation
    And a fresh Env on node B reads the extended field

  Scenario: Only declarative metadata is replicated across nodes
    Given node A has a Java method layer attached to a dynamic model
    When node A publishes the model to the journal and node B syncs
    Then node B composes the same fields and constraints
    And node B has no Java method layer for that model

  Scenario: A node starting later catches up during startup
    Given node A has published two declarative generations to the journal
    When a third node C starts its registry sync
    Then node C generation equals the journal head
    And node C composes all published extensions

  Scenario: Periodic polling applies remote generations automatically
    Given node B registry sync is running with a short poll interval
    When node A publishes a declarative extension to the journal
    Then node B applies the new generation without an explicit sync call

  Scenario: Concurrent local mutation after a remote publish converges deterministically
    Given node A has published a field to the journal while node B is behind
    When node B performs a local mutation before syncing
    Then node B publishes its local declaration at the next journal generation
    And node A converges to node B local declaration after sync

  Scenario: A malformed journal entry is rejected without changing local generation
    Given the journal contains a corrupt declaration payload at a newer generation
    When node B runs an explicit registry sync
    Then node B generation is unchanged
    And node B stats report the sync error

  Scenario: Sync on an empty or already-current journal is a no-op
    Given node B is already at the journal head
    When node B runs an explicit registry sync
    Then node B applies zero generations
    And the journal head is unchanged

  Scenario: Admin actions expose sync status and trigger immediate sync
    Given node A has published a declarative model extension to the journal
    When node B handles admin action registry_sync_status and registry_sync_now
    Then the status reports node B node id and generation
    And registry_sync_now brings node B to the journal head

  Scenario: Startup configuration enables sync with strict validation
    When startup config sets registry.syncEnabled true and registry.syncPollIntervalMillis 250
    Then registry sync config is enabled with poll interval 250
    And an unknown registry config key is rejected

  Scenario: A wakeup signal drives immediate follower convergence with long polling
    Given node B sync is running with a long poll interval and a shared signal bus
    When node A publishes a declarative extension to the journal
    Then node B receives the wakeup signal and applies the new generation before the poll cycle

  Scenario: A failed signal publish does not prevent the durable journal commit
    Given node A signal bus fails on publish
    When node A publishes a declarative extension to the journal
    Then node A journal head advances and stats report the signal error
    And node B converges to the journal head after an explicit sync

  Scenario: Malformed and stale signal hints are ignored without changing local generation
    Given node B sync is running with a shared signal bus
    When malformed and repeated signal hints are delivered to node B
    Then node B generation remains unchanged
