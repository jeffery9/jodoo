# R44 Font Awesome icon declarations: allowlisted fa-* specs resolve to local
# offline SVG glyphs in SSR and hydrated client with identical markup, while
# lucide:* and Unicode glyph fallbacks stay unchanged.

Feature: Font Awesome icon declarations
  As a jodoo addon and view author
  I want Odoo-style fa icon declarations in menus, actions and buttons
  So that icons render identically in SSR and client without external assets

  Scenario: Allowlisted fa specs render the same markup in SSR and client
    Given an ir.ui.menu app declaring "fa fa-user", "fa-solid fa-check" and shorthand "fa-calendar"
    When the shell is rendered by SsrRenderer and by the client icon resolver
    Then each spec resolves to the same allowlisted <i class="fa fa-name" aria-hidden="true"></i> markup
    And the local stylesheet carries the matching offline SVG glyphs

  Scenario: Lucide and Unicode glyph fallbacks stay unchanged
    Given lucide specs, plain Unicode glyphs and unknown view modes
    When the icon resolver is called with each fallback
    Then the original initial-letter or glyph fallback is emitted unchanged

  Scenario: Hostile and unknown icon specs fail closed
    Given malformed, overlong, unknown-name and script-bearing icon specs
    When the icon resolver is called with those specs
    Then the fallback is emitted with no raw markup, inline CSS or external URL

  Scenario: Action and button icons resolve through the same allowlist
    Given an ir.actions.actions icon and a view button icon attribute
    When the action is loaded and the button spec is compiled
    Then the allowlisted fa spec is preserved and resolved by the shared resolver

  Scenario: PDF rendering and web addon uninstall stay offline and deterministic
    Given a report containing an fa icon declaration and the installed web addon
    When the report is rendered with the minimal JDK PDF renderer
    Then rendering stays offline and deterministic with no external resource
    And uninstalling the web addon returns 404 for static assets
