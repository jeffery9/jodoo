# Built-in Odoo-style resource calendar: models, timezone-aware intervals and duration scheduling
# 1:1 correspondence with ResourceCalendarBddTest.java

Feature: Built-in resource calendar
  As an addon or Web Client user
  I want Odoo-compatible calendars, attendances, leaves and pure-JDK scheduling
  So that working hours, timezones, holidays and duration arithmetic share one canonical service

  Scenario: Weekly working hours produce deterministic UTC intervals
    Given a weekly calendar with Monday to Friday attendance from 09:00 to 17:00 UTC
    When I query one full working week
    Then working intervals cover five 8-hour days in deterministic order
    And worked hours are 40 and worked days are 5

  Scenario: Calendar timezone shifts local attendance across a UTC boundary
    Given a calendar in Asia/Tokyo with daily attendance from 23:00 to 01:00
    When I query a single working day
    Then the UTC working interval starts on the previous day at 14:00 and ends at 16:00

  Scenario: Company holidays and resource leaves split a working interval
    Given a weekly calendar with a company holiday from 12:00 to 13:00
    And a resource-specific leave from 15:00 to 16:00
    When I query that working day for the resource
    Then the working interval is split into three intervals around the leaves
    And another resource only sees the company holiday split

  Scenario: Date-bounded attendance exceptions override weekly attendance
    Given a weekly calendar from Monday to Friday 09:00 to 17:00
    And a date-bounded Saturday attendance from 10:00 to 12:00
    When I query that week
    Then worked hours are 42 and worked days are 6

  Scenario: Two-week calendars alternate week_type attendance
    Given a two-week calendar with week_type 0 on 09:00 to 12:00 and week_type 1 on 14:00 to 17:00
    When I query two consecutive Mondays in different ISO week parities
    Then each Monday uses the attendance of its own week_type

  Scenario: Duration arithmetic and next working moment respect working intervals
    Given a weekly calendar from Monday to Friday 09:00 to 17:00
    When I schedule 10 hours from Monday 09:00
    Then the end is Tuesday 11:00
    And the next working moment after Saturday 10:00 is Monday 09:00

  Scenario: Zero, negative, out-of-range and inverted inputs fail closed without changing generation
    Given a weekly calendar with Monday to Friday attendance from 09:00 to 17:00
    When I declare invalid attendance, leave, timezone or unbounded interval inputs
    Then bounded IllegalArgumentException errors are raised and the registry generation is unchanged

  Scenario: Company isolation scopes global leaves and company checks
    Given two calendars in different companies and a global leave for the first company
    When I query working hours on both calendars and check company consistency
    Then only the first company calendar is affected by the global leave
    And a non-superuser cannot create a calendar referencing the other company
