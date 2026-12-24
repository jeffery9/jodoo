# SQL injection defenses across the JDBC store, HTTP/RPC entry points and connection config.
# Record rows are bound as parameters of fixed SQL templates; there is no DDL per runtime
# model and no string concatenation of untrusted values into SQL statements.

Feature: SQL injection protection
  As a jodoo operator exposing the JSON-RPC and web APIs
  I want every database value bound as a prepared-statement parameter and every raw SQL configuration surface restricted
  So that hostile model names, domains, field values and channel strings cannot alter SQL semantics

  Scenario: JDBC store binds hostile model identifiers and record values as parameters
    Given a JDBC store backed by a fresh in-memory database
    When I store, read, list, allocate ids and delete records with model names and JSON payloads containing SQL metacharacters
    Then every executed statement is a fixed parameterized SQL template
    And hostile strings appear only in bound parameters and never in SQL text
    And unrelated models and rows remain intact

  Scenario: Web and JSON-RPC inputs never interpolate into SQL statements
    Given a JDBC store with an installed web application and sample partner rows
    When I send SQL payloads through domains, field values, model names and call_kw arguments
    Then no unexpected SQL statement is executed and no row outside the allowed model is modified
    And literal quoted values round-trip without executing SQL

  Scenario: Notify channels and connection validation queries reject SQL metacharacters
    Given a JDBC database with sample rows
    When I configure notify channels and connection validation queries containing SQL injection payloads
    Then stacked statements, comments, quotes and non-SELECT validation queries are rejected
    And valid read-only SELECT probes and safe lowercase channel identifiers remain accepted

  Scenario: Odoo-style cursor rejects stacked statements, comments and parameter mismatches
    Given a JDBC store with an installed web application and sample partner rows
    When I use an Env-bound cursor with stacked statements, comments, unsupported verbs and mogrify literals
    Then only single parameterized statements are executed and hostile literals remain escaped inspection text
