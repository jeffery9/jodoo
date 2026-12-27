(function () {
  "use strict";

  const runtime = window.jodooRuntime;
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  const PARTNER = "res.partner";
  const CATEGORY = "res.partner.category";
  const INDUSTRY = "res.partner.industry";
  const PARTNER_BANK = "res.partner.bank";
  const BANK = "res.bank";
  const COUNTRY = "res.country";
  const STATE = "res.country.state";
  const COUNTRY_GROUP = "res.country.group";
  const COMPANY = "res.company";
  const USERS = "res.users";
  const MODELS = [
    { model: PARTNER, label: "Partners", mode: "list,kanban,form,search" },
    { model: CATEGORY, label: "Tags", mode: "list,form,search" },
    { model: INDUSTRY, label: "Industries", mode: "list,form,search" },
    { model: PARTNER_BANK, label: "Bank Accounts", mode: "list,form,search" },
    { model: BANK, label: "Banks", mode: "list,form,search" },
    { model: COUNTRY, label: "Countries", mode: "list,form,search" },
    { model: STATE, label: "States", mode: "list,form,search" },
    { model: COUNTRY_GROUP, label: "Country Groups", mode: "list,form,search" },
    { model: COMPANY, label: "Companies", mode: "list,form,search" },
    { model: USERS, label: "Users", mode: "list,form,search" }
  ];
  const RECORD_MODELS = [PARTNER, CATEGORY, INDUSTRY];
  const RECENT_PARTNER_FIELDS = ["name", "complete_name", "company_type", "type",
    "is_company", "email", "phone", "mobile", "function", "company_id", "category_id",
    "industry_id", "city", "country_id", "active"];
  const RECENT_CATEGORY_FIELDS = ["name", "color", "active"];
  const RECENT_INDUSTRY_FIELDS = ["name", "full_name", "active"];
  const BOARD_BADGE_FIELDS = ["company_type", "type", "is_company", "industry_id",
    "city", "country_id"];

  function listOf(result) {
    if (Array.isArray(result)) return result;
    if (result && Array.isArray(result.records)) return result.records;
    return [];
  }

  function totalOf(result, fallback) {
    if (result && result.total != null && Number.isFinite(Number(result.total)))
      return Number(result.total);
    if (Number.isFinite(Number(fallback))) return Number(fallback);
    return listOf(result).length;
  }

  function errorText(error) {
    return error && error.message ? String(error.message) : String(error);
  }

  /**
   * js_class kanban renderer for res.partner in the contacts directory.
   *
   * Grouping and columns stay arch-driven; this renderer decorates each
   * partner card with company type, address type, tag, industry, company,
   * city and country badges from server field metadata.
   */
  class ContactsPartnerBoard extends runtime.KanbanView {
    static get viewType() { return "kanban"; }

    cardDecoration(record) {
      const badges = [];
      for (const name of BOARD_BADGE_FIELDS) {
        const meta = this.fields[name];
        const value = record[name];
        if (!meta || value == null || value === "") continue;
        const label = name === "is_company"
          ? (value ? "Company" : "Person")
          : this.formatValue(name, value);
        badges.push('<span class="o_contacts_badge o_contacts_' + escapeHtml(name) + '">'
          + escapeHtml(label) + "</span>");
      }
      return badges.length
        ? '<div class="o_contacts_badges">' + badges.join("") + "</div>" : "";
    }
  }

  const kanban = runtime.resolveViewDescription("kanban");
  sdk.registry.category("views").add("contacts_partner_board", {
    type: "kanban",
    Controller: ContactsPartnerBoard,
    props: kanban ? kanban.props : undefined
  }, { force: true });

  /**
   * Contacts directory client action: counts for res.partner and its related
   * models, recent partner cards with escaped values, partner tags and
   * industries, and links to each model's regular views and forms.
   */
  class ContactsDirectory extends runtime.Component {
    static get viewType() { return "contacts-directory"; }

    constructor(props, env) {
      super(props, env);
      this.jodoo = (props && props.jodoo) || window.jodoo || null;
      this.state = {
        loading: true,
        error: "",
        counts: {},
        partners: [],
        categories: [],
        industries: [],
        fields: {}
      };
      this._loadSeq = 0;
    }

    onMounted() { this.load(); }

    get dataset() {
      return this.jodoo && this.jodoo.dataset ? this.jodoo.dataset : null;
    }

    get names() {
      return this.jodoo && this.jodoo.names ? this.jodoo.names : null;
    }

    notify(message, level) {
      if (this.jodoo && typeof this.jodoo.notify === "function")
        this.jodoo.notify(message, level || "info");
    }

    countOf(model) {
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") return Promise.resolve(0);
      return Promise.resolve()
        .then(() => dataset.searchRead(model, [], ["id"], "id desc", 1, 0))
        .then((result) => totalOf(result, 0))
        .catch(() => 0);
    }

    load() {
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") {
        this.setState({ loading: false, error: "Dataset is unavailable" });
        return Promise.resolve();
      }
      const seq = ++this._loadSeq;
      this.setState({ loading: true, error: "" });
      const countJobs = MODELS.map((entry) => this.countOf(entry.model));
      const partnersJob = Promise.resolve()
        .then(() => dataset.searchRead(PARTNER, [], RECENT_PARTNER_FIELDS, "id desc", 8, 0))
        .then((result) => listOf(result)).catch(() => []);
      const categoriesJob = Promise.resolve()
        .then(() => dataset.searchRead(CATEGORY, [], RECENT_CATEGORY_FIELDS, "name asc", 8, 0))
        .then((result) => listOf(result)).catch(() => []);
      const industriesJob = Promise.resolve()
        .then(() => dataset.searchRead(INDUSTRY, [], RECENT_INDUSTRY_FIELDS, "name asc", 8, 0))
        .then((result) => listOf(result)).catch(() => []);
      const viewsJob = typeof dataset.loadViews === "function"
        ? Promise.resolve()
          .then(() => dataset.loadViews(PARTNER, ["list"]))
          .catch(() => null)
        : Promise.resolve(null);
      return Promise.all([Promise.all(countJobs), partnersJob, categoriesJob,
        industriesJob, viewsJob])
        .then(([countValues, partners, categories, industries, metaData]) => {
          if (seq !== this._loadSeq) return null;
          const counts = {};
          MODELS.forEach((entry, index) => {
            counts[entry.model] = countValues[index] || 0;
          });
          const fields = (metaData && metaData.fields) || {};
          return this.loadDisplayNames(partners, fields).then(() => {
            if (seq !== this._loadSeq) return null;
            this.setState({
              loading: false,
              error: "",
              counts: counts,
              partners: partners || [],
              categories: categories || [],
              industries: industries || [],
              fields: fields
            });
            return null;
          });
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false, error: errorText(error) });
          return null;
        });
    }

    loadDisplayNames(records, fields) {
      const names = this.names;
      if (!names || typeof names.load !== "function" || !records.length)
        return Promise.resolve();
      const buckets = new Map();
      for (const [name, meta] of Object.entries(fields || {})) {
        if (!meta || !meta.comodel) continue;
        const ids = buckets.get(meta.comodel) || [];
        for (const record of records) {
          const raw = record ? record[name] : null;
          const values = Array.isArray(raw) ? raw : [raw];
          for (const value of values) {
            const id = Number(value);
            if (Number.isSafeInteger(id) && id > 0) ids.push(id);
          }
        }
        if (ids.length) buckets.set(meta.comodel, ids);
      }
      const jobs = [];
      for (const [model, ids] of buckets) {
        jobs.push(Promise.resolve().then(() => names.load(model, ids)).catch(() => null));
      }
      return Promise.all(jobs);
    }

    fieldMeta(name) {
      return (this.state.fields && this.state.fields[name]) || {};
    }

    formatValue(name, value) {
      if (value == null || value === "") return "";
      const meta = this.fieldMeta(name);
      const names = this.names;
      if (Array.isArray(value)) {
        const comodel = meta.comodel || "";
        return value.map((entry) => {
          const id = Number(entry);
          if (names && typeof names.get === "function"
            && Number.isSafeInteger(id) && id > 0) {
            const found = names.get(comodel, id);
            if (found) return String(found);
          }
          return String(entry);
        }).join(", ");
      }
      if (names && typeof names.format === "function" && Object.keys(meta).length)
        return names.format(PARTNER, value, meta);
      if (meta.type === "selection" && Array.isArray(meta.selection)) {
        for (const option of meta.selection) {
          if (Array.isArray(option) && String(option[0]) === String(value))
            return String(option[1] == null ? option[0] : option[1]);
          if (!Array.isArray(option) && String(option) === String(value))
            return String(option);
        }
      }
      return String(value);
    }

    tilesHtml() {
      return '<section class="o_contacts_tile_grid" aria-label="Contact models">'
        + MODELS.map((entry) => {
          const count = Number(this.state.counts && this.state.counts[entry.model]) || 0;
          return '<button type="button" class="o_contacts_tile" data-action="open-model"'
            + ' data-model="' + escapeHtml(entry.model) + '">'
            + '<span class="o_contacts_tile_count">' + escapeHtml(String(count)) + "</span>"
            + '<span class="o_contacts_tile_label">' + escapeHtml(entry.label) + "</span>"
            + "</button>";
        }).join("") + "</section>";
    }

    partnerCard(partner) {
      const row = partner && typeof partner === "object" ? partner : {};
      const id = Number(row.id);
      const title = row.complete_name != null && String(row.complete_name) !== ""
        ? String(row.complete_name)
        : (row.name != null && String(row.name) !== "" ? String(row.name) : "#" + id);
      const badges = BOARD_BADGE_FIELDS.map((name) => {
        const value = row[name];
        if (value == null || value === "") return "";
        const label = name === "is_company"
          ? (value ? "Company" : "Person")
          : this.formatValue(name, value);
        if (!label) return "";
        return '<span class="o_contacts_badge o_contacts_' + escapeHtml(name) + '">'
          + escapeHtml(label) + "</span>";
      }).join("");
      const meta = [];
      if (row.email != null && row.email !== "") meta.push("Email: " + String(row.email));
      if (row.phone != null && row.phone !== "") meta.push("Phone: " + String(row.phone));
      if (row.function != null && row.function !== "")
        meta.push(String(row.function));
      return '<button type="button" class="o_contacts_partner_card"'
        + ' data-action="open-record" data-model="' + escapeHtml(PARTNER) + '"'
        + ' data-id="' + escapeHtml(String(id)) + '">'
        + '<span class="o_contacts_partner_name">' + escapeHtml(title) + "</span>"
        + (badges ? '<span class="o_contacts_partner_badges">' + badges + "</span>" : "")
        + (meta.length ? '<span class="o_contacts_partner_meta">'
          + escapeHtml(meta.join(" \u00b7 ")) + "</span>" : "")
        + "</button>";
    }

    partnersHtml() {
      const partners = this.state.partners || [];
      if (!partners.length)
        return '<div class="o_contacts_empty">No partners yet.</div>';
      return '<div class="o_contacts_partner_list">'
        + partners.map((partner) => this.partnerCard(partner)).join("") + "</div>";
    }

    categoriesHtml() {
      const rows = this.state.categories || [];
      if (!rows.length) return '<div class="o_contacts_empty">No partner tags yet.</div>';
      return '<div class="o_contacts_tags">'
        + rows.map((row) => {
          const id = Number(row && row.id);
          const name = row && row.name != null ? String(row.name) : "";
          return '<button type="button" class="o_contacts_tag" data-action="open-record"'
            + ' data-model="' + escapeHtml(CATEGORY) + '" data-id="'
            + escapeHtml(String(id)) + '">' + escapeHtml(name) + "</button>";
        }).join("") + "</div>";
    }

    industriesHtml() {
      const rows = this.state.industries || [];
      if (!rows.length) return '<div class="o_contacts_empty">No industries yet.</div>';
      return '<div class="o_contacts_industry_list">'
        + rows.map((row) => {
          const id = Number(row && row.id);
          const raw = row && row.full_name != null && String(row.full_name) !== ""
            ? String(row.full_name)
            : (row && row.name != null ? String(row.name) : "");
          return '<button type="button" class="o_contacts_industry"'
            + ' data-action="open-record" data-model="' + escapeHtml(INDUSTRY)
            + '" data-id="' + escapeHtml(String(id)) + '">'
            + escapeHtml(raw) + "</button>";
        }).join("") + "</div>";
    }

    html() {
      const error = this.state.error
        ? '<div class="o_contacts_error" role="alert">' + escapeHtml(this.state.error)
          + ' <button type="button" data-action="refresh">Retry</button></div>' : "";
      const loading = this.state.loading
        ? '<div class="o_contacts_loading">Loading contacts...</div>' : "";
      return '<div class="o_contacts_directory">'
        + '<header class="o_contacts_header"><div><h2>Contacts Directory</h2>'
        + "<p>Partners, tags, industries, bank accounts, banks, countries,"
        + " companies and users.</p></div>"
        + '<div class="o_contacts_header_actions">'
        + '<button type="button" data-action="open-model" data-model="' + PARTNER
        + '">Open partners</button>'
        + '<button type="button" data-action="refresh">Refresh</button></div></header>'
        + error + loading
        + this.tilesHtml()
        + '<div class="o_contacts_grid">'
        + '<section class="o_contacts_section" aria-label="Recent partners">'
        + '<div class="o_contacts_section_head"><h3>Recent partners</h3>'
        + '<span class="o_contacts_count">'
        + escapeHtml(String((this.state.partners || []).length)) + " shown</span></div>"
        + this.partnersHtml() + "</section>"
        + '<section class="o_contacts_section" aria-label="Partner tags">'
        + '<div class="o_contacts_section_head"><h3>Partner tags</h3></div>'
        + this.categoriesHtml() + "</section>"
        + '<section class="o_contacts_section" aria-label="Partner industries">'
        + '<div class="o_contacts_section_head"><h3>Industries</h3></div>'
        + this.industriesHtml() + "</section>"
        + "</div></div>";
    }

    openModel(model) {
      const entry = MODELS.find((item) => item.model === model);
      if (!entry) return;
      if (!this.jodoo || !this.jodoo.ui || typeof this.jodoo.ui.openView !== "function")
        return;
      this.jodoo.ui.openView(entry.model, entry.mode, []);
    }

    openRecord(model, id) {
      if (RECORD_MODELS.indexOf(model) < 0) return;
      const recordId = Number(id);
      if (!Number.isSafeInteger(recordId) || recordId <= 0) return;
      if (!this.jodoo || typeof this.jodoo.openForm !== "function") return;
      this.jodoo.openForm(model, recordId);
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.load();
      } else if (action === "open-model") {
        this.openModel(target && target.dataset ? String(target.dataset.model || "") : "");
      } else if (action === "open-record") {
        const dataset = target && target.dataset ? target.dataset : {};
        this.openRecord(String(dataset.model || ""), dataset.id);
      }
    }
  }

  const directoryComponent = {
    mount(container, payload, jodoo) {
      const component = new ContactsDirectory(
        { jodoo: jodoo || window.jodoo || null, payload: payload || {} }, null);
      component.mount(container);
      return component;
    }
  };
  if (window.jodooComponents && typeof window.jodooComponents.register === "function")
    window.jodooComponents.register("contacts.directory", directoryComponent);

  runtime.ContactsPartnerBoard = ContactsPartnerBoard;
  runtime.ContactsDirectory = ContactsDirectory;
})();
