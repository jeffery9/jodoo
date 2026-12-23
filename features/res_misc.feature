Feature: Other Odoo base res.* reference and system models
  As an Odoo base module consumer
  I want the remaining res.* models declared with their core fields and relations
  So that base data (countries, currencies, languages, banks, logs and settings) is available

  Scenario: All base res.* models are registered
    Given a res-enabled server
    Then the registry contains every base res.* model

  Scenario: Country, state, currency and rate relations are validated
    Given a res-enabled server
    When I create country "US" with code "US", state "CA" with code "CA", currency "USD" with symbol "$" and a rate dated "2026-01-01"
    Then the state belongs to US
    And the rate belongs to USD
    And creating a state without a country is rejected

  Scenario: Bank account sanitization and required holder
    Given a res-enabled server
    When I create a bank "Citi" with bic "CITIUS33" and a partner "Acme" and a bank account "US12 3456 7890"
    Then the account sanitized_acc_number is "US1234567890"
    And the account bank_bic is "CITIUS33"
    And creating an account without a partner is rejected

  Scenario: res.device inherits res.device.log fields
    Given a res-enabled server
    When I create a device log with session "s1" and a device with session "s2"
    Then the device has session_identifier "s2" and platform from res.device.log

  Scenario: Transient settings and API key models hold records
    Given a res-enabled server
    When I create a res.config.settings row and a res.users.apikeys row
    Then both rows are readable by id

  Scenario: /admin exposes res model inventory over HTTP
    Given a res-enabled server
    When I post get_res_models to /admin
    Then the response lists res.partner, res.company, res.users and res.groups
