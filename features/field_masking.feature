Feature: Field masking with dynamic redaction and at-rest protection
  As a security administrator
  I want sensitive fields redacted on read and encrypted at rest
  So that restricted users and database copies never expose raw PII

  Scenario: Dynamic mask policies apply to read, search_read, name_get, read_group and CSV export
    Given a model with email, phone, card and secret fields masked for restricted readers
    When a restricted user reads records through ORM, group, name_get and CSV export
    Then each field is redacted according to its policy
    And a reveal-group user and superuser see the original values

  Scenario: Computed and dot-path reads cannot infer masked values
    Given a masked email field and a computed field derived from it
    When a restricted user reads the computed field or traverses a dot path to the email
    Then neither returns the unmasked value

  Scenario: At-rest AES-GCM encryption and deterministic tokenization are fail-closed
    Given a field protected with AES-GCM envelope encryption and another with deterministic tokenization
    When records are written and read back with the configured keys
    Then stored rows contain no plaintext and round-trip to the original values
    And removing the key fails closed instead of leaking ciphertext

  Scenario: Mask metadata survives meta-model reload
    Given a dynamically declared model with masking policies
    When the meta model reloads declarations
    Then the mask policies and reveal groups remain active

  Scenario: Masked values never reach an agent tool result or its persisted transcript
    Given a restricted user, a masked contact field and a scripted agent provider
    When the provider calls search_read on the masked field
    Then tool results and transcript messages contain only masked values

  Scenario: Key rotation keeps old ciphertext readable while migrating fields to the active version
    Given a field encrypted with an initial masking key
    When the key is rotated and the stored field is migrated through Env
    Then new writes use the active key version and old ciphertext still decrypts
    And a bounded Env migration rewrites only old-version rows with full undo rollback
    And non-superusers cannot rotate keys or migrate fields
