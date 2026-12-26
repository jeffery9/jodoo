Feature: JDBC prefix-domain query pushdown

  Scenario: Selective prefix domains use one parameterised candidate query without a whole-model scan
    Given a JDBC store with 40 items and an equality domain on a stored field
    When I search with an AND prefix domain of equality and in leaves
    Then the candidates come from a single parameterised JSONB WHERE query
    And no whole-model row scan is executed
    And the results match an in-memory store

  Scenario: Numeric comparisons, ORDER BY and LIMIT are pushed into SQL when the domain is exact
    Given a JDBC store with 40 items carrying numeric and text fields
    When I search with a numeric comparison domain, an order and a limit
    Then the candidate SQL contains bound numeric predicates, ORDER BY and LIMIT
    And the selected rows match an in-memory store

  Scenario: Exact disjunctive domains are pushed into candidate SQL with ORDER BY and LIMIT
    Given a JDBC store with 40 items and a disjunctive domain
    When I search with an order and a limit
    Then the candidate SQL contains OR branches and LIMIT
    And no whole-model row scan is executed
    And the selected rows match an in-memory store

  Scenario: NOT and unsupported dot-path terms widen the candidate set without pushing LIMIT
    Given a JDBC store with 40 items and a widening domain
    When I search with an order and a limit
    Then the candidate SQL has no LIMIT clause
    And the selected rows match an in-memory store

  Scenario: Dot-path domains over stored many2one hops use correlated SQL without pushing LIMIT
    Given a JDBC store with sale orders, order lines and partners
    When I search with one-hop and two-hop dot-path domains, an order and a limit
    Then the candidate SQL contains correlated EXISTS subqueries with bound model and field parameters
    And no whole-model row scan is executed
    And no LIMIT clause is pushed
    And the results match an in-memory store

  Scenario: Record-rule predicates narrow the candidate SQL without weakening enforcement
    Given a JDBC store with a record rule on qty
    When a restricted user searches with a domain, an order and a limit
    Then the candidate SQL contains the bound rule predicate and no LIMIT clause
    And no whole-model row scan is executed
    And the results match an in-memory store with the same rule

  Scenario: A disjunction exceeding the branch budget widens without pushing LIMIT
    Given a JDBC store with 40 items and 40 disjunctive equality branches
    When I search with an order and a limit
    Then the candidate SQL has no LIMIT clause
    And the results match an in-memory store

  Scenario: LIKE and ILIKE predicates are pushed into bound JSONB WHERE clauses
    Given a JDBC store with 40 items carrying text names
    When I search with like, ilike, not like and escaped wildcard domains
    Then the candidate SQL contains bound LIKE patterns with ESCAPE and no LIMIT
    And no whole-model row scan is executed
    And the results match an in-memory store

  Scenario: Hostile domain values stay bound parameters in pushed-down SQL
    Given a JDBC store with hostile domain values
    When I run a search with those values
    Then the executed SQL contains the hostile values only as bound parameters
    And the search returns no rows

  Scenario: Exact count domains use one parameterised SQL COUNT and widening domains fall back
    Given a JDBC store with 40 items
    When I count exact and widening domains
    Then exact domains use one parameterised SQL COUNT, widening domains fall back to candidate evaluation, and both match an in-memory store

  Scenario: Dot-path expression ordering is pushed into correlated SQL ORDER BY subqueries
    Given a JDBC store with sale orders, order lines and partners
    When I search with one-hop and two-hop dot-path order terms
    Then the candidate SQL contains correlated scalar subqueries in ORDER BY with bound model and field parameters
    And no LIMIT clause is pushed for dot-path ordering
    And no whole-model row scan is executed
    And the results match an in-memory store

  Scenario: child_of over a materialized parent_path uses bound prefix candidate SQL
    Given a JDBC store with a self-referential hierarchy carrying a materialized parent_path
    When I search with single-root, multi-root and conjoined child_of domains
    Then the candidate SQL contains bound parent_path prefix LIKE predicates with ESCAPE
    And no whole-model row scan is executed and no LIMIT clause is pushed
    And the results match an in-memory store
    And a hostile anchor containing LIKE wildcards stays escaped and bound
    And parent_of domains use bound reverse-prefix equality predicates without a whole-model scan

  Scenario: read_group aggregates are pushed into one parameterised GROUP BY query for exact domains
    Given a JDBC store with 40 items carrying grouped numeric fields
    When I run read_group over an exact domain with groups and sum, avg, min, max and count aggregates
    Then one parameterised SQL GROUP BY query returns the groups without a whole-model row scan
    And ungrouped and paged aggregations match an in-memory store
    And non-exact domains fall back to candidate evaluation without pushing aggregation
