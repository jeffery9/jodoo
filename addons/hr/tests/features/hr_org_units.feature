# HR addon: organization units, employees, assignment history and org business
# activities (hierarchy validation, reparenting, archiving guards, hiring,
# transfer and headcount) over the generic Store.

Feature: HR organization units and business activities

  Scenario: The hr addon installs its models, methods and access rows and withdraws them on uninstall
    Given the hr addon package is registered
    When ModuleManager installs it and then uninstalls it
    Then org unit, employee and assignment models and their methods are live while installed
    And the package declares three access rows and owned rows are removed on uninstall

  Scenario: Creating organization units maintains a validated hierarchy
    Given a fresh HR runtime
    When an administrator creates a hierarchy of organization units through the HR service
    Then the parent links and root-to-unit paths are stored
    And duplicate codes, blank names or codes and unknown or inactive parents are rejected

  Scenario: Reparenting rejects cycles and archived units while allowing subtree moves
    Given an organization tree with sibling departments
    When a unit is reparented under itself, its descendant or a valid sibling and then archived units participate
    Then cycle moves and archived participants are rejected
    And valid subtree moves update paths

  Scenario: Archiving guards active child units and active employees
    Given units with active child units and an active employee
    When the organization tries to archive units and activate children of archived parents
    Then units with active children or active employees cannot be archived
    And activation requires an active parent
    And archived employees release the guard

  Scenario: Hiring creates active assignments and headcount includes descendants
    Given a company with active users and an organization tree
    When employees are hired into units and a manager is appointed
    Then each hire gets an active assignment
    And headcount aggregates descendants
    And duplicate employee numbers, reused users, inactive units and out-of-subtree managers are rejected

  Scenario: Transferring and ending assignments keeps assignment history and invariants
    Given an employee assigned to a unit
    When the employee is transferred, transferred again, end-assigned and queried for history
    Then each transfer ends the previous assignment and creates a new active one with role inheritance
    And ending the last assignment leaves no active assignment or unit
    And repeated end or same-unit or archived-unit transfers are rejected

  Scenario: Employees adopt the auto-installed built-in resource calendar
    Given the hr addon adopts the auto-installed built-in resource addon
    When an employee adopts a working calendar and a resource-specific leave
    Then working intervals, worked hours and schedule end are delegated to ResourceCalendarService without duplicating rules
    And an employee without a calendar fails closed
