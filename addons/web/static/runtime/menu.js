(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};

  /** Parses Odoo's flat menu map into hierarchical apps, sections and actionable items. */
  class MenuTree {
    constructor(menus) {
      this.raw = MenuTree.normalize(menus) || {};
      this.apps = this.parse();
    }

    /** Normalizes Odoo's load_menus envelope { root: "root", menus: {...} } into a flat map. */
    static normalize(menus) {
      const raw = menus || {};
      return raw.menus && typeof raw.menus === "object" && typeof raw.root === "string"
        ? raw.menus : raw;
    }

    static actionIdOf(raw) {
      if (typeof raw === "number" && Number.isFinite(raw)) return raw;
      if (typeof raw === "string") {
        const match = raw.match(/\d+/);
        return match ? Number(match[0]) : null;
      }
      return null;
    }

    static actionOf(node) {
      if (!node) return null;
      const id = MenuTree.actionIdOf(node.action_id);
      if (id === null || !node.action_model) return null;
      return { action_model: node.action_model, action_id: id };
    }

    parse() {
      const raw = this.raw;
      const node = (id) => raw[String(id)];
      const collect = (ids, seen) => {
        const items = [];
        for (const id of ids || []) {
          const current = node(id);
          if (!current) continue;
          const action = MenuTree.actionOf(current);
          if (action && !seen.has(action.action_id)) {
            seen.add(action.action_id);
            items.push({ id: current.id ?? Number(id), name: current.name, action: action });
          }
          items.push(...collect(current.children || [], seen));
        }
        return items;
      };
      const apps = [];
      const roots = (raw.root && raw.root.children) || [];
      for (const mid of roots) {
        const app = node(mid);
        if (!app) continue;
        const seen = new Set();
        const subsections = (app.children || []).map((cid) => {
          const sub = node(cid);
          if (!sub) return null;
          const items = collect(sub.children || [], seen);
          const action = MenuTree.actionOf(sub);
          if (!items.length && !action) return null;
          if (!items.length && action) seen.add(action.action_id);
          return { id: sub.id ?? Number(cid), title: sub.name, action: action, items: items };
        }).filter(Boolean);
        const appAction = MenuTree.actionOf(app)
          || (subsections.find((s) => s.items.length) || {}).items?.[0]?.action
          || subsections.find((s) => s.action)?.action || null;
        apps.push({ id: app.id ?? Number(mid), name: app.name,
          action: appAction, subsections: subsections });
      }
      return apps;
    }

    firstActionableItem(app) {
      if (!app) return null;
      for (const section of app.subsections || []) {
        for (const item of section.items || []) if (item.action) return item;
        if (section.action) return { id: section.id, name: section.title, action: section.action };
      }
      return app.action ? { id: app.id, name: app.name, action: app.action } : null;
    }

    findMenuItemById(id) {
      const target = String(id);
      for (const app of this.apps) {
        if (String(app.id) === target) {
          const item = this.firstActionableItem(app) || { id: app.id, name: app.name, action: app.action };
          return { app: app, item: item };
        }
        for (const section of app.subsections || []) {
          if (String(section.id) === target && section.action)
            return { app: app, item: { id: section.id, name: section.title, action: section.action } };
          for (const item of section.items || [])
            if (String(item.id) === target) return { app: app, item: item };
        }
      }
      return null;
    }

    findMenuEntryByActionId(id) {
      const target = Number(id);
      for (const app of this.apps) {
        for (const section of app.subsections || []) {
          if (section.action && section.action.action_id === target)
            return { app: app, item: { id: section.id, name: section.title, action: section.action } };
          for (const item of section.items || [])
            if (item.action && item.action.action_id === target)
              return { app: app, item: item };
        }
      }
      return null;
    }
  }

  runtime.MenuTree = MenuTree;
})();
