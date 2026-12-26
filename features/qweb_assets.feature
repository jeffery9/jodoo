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

  Scenario: Odoo asset directives and ir.asset records order the bundle
    Given ir.asset records and XML asset directives for web.assets_backend
    When the bundle request collects all associated records
    Then declaration level, manifest order, sequence and positional directives determine the file list

  Scenario: The include directive reuses a child bundle's declarations
    Given a bundle that includes a child bundle
    When the server assembles the file list
    Then include reuses the child declarations and the module manifest sees both bundles

  Scenario: Bundle products live in ir.attachment with checksum URLs
    Given the resolved web.assets_backend bundle
    When I request compiled js/css and the qweb controller
    Then products live in ir.attachment with checksum URLs, debug=assets skips minification, SCSS compiles to CSS and XML templates are concatenated unminified

  Scenario: JavaScript order is purely declarative
    Given JS files declaring module dependencies
    When the bundler assembles the file list
    Then the order comes only from declarations and the browser loader resolves dependencies

  Scenario: The web addon declares its bundles in an [assets] table
    Given the web addon declaring an [assets] table in manifest.toml
    When the backend bundle resolves
    Then ordered path lists, inferred kinds and inline-table directives replace XML asset declarations

  Scenario: ir.asset records stay consistent across all bundle routes
    Given an active ir.asset record
    When manifest, versioned, shortcut, qweb and bootstrap routes are requested
    Then every route resolves the same record-aware bundle
