Feature: Multiple databases and dbfilter routing

  Scenario: Database catalog lists, creates, checks and drops isolated databases
    Given a database catalog with alpha and beta
    When I list, check existence, create gamma and drop gamma
    Then catalog operations reflect each change and hostile names are rejected

  Scenario: Two databases hold isolated modules and rows
    Given a database manager with alpha and beta
    When I add a model and a row only to alpha
    Then beta has neither that model nor that row
    And each holder owns a distinct Store and RegistryManager

  Scenario: dbfilter allows permitted databases and rejects hostile or unmatched names
    Given a database manager with an allow-list dbfilter
    When I list databases and resolve permitted and rejected names
    Then only permitted databases are listed and hostile names are rejected

  Scenario: HTTP routes resolve per-request db through the database selector
    Given a running JodooServer with multi-database routing
    When I call the database list and selector endpoints
    Then they return the visible databases
    When I call /jsonrpc with db=alpha and db=beta
    Then each request reaches its isolated Store
    And a rejected db name returns an error

  Scenario: Pinned single database keeps single-db compatibility
    Given a database manager pinned to alpha
    When I route a request with no db or with db=alpha
    Then it reaches alpha's holder
    And any other db name is rejected
