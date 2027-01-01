# Project scheduling: Gantt view, PMP task constraints, resource availability
# and deterministic CPM scheduling for the project addon.

Feature: Project scheduling with Gantt, task constraints and resource availability

  Scenario: Dependency constraints distinguish mandatory, discretionary, internal and external edges with lead and lag
    Given a project scheduling runtime with projects, tasks and service resources
    When I declare internal mandatory and discretionary dependencies and an external dependency with FS, SS, FF, SF relations and lead or lag days
    Then mandatory internal edges constrain successor dates while discretionary edges only emit warnings
    And external edges never shift themselves and report a constraint violation when their boundary is crossed
    And lead and lag days adjust successor bounds by working days
    And a cycle in mandatory dependencies fails closed without writing task dates

  Scenario: Schedule date constraints enforce forced dates and start and finish boundaries
    Given a project scheduling runtime with tasks and a working calendar
    When I set must_start_on, must_finish_on, start_no_earlier_than, start_no_later_than, finish_no_earlier_than and finish_no_later_than bounds
    Then forced dates pin the exact task start or finish
    And earliest and latest bounds restrict the computed schedule window
    And due_date acts as a finish ceiling when no explicit date constraint is set
    And conflicting bounds fail closed with constraint_violation diagnostics

  Scenario: Resource availability combines working calendars, capacity and bounded availability windows
    Given a project scheduling runtime with a resource calendar and allocations
    When I add unavailable windows and capacity override windows for a service resource
    Then working intervals come only from ResourceCalendarService
    And effective daily capacity respects the innermost availability window
    And allocations exceeding effective capacity emit resource_conflict diagnostics with exact decimal hours

  Scenario: Resource leveling resolves overloads by extending the finish date while smoothing preserves the critical path
    Given a project scheduling runtime with overloaded resources and a computed critical path
    When I run leveling on a project with resource_policy leveling
    Then overlapping allocations move to feasible slots and the project finish date may extend
    When I run smoothing on a project with resource_policy smoothing
    Then only tasks with positive total float move within their float window
    And the critical path task set and project finish date remain unchanged
    And an unresolvable smoothing conflict leaves dates unchanged and reports resource_conflict

  Scenario: Enterprise environmental factors bound the schedule through blackout windows and calendars
    Given a project scheduling runtime with an organizational calendar and regulatory blackout windows
    When I schedule tasks across blackout dates and non-working calendar days
    Then non-working days and calendar leaves are skipped when counting duration_days
    And a task overlapping an environmental blackout emits an environment_violation diagnostic
    And no task is scheduled inside a blackout window after a successful schedule run

  Scenario: Forward and backward passes compute critical path, total float, free float and ASAP or ALAP dates
    Given a project scheduling runtime with a branching dependency network
    When I run action_schedule on the project tasks
    Then earliest and latest dates follow the topological dependency order
    And float_total_days equals latest start minus earliest start
    And float_free_days respects the earliest start of each successor
    And tasks with zero total float are marked critical
    And scheduling a task in alap mode places it at its latest dates without changing floats

  Scenario: Invalid direct edits and infeasible schedules fail closed without partial writes
    Given a project scheduling runtime with hard date, dependency and resource constraints
    When I write task dates that violate a hard constraint or run a schedule with an infeasible bound
    Then the write or schedule is rejected with a structured diagnostic
    And no task date, float or state is partially persisted

  Scenario: Gantt view data, actions, menus and access control are exposed by the project addon
    Given the project addon with its Gantt view, action, menu and ACL declarations
    When I load the Gantt view description and call project.task.gantt_data
    Then the gantt view resolves the project_gantt js_class through the webclient view stack
    And gantt_data returns tasks, dependencies, constraints, resource_load and diagnostics in one payload
    And control panel validation and scheduling methods are reachable through call_kw and controller routes
    And callers without read access receive no task, dependency or diagnostic data
