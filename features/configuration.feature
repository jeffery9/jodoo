Feature: Properties-based startup configuration
  A jodoo host loads server and worker settings from UTF-8 properties files
  with strict validation and deterministic override precedence

  Background:
    Given a configuration loader

  Scenario: Defaults match the builder defaults
    When I resolve pure defaults
    Then all 23 known keys are present in the serialized properties
    And the effective server and worker configs equal the builder defaults

  Scenario: A properties source overrides server and worker defaults
    Given a properties source with "server.port=8080" and "worker.maxWorkers=7"
    When I resolve it without external overrides
    Then the server port is 8080
    And the worker maxWorkers is 7

  Scenario: An unknown key is rejected
    Given a properties source with "server.unknownKey=1"
    When I resolve it
    Then resolution fails with a message containing "unknown properties config key"

  Scenario: A blank value is rejected
    Given a properties source with "server.host=   "
    When I resolve it
    Then resolution fails with a message containing "blank properties config value"

  Scenario: A malformed integer is rejected with its key name
    Given a properties source with "server.maxRequests=many"
    When I resolve it
    Then resolution fails with a message containing "server.maxRequests"

  Scenario: A malformed boolean is rejected with its key name
    Given a properties source with "worker.cronEnabled=yes"
    When I resolve it
    Then resolution fails with a message containing "worker.cronEnabled"

  Scenario: Builder range validation still applies to loaded values
    Given a properties source with "server.port=70000"
    When I resolve it
    Then resolution fails with an IllegalArgumentException

  Scenario: Environment variables override the properties source
    Given a properties source with "server.port=8080"
    And an environment lookup providing "JODOO_SERVER_PORT=9090"
    When I resolve with external overrides
    Then the server port is 9090

  Scenario: System properties override the environment layer
    Given a properties source with "server.port=8080"
    And an environment lookup providing "JODOO_SERVER_PORT=9090"
    And a system property "server.port=7070"
    When I resolve with external overrides
    Then the server port is 7070

  Scenario: Plain resolution ignores external overrides
    Given a properties source with "server.port=8080"
    And an environment lookup providing "JODOO_SERVER_PORT=9090"
    And a system property "server.port=7070"
    When I resolve it without external overrides
    Then the server port is 8080

  Scenario: A missing required file is rejected
    When I load a non-existent config file
    Then loading fails with a message containing "config file not found"

  Scenario: loadIfExists falls back to defaults when the file is absent
    When I load a non-existent config file optionally
    Then the loaded config uses builder defaults

  Scenario: UTF-8 properties files are read and round-tripped
    Given a UTF-8 properties file overriding "server.host" and "worker.ownerId"
    When I load the file
    Then the effective values match the file
    And serializing to properties and resolving plainly reproduces the effective config

  Scenario: Effective config boots a real server and worker
    Given a UTF-8 properties file overriding "server.maxRequests" and "worker.maxWorkers"
    When I load the file and start a server with the attached worker
    Then the server reports the configured maxRequests
    And the worker reports the configured maxWorkers

  Scenario: Registry sync settings are loaded and validated
    Given a UTF-8 properties file overriding "registry.syncEnabled" and "registry.syncPollIntervalMillis"
    When I load the file
    Then registry sync is enabled with the configured poll interval
    And an invalid poll interval is rejected with its key name

  Scenario: PostgreSQL registry notify settings are loaded and validated
    Given a UTF-8 properties file overriding "registry.notifyMode" and "registry.notifyChannel"
    When I load the file
    Then registry notify mode, channel and poll interval are applied
    And invalid notify mode, channel and poll interval are rejected with their key names
