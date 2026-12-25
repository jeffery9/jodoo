Feature: Config hot reload and TLS credential management

  Scenario: Reloadable config publishes request-level changes atomically
    Given a YAML config file watched by JodooConfig reloadable
    When I change server.maxBodyBytes and reload
    Then the new snapshot is published and an unchanged reload is a no-op
    When the file contains an unknown key or a structural port change
    Then the previous valid snapshot is preserved

  Scenario: Server hot reload applies request-level changes and rejects structural changes
    Given a JodooServer attached to a reloadable config
    When I change server.maxBodyBytes in the file
    Then reloadConfigIfChanged publishes the new limit
    When I change server.port in the file
    Then the server keeps its prior configuration

  Scenario: TLS credentials validate PKCS12 keystores with inline file or environment passwords
    Given a PKCS12 keystore with a private key entry
    When I load TLS credentials with an inline password
    Then a TLS context is created and diagnostics omit the secret
    When I supply the password through a file or an environment variable
    Then the credential source is reported accurately
    When the password is wrong or missing or the keystore has no private key
    Then loading fails without exposing secrets
