# Web Design System

**Status**: Authoritative design reference for the jodoo Web Client
**Scope**: Visual language, tokens, surfaces, icons, component composition, and interaction patterns
**Related documents**: `docs/WEB-CLIENT-SPEC.md` (functional/protocol contract), `docs/WEB-CLIENT-CONFORMANCE.md` (conformance register), `docs/WEB-ADDON.md` (addon packaging), `AGENTS.md` §3 invariant 43 (componentization)

## 1. Purpose and Principles

This document codifies the UI/UX decisions currently implemented in `addons/web/static/` so future work stays coherent. It is derived from the code, not from a separate mockup: `app.css`, `runtime/chrome.js`, `runtime/icon.js`, `runtime/shell.js`, `index.html`, and `addons/web/static/src/xml/web_views.xml` are the source of truth.

1. **Odoo 20 contract first**: layout, menu semantics, actions, and views follow Odoo 20; visual polish never changes route, payload, or accessibility contracts.
2. **One brand primary**: the Odoo Community blue-purple `#71639E` stays the identity color. Frosted glass and rounded surfaces add depth without introducing new brand hues.
3. **Token-only coloring**: every color, radius, shadow, blur, and motion curve is declared as a CSS custom property in `:root` or `[data-theme="dark"]`; components never hardcode theme colors.
4. **Material hierarchy**: solid primary for the top bar (contrast for white text), translucent frosted glass for Home cards and floating overlays, solid or subtly tinted surfaces for content sheets.
5. **Restrained motion**: short, easing-based transitions and one entrance keyframe; every animation is disabled under `prefers-reduced-motion: reduce`.
6. **Clean room**: original CSS, original icons, and allowlisted offline SVG glyphs. No third-party icons, templates, trademarks, or copied UI kits.

## 2. Design Tokens

### 2.1 Brand and semantic colors

| Token | Light | Dark | Role |
| :--- | :--- | :--- | :--- |
| `--odoo-purple` | `#71639E` | `#5B4F80` | Top bar, primary buttons, focus outline, app icon base |
| `--odoo-purple-dark` | `#5B4F80` | `#463D63` | Bar border, primary hover |
| `--odoo-purple-soft` | `#EFECF7` | `#33304A` | Selected rows, active soft fills |
| `--accent` / `--primary` / `--link` | `#71639E` | `#A99CD4` / `#A99CD4` / `#C4BAE5` | Text accents, links, controls |
| `--accent-soft` / `--accent-ink` | `#EFECF7` / `#5B4F80` | `#33304A` / `#E4DEF5` | Hover menu items, selection text |
| `--surface` / `--surface-alt` | `#FFFFFF` / `#F8F9FA` | `#23232A` / `#2B2B33` | Content sheets, nested surfaces |
| `--bg` / `--panel` | `#F8F9FA` | `#1A1A1F` / `#2B2B33` | Page canvas, panels |
| `--border` / `--ink` / `--muted` | `#DFDFDF` / `#4C4C4C` / `#7C7B7A` | `#3E3E48` / `#E8E8EC` / `#A6A6B0` | Dividers, primary text, secondary text |
| `--ok` / `--warn` / `--error` | `#008000` / `#B45309` / `#C62828` | `#56D68A` / `#F5C451` / `#F28B82` | Feedback states, paired with `*-bg` tokens |

The dark theme deliberately uses a **deep** purple bar (`#5B4F80`) while keeping light lavender `--accent` for text and links; this preserves >= 4.5:1 contrast for white bar labels instead of tinting the bar with a light purple.

### 2.2 Shape, elevation, glass, and motion

| Token | Light | Dark | Role |
| :--- | :--- | :--- | :--- |
| `--radius` | `10px` | `10px` | Sheets, list container, inputs |
| `--radius-sm` | `7px` | `7px` | Fields, composer textarea |
| `--radius-pill` | `999px` | `999px` | Primary/toolbar/object buttons, segmented control, statusbar pills, search inputs |
| `--topbar-h` | `46px` | `46px` | Single-row navbar height |
| `--shadow` | `0 1px 2px rgba(40,32,66,.05), 0 4px 14px rgba(40,32,66,.06)` | `0 1px 2px rgba(0,0,0,.3), 0 6px 18px rgba(0,0,0,.28)` | Resting controls and sheets |
| `--shadow-lg` | `0 18px 48px rgba(40,32,66,.16), 0 2px 6px rgba(40,32,66,.08)` | `0 20px 56px rgba(0,0,0,.6), 0 2px 8px rgba(0,0,0,.4)` | Dropdowns, dialogs, command palette, drawer |
| `--glass-bg` | `rgba(255,255,255,.82)` | `rgba(35,35,42,.78)` | Home app cards |
| `--glass-panel` | `rgba(255,255,255,.9)` | `rgba(43,43,51,.9)` | Dropdowns, modal, palette, drawer |
| `--glass-border` | `rgba(255,255,255,.68)` | `rgba(255,255,255,.14)` | Glass edge and inset highlight |
| `--glass-blur` | `16px` | `16px` | `backdrop-filter: blur(var(--glass-blur)) saturate(140%)` |
| `--ring` | `rgba(113,99,158,.18)` | `rgba(169,156,212,.22)` | Focus halo |
| `--scrollbar` | `rgba(113,99,158,.28)` | `rgba(169,156,212,.3)` | Thin rounded scrollbar thumb |
| `--ease` | `cubic-bezier(.22,1,.36,1)` | same | Hover, elevation, and entrance transitions |

Chart/categorical colors `--c1`–`--c11` remain the Odoo 20 categorical palette for graphs and avatars; they are never used as theme chrome.

### 2.3 Typography

- Font stack: `"Lato", -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif`, `14px/1.5`, with `-webkit-font-smoothing: antialiased` and `-moz-osx-font-smoothing: grayscale`.
- App card headings: `15px/700`, `letter-spacing: -.01em`.
- List headers: `11px/700`, uppercase, `letter-spacing: .06em`, `--muted`.
- Group labels: `12px/700`, uppercase, `letter-spacing: .03em`.
- `::selection` uses `--odoo-purple-soft` with `--accent-ink`.

## 3. Surface and Material System

| Surface | Treatment | Rationale |
| :--- | :--- | :--- |
| Top bar `.topbar.o_main_navbar` | Solid `--odoo-purple` with a subtle vertical gradient and `inset 0 1px 0 rgba(255,255,255,.18)` highlight | White nav labels require opaque purple over any scrolled content; the inset highlight supplies the glass edge cue |
| Home canvas `body.o_home_menu` | Purple radial ambient glows of the same brand hue; `.apps` and `.workspace` transparent in Home mode | Gives the frosted cards something to blur without introducing a new hue |
| Home card `.card.o_app_card` | `--glass-bg`, `backdrop-filter`, `14px` radius, `1px solid --glass-border`, inset top highlight, purple-tinted shadow, `translateY(-2px)` on hover | macOS/iOS-inspired layered card with restrained elevation |
| App icon tile `.o_app_icon` | `72px` squircle (`16px` radius), brand gradient, inset highlight, `0 8px 20px` shadow | Consistent visual anchor for every app |
| Floating overlays | `--glass-panel`, `backdrop-filter`, `--glass-border`, `inset` highlight + `--shadow-lg`, `surface-in` `.2s` entrance | Dropdowns, modal, command palette, drawer read as system-level layers |
| Content sheets `.o_list_view`, `.o_form_sheet` | `--surface`, `--radius`, `--border`, `--shadow`; selected list rows add `inset 3px 0 0 var(--odoo-purple)` | Crisp data density with a clear selection indicator |

## 4. Icons and Imagery

- **Built-in default app icon**: `addons/web/static/img/default_icon_app.png` (128×128 original purple gradient squircle with a four-square grid), served at `/web/static/img/default_icon_app.png` by `WebApp` and referenced by `MenuService.DEFAULT_ICON_PATH`.
- **Root menu fallback**: `MenuService.loadMenus` and `loadWebMenus` return `DEFAULT_ICON_PATH` when `web_icon_data` is blank.
- **Addon fallback**: `ir.module.module.icon` defaults to `DEFAULT_ICON_PATH`, and `IrModuleService.sync` applies the same fallback when the manifest declares no icon.
- **Client resolution order** (`AppsGrid.appIconMarkup`): allowlisted `fa-*` spec -> validated `webIconData` (safe `data:image/(png|jpeg|webp);base64,...` or same-origin `/web/(static/img|content|image)/...` path, max 200 KB, no `..`) -> `DEFAULT_ICON_PATH` -> escaped first-letter fallback. Unsafe values never reach `src`.
- **Allowlisted glyphs**: `runtime/icon.js` maps `fa-*` names to offline CSS masks in `app.css`; unknown specs are treated as absent, not injected as raw HTML.
- **Avatar**: CSP-safe `safeAvatarSrc()` on the client and `WebClientProtocol.safeAvatar()` on the server; only safe data image URLs or same-origin `/web/content/...`, `/web/image/...`.

## 5. Component Architecture

- Every UI unit is a first-class `runtime.Component` with an external QWeb template registered by `t-name` in `addons/web/static/src/xml/web_views.xml` and referenced through `static get template()` (AGENTS.md invariant 43).
- Complex components compose children into `[data-slot="name"]` hosts via `Component.add(child, "slot")`; children never query parent DOM or global `document`.
- Shell outlets are declared once in `addons/web/static/index.html` via `data-shell-surface`: `chrome.app_switcher`, `chrome.navbar`, `chrome.control_panel`, `chrome.workspace`, `chrome.user_menu`, `chrome.status_bar`, `chrome.command_palette`, `chrome.dialogs`, `chrome.drawer`.
- Systray components register in `registry.category("systray")` with `Component` and `isDisplayed`; `web.NavBar` renders them into `data-slot="systray:<key>"` (e.g. `web.user_menu`, `web.company_switcher`). User dropdown entries such as `web.profile` and `web.about` register in `registry.category("user_menu")`.
- Canonical templates include `web.AppsGrid`, `web.NavBar`, `web.MenuNav`, `web.CompanySwitcher`, `web.ControlPanel`, `web.ListView`, `web.FormView`, `web.FormChatter`, `web.HtmlEditor`, and `web.About`.

## 6. Interaction Patterns

- **Home vs concrete app**: `body.o_home_menu` marks Home; `body.o_home_menu .o_main_navbar #apps-toggle{display:none}` hides the grid icon on Home, while concrete apps show it to return Home. Home exposes root menus as cards, including `Applications` (`web.menu_applications`), and no `Web` root menu.
- **Applications catalog**: `ir.module.module` list exposes `Activate` / `Deactivate` object buttons gated by `base.group_system`; core modules `base` and `web` cannot be disabled; successful immediate lifecycle actions reload the page to refresh menus and registry generation.
- **Navigation menus**: nested menus with delayed close (`CLOSE_DELAY = 250 ms`) so focus/pointer moving to a sibling does not dismiss the menu.
- **Company switch**: only multi-company users see the systray switcher; `/web/session/switch_company` validates `res.users.company_ids` and updates `allowed_company_ids` without changing uid.
- **User menu**: `My Profile` lives in the avatar dropdown (`action_my_profile`), not as a root app menu.
- **Forms and chatter**: shared `web.HtmlEditor` powers HTML fields and the chatter composer; chatter messages show author, date/time, and message type.
- **Theme**: `runtime.Theme` persists `jodoo_theme` (`light` / `dark`) and sets `data-theme` on `<html>`.

## 7. Motion and Accessibility

- `@keyframes surface-in` (`opacity` + `translateY(-6px) scale(.985)`, `.2s --ease`) animates overlays; Home cards reuse it with a staggered `40ms` delay per card.
- Interactive controls use `.16s–.22s --ease` transitions for color, border, shadow, and small `translateY(-1px/-2px)` elevation.
- `:focus-visible` draws a `2px` purple outline with a `4px --ring` halo; `@media (prefers-reduced-motion: reduce)` collapses all animation and transition durations to `.01ms`.
- Overlays expose `role="dialog"`, `aria-modal="true"`, and `aria-label`; shell status uses `aria-live="polite"`.

## 8. Guardrails

- Strict CSP: no inline `<style>` or inline style attributes; all visuals come from the served `app.css` and offline mask/PNG assets.
- Colors from theme tokens only; never add a new hue to the chrome without extending this document.
- Assets are original and offline; CSS masks, SVG glyphs, and PNG icons are authored in-repo.
- Deterministic ES module bundles (`addons/web/static/esm/web.*.js`) are regenerated by `./run-tests.sh` after any runtime JS change.
- Visual semantics are asserted by `test/js/app-contract.test.js`, `test/js/runtime.test.js`, `test/js/composition.test.js`, and `test/js/app-runtime.test.js`; functional contracts by `features/*.feature` and `test/jodoo/core/bdd/*.java`.

## 9. Verification and Screenshot Baseline

Run `./run-tests.sh` before any UI commit. Capture screenshots from a real browser at `1440x900` (2x scale) with zero console errors. Current baseline (`artifacts/screenshots/`, untracked):

| File | View |
| :--- | :--- |
| `release-0.0.1-01-home-light.png` | Home, light theme, default app icons |
| `release-0.0.1-02-home-dark.png` | Home, dark theme, deep purple bar |
| `release-0.0.1-03-catalog-light.png` | Applications catalog, light theme |
| `release-0.0.1-04-catalog-dark.png` | Applications catalog, dark theme |
| `release-0.0.1-05-user-menu.png` | Frosted user dropdown |
| `release-0.0.1-06-company-switch.png` | Frosted company switcher |
| `release-0.0.1-07-command-palette.png` | Frosted command palette |
| `resource-calendar-01-calendars.png` | Resource Calendar / Calendars list, seeded 40h UTC calendar |
| `resource-calendar-02-calendar-form.png` | Calendar form with `resource.CalendarPanel` weekly attendance grid |
| `resource-calendar-03-leaves.png` | Leaves & Holidays calendar view with a holiday event |
