Feature: IR view arch_db, arch_fs, translation and postprocess

  Scenario: arch_db mirrors arch, arch_fs loads a classpath arch and arch_prev exposes the raw root
    Given an ir.ui.view created with arch_db
    When I read the view arch and call get_view
    Then arch and arch_db stay mirrored and arch_prev holds the raw root arch
    When I create a view with arch_fs pointing to an addon data XML
    Then the arch is loaded from that classpath resource
    When I create a view with a traversal arch_fs path
    Then the path is rejected

  Scenario: get_view translates arch attributes using the active language catalog
    Given a view with a string label and a French catalog
    When I call get_view with lang fr_FR
    Then the returned arch contains the French label
    And no ir.translation records are created

  Scenario: postprocess removes elements whose groups deny the caller
    Given a view with a groups-restricted field and two users
    When I call get_view for the denied user with postprocess enabled
    Then the restricted field is absent from the returned arch
    When I call get_view with postprocess disabled or as superuser
    Then the restricted field is present
