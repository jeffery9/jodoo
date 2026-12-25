Feature: Internationalization with inline field translations and catalogs

  Scenario: Language fallback and translated field reads
    Given a model with translated char and selection fields
    When a record is created in English and read in an untranslated language
    Then the English source value is returned
    When a JSON catalog is loaded for French
    Then code messages, record values and selection labels resolve in French
    And English reads still return the source values
    When a PO catalog is loaded for German
    Then the PO message resolves in German

  Scenario: Translated field writes stay inline on the record and participate in undo
    Given a model with translated char and selection fields
    When a translated field is written in French and the transaction rolls back
    Then the inline field translation map is stored on the record row
    And neither the English source nor the French translation changes

  Scenario: fields_get translates labels and selection options without changing ACL visibility
    Given a model with translated char and selection fields
    And a field restricted to a privileged group
    When fields_get is called in French as a restricted user
    Then labels and selection options are translated
    And the restricted field remains hidden

  Scenario: Catalog cache reloads on registry generation change
    Given a file-based addon catalog for French
    When the catalog file changes and the registry generation advances
    Then the new generation reads the updated translation
