Feature: Pure-JDK XLSX import and export

  Scenario: Export records to XLSX and read back the exact tabular rows
    Given a runtime with records and an XLSX workbook serializer
    When I export selected records to XLSX
    Then the archive is a valid OOXML zip whose first worksheet matches the CSV export
    And XML special characters and control characters are escaped safely

  Scenario: Import XLSX rows atomically with dry-run rollback and hostile archive rejection
    Given an XLSX workbook with new and updated rows
    When I import it with dryRun enabled
    Then no records are created or updated
    When I import it normally
    Then the rows are created and updated atomically
    When a malformed or traversal-bearing archive is imported
    Then loading is rejected without crashing or mutating records
