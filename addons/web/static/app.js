(function () {
  "use strict";
  const sdk = window.jodooSDK;
  if (!sdk) throw new Error("jodoo semantic SDK is not loaded");

  const params = new URLSearchParams(window.location.search);
  let initialUid = Number(params.get("uid")) || Number(localStorage.getItem("jodoo_uid")) || 1;
  const bus = new sdk.EventBus();
  const client = new sdk.RPCClient({ uid: initialUid });
  const session = new sdk.SessionManager(client, bus);
  const actions = new sdk.ActionManager(client);
  const state = {
    session: {}, menus: {}, apps: [], generation: 0,
    activeApp: null, tabs: [], activeTab: null,
    model: null, fields: {}, views: {}, ir: {}, viewType: "list",
    domain: [], filters: [], groupby: [], order: "", limit: 20, offset: 0,
    records: [], total: 0, groupbyField: null
  };

  const $ = (id) => document.getElementById(id);
  const escapeHtml = (v) => String(v == null ? "" : v)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;");

  /** SDK contracts for addon components and browser shell. */
  const components = Object.create(null);
  window.jodooComponents = {
    register(tag, component) {
      if (!tag || !component || typeof component.mount !== "function")
        throw new Error("invalid client component: " + tag);
      if (tag.startsWith("__")) throw new Error("invalid client component tag");
      components[tag] = component;
      return this;
    },
    get(tag) { return components[tag] || null; }
  };

  function notify(message, level) {
    bus.emit("notify", { message: String(message), level: level || "info" });
  }
  bus.on("notify", (entry) => {
    const box = $("notifications");
    if (!box) return;
    const item = document.createElement("div");
    item.className = "toast " + entry.level;
    item.textContent = entry.message;
    box.appendChild(item);
    setTimeout(() => item.remove(), 4000);
  });
  function fail(e) { notify(e && e.message ? e.message : e, "error"); }

  /** Thin compatibility facade over the SDK RPC client. */
  const api = (path) => client.request(path, { uid: session.uid });
  const post = (path, payload) => client.request(path, payload, "POST");
  const rpc = (model, method, args, kwargs) => client.request("/jsonrpc", {
    jsonrpc: "2.0", method: "call",
    params: { model: model, method: method, args: args || [], kwargs: kwargs || {}, context: session.context() }
  }, "POST");
  const dataset = {
    searchRead: (model, domain, fields, sort, limit, offset) =>
      client.request("/web/dataset/search_read", {
        model: model, domain: sdk.Domain.toRPC(sdk.Domain.parse(domain || [])),
        fields: fields, sort: sort, limit: limit, offset: offset, uid: session.uid
      }),
    callKw: (model, method, args, kwargs) =>
      client.request("/web/dataset/call_kw", {
        model: model, method: method, args: args || [], kwargs: kwargs || {}, uid: session.uid
      }, "POST"),
    loadViews: (model, views) =>
      client.request("/web/dataset/load_views", { model: model, views: views, uid: session.uid }),
    readGroup: (model, groupby, domain) =>
      client.request("/web/dataset/read_group", {
        model: model, groupby: groupby, domain: domain || [], uid: session.uid
      })
  };
  function controller(method, path, body) { return client.controller(method, path, body); }

  window.jodoo = {
    escapeHtml, notify, api, post, rpc, dataset, controller,
    openForm, refreshRecords, renderActiveView,
    sdk, bus, actions, session, client, registry: sdk.registry,
    define: sdk.define, require: sdk.require, patch: sdk.patch, unpatch: sdk.unpatch,
    get state() { return state; }
  };

  /* --- Odoo-style core modules exposed to addon scripts via define/require --- */
  sdk.define("web.bus", [], () => bus);
  sdk.define("web.rpc", [], () => client);
  sdk.define("web.session", [], () => session);
  sdk.define("web.actions", [], () => actions);
  sdk.define("web.registry", [], () => sdk.registry);
  sdk.define("web.fields", [], () => sdk.registry.field);
  sdk.define("web.renderers", [], () => sdk.registry.renderer);
  sdk.define("web.core", [], () => ({ bus, client, session, actions, registry: sdk.registry }));
  sdk.define("web.app", [], () => window.jodoo);

  /* --- Field widget registry (dumb presentation, smart record proxy) --- */
  const fieldRegistry = sdk.registry.field;
  fieldRegistry.add("boolean", {
    html(name, meta, value, ro) {
      const checked = value === true || value === "true" || value === 1;
      return '<input type="checkbox" name="' + escapeHtml(name) + '"' + (checked ? " checked" : "") + ro + ">";
    },
    read(el) { return el.checked; }
  });
  fieldRegistry.add("text", {
    html(name, meta, value, ro) {
      return '<textarea name="' + escapeHtml(name) + '"' + ro + ">" + escapeHtml(value) + "</textarea>";
    },
    read(el) { return el.value; }
  });
  fieldRegistry.add("html", {
    html: (name, meta, value, ro) => fieldRegistry.get("text").html(name, meta, value, ro),
    read: (el) => el.value
  });
  fieldRegistry.add("selection", {
    html(name, meta, value, ro) {
      const options = (meta.selection || []).map((s) =>
        '<option value="' + escapeHtml(s[0]) + '"' + (String(value) === String(s[0]) ? " selected" : "") + ">"
        + escapeHtml(s[1] || s[0]) + "</option>").join("");
      return '<select name="' + escapeHtml(name) + '"' + ro + ">" + options + "</select>";
    },
    read(el) { return el.value; }
  });
  fieldRegistry.add("integer", {
    html(name, meta, value, ro, req) {
      return '<input type="number" step="1" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(value) + '"' + ro + req + ">";
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });
  fieldRegistry.add("float", {
    html(name, meta, value, ro, req) {
      return '<input type="number" step="any" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(value) + '"' + ro + req + ">";
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });
  fieldRegistry.add("date", {
    html(name, meta, value, ro, req) {
      return '<input type="date" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(String(value == null ? "" : value).slice(0, 10)) + '"' + ro + req + ">";
    },
    read(el) { return el.value; }
  });
  fieldRegistry.add("datetime", {
    html(name, meta, value, ro, req) {
      return '<input type="datetime-local" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(String(value == null ? "" : value).slice(0, 16)) + '"' + ro + req + ">";
    },
    read(el) { return el.value; }
  });
  fieldRegistry.add("char", {
    html(name, meta, value, ro, req) {
      return '<input type="text" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(value) + '"' + ro + req + ">";
    },
    read(el) { return el.value; }
  });

  function controlHtml(name, meta, value, readonly, required) {
    const widget = fieldRegistry.get(meta.type) || fieldRegistry.get("char");
    const ro = readonly || meta.readonly ? " disabled" : "";
    const req = required || meta.required ? " required" : "";
    return widget.html(name, meta, value == null ? "" : value, ro, req);
  }
  function readControl(el, meta) {
    const widget = fieldRegistry.get(meta.type) || fieldRegistry.get("char");
    return widget.read(el);
  }

  /* --- Shell rendering --- */
  function renderApps() {
    const grid = $("apps");
    grid.innerHTML = state.apps.map((a, i) =>
      '<div class="card" data-app="' + i + '"><h3>' + escapeHtml(a.name)
      + '</h3><p>' + escapeHtml(a.summary || a.category || "") + "</p></div>").join("");
    grid.querySelectorAll(".card").forEach((el) => {
      el.addEventListener("click", () => selectApp(state.apps[Number(el.dataset.app)]));
    });
  }
  function renderNav() {
    const nav = $("nav");
    const root = state.menus.root;
    const ids = (root && root.children) || [];
    const items = ids.map((id) => state.menus[id]).filter(Boolean);
    const chosen = state.activeApp
      ? items.find((m) => String(m.id) === String(state.activeApp.menuId)) : null;
    const list = chosen ? [chosen] : items;
    let html = '<div class="group">' + escapeHtml(chosen ? chosen.name : "Applications") + "</div>";
    for (const m of list) {
      html += '<button type="button" data-menu="' + escapeHtml(m.id) + '">'
        + escapeHtml(m.name) + "</button>";
      for (const cid of m.children || []) {
        const c = state.menus[cid];
        if (c) html += '<button type="button" data-menu="' + escapeHtml(c.id)
          + '" class="sub">' + escapeHtml(c.name) + "</button>";
      }
    }
    nav.innerHTML = html;
    nav.querySelectorAll("button[data-menu]").forEach((el) => {
      el.addEventListener("click", () => openMenu(state.menus[el.dataset.menu]));
    });
  }
  function renderTabs() {
    const bar = $("tabs");
    bar.innerHTML = state.tabs.map((t, i) =>
      '<button type="button" class="tab' + (state.activeTab === i ? " active" : "")
      + '" data-tab="' + i + '">' + escapeHtml(t.title)
      + '<span class="close" data-close="' + i + '">x</span></button>').join("");
    bar.querySelectorAll("button[data-tab]").forEach((el) => {
      el.addEventListener("click", (e) => {
        if (e.target.dataset.close !== undefined) {
          closeTab(Number(e.target.dataset.close));
        } else {
          state.activeTab = Number(el.dataset.tab);
          renderTabs();
          state.tabs[state.activeTab].render();
        }
      });
    });
  }
  function closeTab(index) {
    if (index < 0 || index >= state.tabs.length) return;
    state.tabs.splice(index, 1);
    state.activeTab = state.tabs.length ? Math.min(index, state.tabs.length - 1) : null;
    renderTabs();
    if (state.activeTab == null) $("content").innerHTML = "";
    else state.tabs[state.activeTab].render();
  }
  function openTab(title, renderer) {
    const index = state.tabs.length;
    state.tabs.push({ title: title, render: renderer });
    state.activeTab = index;
    renderTabs();
    renderer();
    return index;
  }
  function renderViewSwitcher() {
    const bar = $("view-switcher");
    const modes = Object.keys(state.views);
    bar.innerHTML = modes.map((m) =>
      '<button type="button" class="' + (state.viewType === m ? "active" : "")
      + '" data-view="' + escapeHtml(m) + '">' + escapeHtml(m) + "</button>").join("");
    bar.querySelectorAll("button[data-view]").forEach((el) => {
      el.addEventListener("click", () => {
        state.viewType = el.dataset.view;
        renderViewSwitcher();
        renderActiveView();
      });
    });
  }
  function renderSearchBar() {
    const bar = $("search-bar");
    const searchIr = state.ir.search;
    const filters = (searchIr && searchIr.children || [])
      .filter((n) => n.tag === "filter" && n.attrs.name)
      .map((n) => ({ name: n.attrs.name }));
    const groupNodes = (searchIr && searchIr.children || [])
      .filter((n) => n.tag === "groupby" && n.attrs.name);
    const activeFilters = filters.length ? filters : state.filters;
    const activeGroups = groupNodes.length
      ? groupNodes.map((n) => ({ name: n.attrs.name, string: n.attrs.string || n.attrs.name }))
      : state.groupby;
    bar.innerHTML = '<input id="search-input" placeholder="Search name...">' +
      '<button type="button" id="search-apply">Search</button>' +
      activeFilters.map((f) =>
        '<button type="button" class="chip" data-filter="' + escapeHtml(f.name) + '">'
        + escapeHtml(f.name) + "</button>").join("") +
      '<select id="group-by"><option value="">Group by</option>' +
      activeGroups.map((g) =>
        '<option value="' + escapeHtml(g.name) + '">' + escapeHtml(g.string) + "</option>").join("") +
      '</select><select id="view-aggregate"><option value="__count">Count</option></select>';
    $("search-apply").addEventListener("click", () => {
      const q = $("search-input").value.trim();
      state.domain = q ? ["&", ["name", "ilike", q]] : [];
      state.offset = 0;
      renderActiveView();
    });
    bar.querySelectorAll("button[data-filter]").forEach((el) => {
      el.addEventListener("click", () => {
        const name = el.dataset.filter;
        state.domain = name === "active" ? [["active", "=", true]] : [];
        state.offset = 0;
        renderActiveView();
      });
    });
    $("group-by").addEventListener("change", (e) => {
      state.groupbyField = e.target.value || null;
      renderActiveView();
    });
  }

  /* --- Action and workspace orchestration --- */
  actions.setDispatcher((act, index) => {
    if (!act) { closeTab(state.tabs.length - 1); return; }
    switch (act.type) {
      case "ir.actions.act_window":
        openTab(act.name || act.res_model,
          () => openView(act.res_model, act.view_mode || "list,form", act.domain || [], act.res_id));
        break;
      case "ir.actions.act_url":
        notify("URL action: " + (act.url || ""), "info");
        break;
      case "ir.actions.client": {
        const comp = components[act.tag];
        if (comp) openTab(act.name || act.tag, () => comp.mount($("content"), act, window.jodoo));
        else notify("Client action: " + (act.tag || act.name || ""), "info");
        break;
      }
      case "ir.actions.server":
        notify("Server actions are not executable in jodoo", "warn");
        break;
      case "ir.actions.report":
        notify("Report: " + (act.report_name || act.name || ""), "info");
        break;
      default:
        notify("Unsupported action: " + act.type, "warn");
    }
  });

  function selectApp(app) {
    state.activeApp = app;
    $("apps").hidden = true;
    $("crumb").textContent = app.name;
    renderNav();
    const menuId = app.menuId;
    const menus = state.menus;
    const root = (menus.root && menus.root.children) || [];
    for (const id of root) {
      const m = menus[id];
      if (!m || String(m.id) !== String(menuId)) continue;
      if (m.action_model && m.action_id) { openMenu(m); break; }
      for (const cid of m.children || []) {
        const child = menus[cid];
        if (child && child.action_model && child.action_id) { openMenu(child); break; }
      }
    }
  }
  function openMenu(menu) {
    if (!menu || !menu.action_model || !menu.action_id) return;
    $("crumb").textContent = menu.name;
    client.request("/web/action/load", {
      action_model: menu.action_model, action_id: menu.action_id, uid: session.uid
    }).then((act) => actions.doAction(act)).catch(fail);
  }
  function loadAction(xmlid) {
    actions.loadAction({ xmlid: xmlid, uid: session.uid })
      .then((act) => actions.doAction(act)).catch(fail);
  }
  function openView(model, modes, domain, resId) {
    state.model = model;
    state.domain = domain || [];
    state.offset = 0;
    state.order = "";
    state.groupbyField = null;
    const requested = String(modes || "list,form").split(",").map((m) => m.trim()).filter(Boolean);
    dataset.loadViews(model, requested).then((data) => {
      state.views = data.views || {};
      state.fields = data.fields || {};
      state.filters = data.filters || [];
      state.groupby = data.groupby || [];
      state.ir = Object.create(null);
      for (const mode of Object.keys(state.views)) {
        const descriptor = state.views[mode];
        const compiled = sdk.ArchCompiler.compile(descriptor && descriptor.arch);
        if (compiled) state.ir[mode] = compiled;
      }
      state.viewType = resId ? "form"
        : (Object.keys(state.views).includes("list") ? "list" : Object.keys(state.views)[0]);
      $("crumb").textContent = model;
      renderViewSwitcher();
      renderSearchBar();
      if (resId) openForm(model, resId);
      else renderActiveView();
    }).catch(fail);
  }
  function renderActiveView() {
    if (!state.model) return;
    const renderer = sdk.registry.renderer.get(state.viewType) || sdk.registry.renderer.get("list");
    if (typeof renderer === "function") renderer(state);
    else renderer.render(state);
  }
  function fieldLabel(name) {
    const meta = state.fields[name] || {};
    return meta.string || name;
  }
  function visibleFieldNames() {
    return Object.keys(state.fields).filter((k) => k !== "id");
  }
  function irFieldNames(viewType) {
    const ir = state.ir[viewType];
    if (!ir) return null;
    const names = sdk.ArchCompiler.fields(ir).filter((n) => n !== "id" && state.fields[n]);
    return names.length ? Array.from(new Set(names)) : null;
  }
  function modifierEnv(record) {
    return { uid: session.uid, active_id: record ? record.id : null, model: state.model };
  }
  function visibleButtons(viewType, record) {
    const buttons = sdk.ArchCompiler.buttons(state.ir[viewType], viewType);
    return buttons.filter((b) => !b.modifiers
      || !sdk.Modifier.evaluate(b.modifiers, record || {}, modifierEnv(record || null)).invisible);
  }
  function buttonHtml(btn, id) {
    const ids = id == null ? "[]" : "[" + Number(id) + "]";
    return '<button type="button" class="object-button ' + escapeHtml(btn.cls) + '"'
      + ' data-object-button="' + escapeHtml(btn.name) + '"'
      + ' data-ids="' + escapeHtml(ids) + '">' + escapeHtml(btn.string) + "</button>";
  }
  function bindObjectButtons(container, closeModal) {
    container.querySelectorAll("button[data-object-button]").forEach((el) => {
      el.addEventListener("click", (e) => {
        e.stopPropagation();
        const ids = JSON.parse(el.dataset.ids || "[]");
        const name = el.dataset.objectButton;
        dataset.callKw(state.model, name, [ids], {}).then(() => {
          if (closeModal) closeModal.hidden = true;
          notify(name + " executed", "ok");
          renderActiveView();
        }).catch(fail);
      });
    });
  }
  function activeDomain() {
    return sdk.Domain.toRPC(sdk.Domain.parse(state.domain || []));
  }
  function refreshRecords() {
    const cols = irFieldNames(state.viewType) || visibleFieldNames().slice(0, 8);
    return dataset.searchRead(state.model, activeDomain(), cols,
      state.order, state.limit, state.offset).then((data) => {
      state.records = data.records || [];
      state.total = data.total || 0;
      return data;
    });
  }

  /* --- View renderers registered in the framework-free renderer registry --- */
  const rendererRegistry = sdk.registry.renderer;
  const addRenderer = (name, render) => rendererRegistry.add(name, { render });
  addRenderer("list", (s) => {
    refreshRecords().then(() => {
      const cols = irFieldNames("list") || visibleFieldNames().slice(0, 8);
      const rowButtons = visibleButtons("list", null);
      const head = cols.map((c) =>
        '<th data-sort="' + escapeHtml(c) + '">' + escapeHtml(fieldLabel(c)) + "</th>").join("");
      const body = s.records.map((r) => "<tr>" +
        '<td><input type="checkbox" data-id="' + escapeHtml(r.id) + '"></td>' +
        cols.map((c) => "<td>" + escapeHtml(r[c]) + "</td>").join("") +
        '<td><button type="button" data-edit="' + escapeHtml(r.id) + '">Edit</button>'
        + visibleButtons("list", r).map((b) => buttonHtml(b, r.id)).join("") + "</td></tr>").join("");
      const from = s.total ? s.offset + 1 : 0;
      const to = s.offset + s.records.length;
      $("content").innerHTML = '<div class="toolbar">' +
        '<button type="button" class="primary" id="new-record">New</button>' +
        '<button type="button" id="delete-selected">Delete Selected</button>' +
        '<span class="pager">' + from + "-" + to + " / " + s.total + "</span>" +
        '<button type="button" id="page-prev">Prev</button>' +
        '<button type="button" id="page-next">Next</button></div>' +
        "<table><thead><tr><th><input type=\"checkbox\" id=\"select-all\"></th>" +
        head + "<th></th></tr></thead><tbody>" + body + "</tbody></table>";
      bindObjectButtons($("content"));
      $("new-record").addEventListener("click", () => openForm(s.model, null));
      $("select-all").addEventListener("change", (e) => {
        $("content").querySelectorAll("input[data-id]").forEach((el) => { el.checked = e.target.checked; });
      });
      $("delete-selected").addEventListener("click", () => {
        const ids = Array.from($("content").querySelectorAll("input[data-id]:checked"))
          .map((el) => Number(el.dataset.id));
        if (!ids.length) return notify("No records selected", "warn");
        dataset.callKw(s.model, "unlink", [ids], {}).then(() => {
          notify("Deleted " + ids.length + " record(s)", "ok");
          renderActiveView();
        }).catch(fail);
      });
      $("page-prev").addEventListener("click", () => {
        s.offset = Math.max(0, s.offset - s.limit); renderActiveView();
      });
      $("page-next").addEventListener("click", () => {
        if (s.offset + s.limit < s.total) s.offset += s.limit;
        renderActiveView();
      });
      $("content").querySelectorAll("th[data-sort]").forEach((el) => {
        el.addEventListener("click", () => {
          const c = el.dataset.sort;
          s.order = s.order === c ? c + " desc" : c;
          renderActiveView();
        });
      });
      $("content").querySelectorAll("button[data-edit]").forEach((el) => {
        el.addEventListener("click", () => openForm(s.model, Number(el.dataset.edit)));
      });
    }).catch(fail);
  });

  function openForm(model, id) {
    const fields = irFieldNames("form") || visibleFieldNames();
    const before = id
      ? dataset.searchRead(model, [["id", "=", id]], fields, "", 1, 0)
          .then((d) => (d.records || [])[0] || {})
      : Promise.resolve({});
    before.then((row) => {
      const record = new sdk.RecordProxy(model, row, client);
      const form = fields.map((c) => {
        const meta = state.fields[c] || {};
        if (meta.readonly && !id) return "";
        const mods = meta.modifiers ? sdk.Modifier.evaluate(meta.modifiers, record, modifierEnv(record)) : {};
        if (mods.invisible) return "";
        return '<div class="field"><label>' + escapeHtml(fieldLabel(c)) + "</label>" +
          controlHtml(c, meta, record.get(c), mods.readonly, mods.required) + "</div>";
      }).join("");
      const modal = $("modal");
      const actionsHtml = visibleButtons("form", record).map((b) => buttonHtml(b, id)).join("");
      modal.innerHTML = '<div class="panel"><h3>' + (id ? "Edit " : "New ")
        + escapeHtml(model) + "</h3>" + form + '<div class="actions">' + actionsHtml +
        (id ? '<button type="button" id="delete-record">Delete</button>' : "") +
        '<button type="button" id="cancel-record">Cancel</button>' +
        '<button type="button" class="primary" id="save-record">Save</button></div></div>';
      modal.hidden = false;
      bindObjectButtons(modal, modal);
      modal.querySelectorAll("[name]").forEach((el) => {
        const event = el.type === "checkbox" || el.tagName === "SELECT" ? "change" : "input";
        el.addEventListener(event, () => record.set(el.name, readControl(el, state.fields[el.name] || {})));
      });
      $("cancel-record").addEventListener("click", () => { modal.hidden = true; });
      $("save-record").addEventListener("click", () => {
        modal.querySelectorAll("[name]").forEach((el) =>
          record.set(el.name, readControl(el, state.fields[el.name] || {})));
        record.save(session.context()).then(() => {
          modal.hidden = true;
          notify(id ? "Saved" : "Created", "ok");
          renderActiveView();
        }).catch(fail);
      });
      if (id) $("delete-record").addEventListener("click", () => {
        dataset.callKw(model, "unlink", [[id]], {}).then(() => {
          modal.hidden = true;
          notify("Deleted", "ok");
          renderActiveView();
        }).catch(fail);
      });
    }).catch(fail);
  }

  addRenderer("form", (s) => {
    dataset.searchRead(s.model, activeDomain(), visibleFieldNames(), "", 1, 0)
      .then((d) => openForm(s.model, (d.records || [])[0] ? d.records[0].id : null))
      .catch(fail);
  });

  function kanbanGroups() {
    const candidates = Object.keys(state.fields).filter((c) => {
      const t = state.fields[c].type;
      return t === "selection" || t === "many2one" || t === "boolean";
    });
    return state.groupbyField || candidates[0] || "id";
  }
  addRenderer("kanban", (s) => {
    refreshRecords().then(() => {
      const group = kanbanGroups();
      const buckets = new Map();
      for (const r of s.records) {
        const key = String(r[group] == null ? "None" : r[group]);
        if (!buckets.has(key)) buckets.set(key, []);
        buckets.get(key).push(r);
      }
      let html = '<div class="kanban">';
      for (const [key, rows] of buckets.entries()) {
        html += '<div class="kanban-col"><h4>' + escapeHtml(key) + "</h4>";
        for (const r of rows) {
          const rec = new sdk.RecordProxy(s.model, r, client);
          html += '<div class="kanban-card" data-id="' + escapeHtml(r.id) + '"><strong>'
            + escapeHtml(rec.get("display_name") || "#" + r.id) + "</strong>"
            + '<div class="card-actions">' + visibleButtons("kanban", rec)
              .map((b) => buttonHtml(b, r.id)).join("") + "</div></div>";
        }
        html += "</div>";
      }
      html += "</div>";
      $("content").innerHTML = html;
      bindObjectButtons($("content"));
      $("content").querySelectorAll(".kanban-card").forEach((el) => {
        el.addEventListener("click", () => openForm(s.model, Number(el.dataset.id)));
      });
    }).catch(fail);
  });

  addRenderer("graph", (s) => {
    const group = s.groupbyField || kanbanGroups();
    dataset.readGroup(s.model, [group], activeDomain()).then((d) => {
      const rows = d.groups || [];
      const max = Math.max(1, ...rows.map((r) => Number(r.__count) || 0));
      let svg = '<svg viewBox="0 0 640 260" class="chart" role="img" aria-label="Bar chart">';
      svg += '<rect x="0" y="0" width="640" height="260" fill="#FFFFFF"/>';
      const width = rows.length ? Math.floor(560 / rows.length) : 560;
      rows.forEach((r, i) => {
        const h = Math.round(((Number(r.__count) || 0) / max) * 180);
        svg += '<rect x="' + (40 + i * width + 6) + '" y="' + (210 - h)
          + '" width="' + Math.max(8, width - 12) + '" height="' + h + '" fill="#2563EB"/>';
        svg += '<text x="' + (40 + i * width + 8) + '" y="235" font-size="11">'
          + escapeHtml(String(r[group] == null ? "None" : r[group]).slice(0, 12)) + "</text>";
      });
      svg += "</svg>";
      $("content").innerHTML = "<h3>Graph by " + escapeHtml(group) + "</h3>" + svg;
    }).catch(fail);
  });

  addRenderer("pivot", (s) => {
    const group = s.groupbyField || kanbanGroups();
    dataset.readGroup(s.model, [group], activeDomain()).then((d) => {
      const rows = d.groups || [];
      const body = rows.map((r) => "<tr><td>" +
        escapeHtml(r[group] == null ? "None" : r[group]) + "</td><td>" +
        escapeHtml(r.__count) + "</td></tr>").join("");
      $("content").innerHTML = "<h3>Pivot by " + escapeHtml(group) +
        '</h3><table><thead><tr><th>' + escapeHtml(fieldLabel(group)) +
        "</th><th>Count</th></tr></thead><tbody>" + body + "</tbody></table>";
    }).catch(fail);
  });

  addRenderer("calendar", (s) => {
    const dateField = Object.keys(state.fields).find((c) => {
      const t = state.fields[c].type; return t === "date" || t === "datetime";
    });
    if (!dateField) return notify("No date field for calendar view", "warn");
    refreshRecords().then(() => {
      const byDay = new Map();
      for (const r of s.records) {
        const day = String(r[dateField] || "").slice(0, 10);
        if (!day) continue;
        if (!byDay.has(day)) byDay.set(day, []);
        byDay.get(day).push(r.name || "#" + r.id);
      }
      let html = '<div class="calendar">';
      for (let d = 1; d <= 28; d++) {
        const key = "2026-01-" + (d < 10 ? "0" : "") + d;
        html += '<div class="day"><span>' + d + "</span>" +
          (byDay.get(key) || []).map((n) => "<p>" + escapeHtml(n) + "</p>").join("") +
          "</div>";
      }
      html += "</div>";
      $("content").innerHTML = "<h3>Calendar (" + escapeHtml(dateField) + ")</h3>" + html;
    }).catch(fail);
  });

  addRenderer("dashboard", (s) => {
    dataset.searchRead(s.model, activeDomain(), visibleFieldNames().slice(0, 4), "", 5, 0).then((d) => {
      $("content").innerHTML = '<div class="apps">' +
        '<div class="card"><h3>' + escapeHtml(s.model) + "</h3><p>" +
        escapeHtml(d.total) + " records</p></div>" +
        (d.records || []).map((r) => '<div class="card"><h3>' +
          escapeHtml(r.name || "#" + r.id) + "</h3></div>").join("") + "</div>";
    }).catch(fail);
  });

  /** Loads CSS and JS assets declared by installed addons in install order. */
  function loadAssets(assets) {
    const list = assets || [];
    for (const a of list) {
      if (a.kind !== "css") continue;
      const link = document.createElement("link");
      link.rel = "stylesheet";
      link.href = a.path;
      document.head.appendChild(link);
    }
    return list.filter((a) => a.kind === "js").reduce((chain, a) =>
      chain.then(() => new Promise((resolve, reject) => {
        const script = document.createElement("script");
        script.src = a.path;
        script.onload = resolve;
        script.onerror = () => reject(new Error("cannot load addon asset: " + a.path));
        document.body.appendChild(script);
      })), Promise.resolve());
  }

  function boot() {
    $("uid").value = String(session.uid);
    Promise.all([
      client.request("/web/session", { uid: session.uid }),
      client.request("/web/bootstrap", { uid: session.uid })
    ]).then(([sess, bootData]) => {
      state.session = sess;
      state.menus = bootData.menus || {};
      state.apps = bootData.apps || [];
      state.generation = bootData.generation || sess.generation || 0;
      session.generation = state.generation;
      $("status").textContent = "UID " + session.uid + " / generation " + state.generation;
      return loadAssets(bootData.assets).then(() => {
        renderApps();
        renderNav();
        renderTabs();
        bus.emit("shell:ready", state);
      });
    }).catch(fail);
  }

  function showApps() {
    state.activeApp = null;
    $("apps").hidden = false;
    $("crumb").textContent = "Applications";
    renderNav();
  }
  $("apps-toggle").addEventListener("click", showApps);
  $("uid").addEventListener("change", (e) => {
    session.setUid(e.target.value).then(() => { showApps(); boot(); }).catch(fail);
  });
  document.addEventListener("keydown", (e) => {
    if ((e.ctrlKey || e.metaKey) && e.key === "k") { e.preventDefault(); showApps(); }
  });
  boot();
})();
