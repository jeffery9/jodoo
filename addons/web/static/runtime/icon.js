const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /** Names backed by the locally bundled offline SVG glyphs in app.css. */
  const FA_ICON_NAMES = new Set([
    "user", "users", "check", "check-square", "times", "plus", "edit", "trash",
    "search", "cog", "star", "calendar", "database", "bell", "envelope", "folder",
    "tag", "home", "file", "list", "bar-chart", "th-large", "table", "lock"
  ]);
  const FAMILY = /^(?:fa|fas|far|fab|fa-solid|fa-regular|fa-brands)$/;
  const NAME = /^fa-([a-z0-9-]{1,40})$/;

  /** Parses an Odoo fa icon spec into its allowlisted icon name, or null. */
  function parseFaIcon(spec) {
    if (spec == null) return null;
    const text = String(spec).trim().toLowerCase();
    if (!text || text.length > 64) return null;
    const parts = text.split(/\s+/);
    let name;
    if (parts.length === 1) {
      const m = NAME.exec(parts[0]);
      if (!m) return null;
      name = m[1];
    } else if (parts.length === 2 && FAMILY.test(parts[0])) {
      const m = NAME.exec(parts[1]);
      if (!m) return null;
      name = m[1];
    } else return null;
    return FA_ICON_NAMES.has(name) ? name : null;
  }

  /** Shared icon markup resolver; returns the caller's fallback for non-fa specs. */
  function iconHtml(spec, fallbackHtml) {
    const name = parseFaIcon(spec);
    if (!name) return fallbackHtml === undefined ? "" : fallbackHtml;
    return '<i class="fa fa-' + name + '" aria-hidden="true"></i>';
  }

  /** DOM icon builder for safe node composition; null when the spec is not allowlisted. */
  function iconElement(spec) {
    const name = parseFaIcon(spec);
    if (!name) return null;
    const icon = document.createElement("i");
    icon.className = "fa fa-" + name;
    icon.setAttribute("aria-hidden", "true");
    return icon;
  }

  runtime.FA_ICON_NAMES = FA_ICON_NAMES;
  runtime.parseFaIcon = parseFaIcon;
  runtime.iconHtml = iconHtml;
  runtime.iconElement = iconElement;
export { FA_ICON_NAMES, parseFaIcon, iconHtml, iconElement };
