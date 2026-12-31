# Project management and service resource management addon: projects, tasks,
# service catalog, service resources and resource allocations with views,
# actions, menus, demo data, HTTP controllers and addon-owned Java business
# methods.

Feature: Project management with service resource management

  Scenario: Project management addon exposes views, actions, menus, demo data and assets
    Given the project addon package is installed with its project management data and web
    When I load the project, service, resource and assignment views, menus and assets
    Then primary list, form and search views for the five models resolve with real fields and action buttons
    And the Project Management root menu groups the project, task, service, resource and allocation menus
    And demo data creates projects, tasks, services, resources and allocations on demand
    And uninstalling the addon withdraws its project management models, views, actions, menus and assets

  Scenario: Project lifecycle, service costing and service resource allocation work through Java business methods
    Given project, service, resource and task records in the project addon runtime
    When I assign a service resource to the task and complete the allocation and project lifecycle
    Then the allocation fills project and service links and adds completed hours to the task effective hours
    And the service quote and resource workload summaries reflect rates, hours and capacity
    And project summaries expose task, allocation and hour totals and reject completion while open tasks exist

  Scenario: Project management endpoints and access rules enforce authentication and permissions
    Given a project management runtime with ACL enabled and project management records
    When I call project, resource, service and allocation endpoints with valid and invalid callers
    Then authenticated mutations update assignment state and reject missing uid or archived resources
    And public summary endpoints return project, resource workload and service quote results

  Scenario: Service resources and allocations adopt the built-in resource calendar
    Given the project addon adopts the auto-installed built-in resource addon
    When a service resource adopts a working calendar and an allocation is planned for it
    Then working intervals, worked hours, worked days, next working moment and duration scheduling are delegated to ResourceCalendarService
    And the allocation planned end uses the assigned resource calendar without duplicating scheduling rules
    And a resource without a working calendar fails closed
