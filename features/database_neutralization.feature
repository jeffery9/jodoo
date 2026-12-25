Feature: Database neutralization (is_neutralized test mode)
  As a database administrator
  I want a persisted kill switch on production copies
  So that local ORM testing never reaches external integrations

  Scenario: Neutralized database blocks egress and inbound at the shared choke point
    Given a database with IR config parameters installed
    When I neutralize the database with actor "admin"
    Then is_neutralized is true and outbound and inbound assertions fail with a clear diagnostic
    And local ORM reads and writes continue to work

  Scenario: Restoration re-enables integrations and audits every transition
    Given a neutralized database
    When I restore the database with actor "admin"
    Then is_neutralized is false and integration assertions succeed
    And the audit log records actor, previous state, new state and timestamp

  Scenario: Sudo cannot bypass neutralization and health reports the state
    Given a neutralized database
    When a superuser calls the shared integration choke point
    Then the egress is still blocked
    And /health reports is_neutralized true

  Scenario: Startup config override blocks Env-free providers and live reload rejects the flag
    Given a startup config override setting neutralization
    Then AI provider egress and registry signal publication are blocked
    And R31 live config reload rejects database.is_neutralized
