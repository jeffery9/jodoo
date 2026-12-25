Feature: Server-side QWeb asset pipeline

  Scenario: web.assets_backend serves declared CSS and JS with a content-addressed version
    Given the web addon installed with a data/assets.xml bundle
    When I resolve the web.assets_backend bundle and its HTTP manifest
    Then the bundle lists declared static assets in order with a SHA-256 version
    And versioned asset routes return exact content with immutable cache headers
    And the bundle tags link each asset with its version

  Scenario: Asset bundle routes reject hostile names, versions and indices
    Given the web addon installed with a data/assets.xml bundle
    When I request invalid bundle names, stale versions or out-of-range indices
    Then the routes return 404 or 400 and never read outside the addon static directory

  Scenario: Installed addon manifest assets and component templates join the bundles
    Given addons declaring client component JS, CSS and template XML in their manifests
    When addons are installed and disabled
    Then all web assets follow install state in the bundle, ESM bundles and bootstrap descriptors
