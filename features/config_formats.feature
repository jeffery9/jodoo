Feature: Config formats, CLI overrides and secret masking

  Scenario: JSON config supports nested and flat dotted keys
    Given a UTF-8 JSON config file with nested server and ai sections
    When I load it through JodooConfig
    Then the effective values match the equivalent properties file
    When the JSON is malformed or contains a sequence
    Then loading is rejected

  Scenario: TOML config supports tables, quoted strings and comments
    Given a UTF-8 TOML config file with server and ai.provider tables
    When I load it through JodooConfig
    Then table keys and scalar values are resolved strictly
    When a TOML table is unsupported
    Then loading is rejected

  Scenario: YAML config supports indentation-nested maps and quotes
    Given a UTF-8 YAML config file with nested server and bus sections
    When I load it through JodooConfig
    Then nested keys and quoted values are resolved strictly
    When YAML contains tabs or sequences
    Then loading is rejected

  Scenario: Effective configuration masks secrets and validates unknown keys
    Given a config file containing a keystore password and an AI API key
    When I mask the effective properties
    Then both secrets are replaced while all other keys stay visible
    When a config file contains an unknown key
    Then loading is rejected

  Scenario: Host CLI loads JSON config, applies direct key overrides and masks secrets on check
    Given a JSON config file with a secret key and a host classpath
    When I run JodooServerMain with --check and --server.port override
    Then the printed port is overridden and the secret is masked
