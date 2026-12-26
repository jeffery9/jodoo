# R45 addon-owned test management: each addon declares its Java and JavaScript
# tests in manifest.toml, discovered deterministically and isolated from the
# production classpath and from the browser static asset boundary.

Feature: Addon-owned Java and JavaScript tests
  As an addon author
  I want my Java and JavaScript regression tests to live inside my addon package
  So that ./run-tests.sh discovers them alongside core tests without exposing them at runtime

  Scenario: A manifest declares addon Java and JavaScript tests
    Given an addon manifest with a [tests] section declaring Java and JavaScript test files
    When test declarations are read through AddonPackage
    Then both ordered path lists are returned in deterministic addon order

  Scenario: Hostile test declarations fail closed
    Given a manifest declaring path traversal, absolute paths, symlink escapes or unknown extensions
    When the test declarations are validated
    Then an IllegalArgumentException is raised and the registry generation is unchanged

  Scenario: Addon tests are never served as browser assets
    Given the todo addon is installed with declared Java and JavaScript tests
    When the web app is asked for /web/addons/todo/tests/...
    Then every test path returns 404 and no test source is copied into out/addons

  Scenario: Disabled or unresolvable addons are excluded from test discovery
    Given discovered addons with one installable=false manifest and one depending on a missing addon
    When test addon names are resolved
    Then only installable addons with resolvable dependencies contribute tests
