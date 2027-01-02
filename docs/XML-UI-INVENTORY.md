# XML UI Inventory and Field Read/Write Control Assessment

This document inventories every `ir.ui.menu`, `ir.actions.*`, and `ir.ui.view` record declared in XML under `addons/`, and evaluates how field read/write control is enforced across the view arch, the ORM, and the web protocol. Counts and tables are generated from the checked-in XML and Java declarations; no runtime state or generated design data is included.

## 1. Scope and Method

- Input: all 34 `.xml` files under `addons/`; `src/` contains no XML UI records. XML parse errors: 0.
- Record totals: **113** `ir.ui.menu`, **105** `ir.actions.*`, **243** `ir.ui.view`, plus 43 auxiliary records (`res.groups`, `res.groups.privilege`, `ir.model`, `ir.rule`, and addon demo data).
- Reference resolution follows Odoo XML-ID rules: a bare `id` becomes `<module>.<id>`, `.id` resolves in the declaring module, and `<module>.<id>` is used verbatim. After normalization, dangling `parent_id`, `action`, and `inherit_id` references: **0**.
- Field metadata baseline: 148 models / 1,488 declared fields extracted from `ModelDef` builders in `src/jodoo/core/` and JDM `Field<T>` declarations in `addons/*/models/`. Python-style `_inherits` delegated fields and search-view inherited fields explain tags absent from a model's own declaration block (see §5.5).

## 2. Menu Inventory

113 menus form a three-level tree: **13** top-level applications (all 13 carry `web_icon`), **82** second-level entries, and **18** third-level entries. **98** menus bind an action; **15** are grouping nodes with no action (13 roots plus `Configuration`, `Applications`, and `Technical`).

### 2.1 Top-level applications

| Qualified XML ID | Name | Icon | Descendants | Action-bound descendants | Source file |
| --- | --- | --- | --- | --- | --- |
| ai.menu_ai | AI | lucide:sparkles | 11 | 11 | ai/views/ai_views.xml |
| account.menu_account | Accounting | lucide:book-open | 12 | 11 | account/views/account_views.xml |
| web.menu_applications | Applications | lucide:boxes | 0 | 0 | web/data/web_views.xml |
| contacts.menu_contacts | Contacts | lucide:users | 11 | 11 | contacts/views/contacts_views.xml |
| mail.menu_mail | Discuss | lucide:message-square | 8 | 8 | mail/views/mail_views.xml |
| document.menu_document | Documents | lucide:file | 9 | 9 | document/views/document_views.xml |
| message_center.menu_message_center | Message Center | lucide:envelope | 3 | 3 | message_center/views/message_center_views.xml |
| base.menu_meta_model | Meta Models | lucide:database | 4 | 4 | base/data/base_views.xml |
| project.menu_project | Project Management | lucide:briefcase | 7 | 7 | project/views/project_views.xml |
| purchase.menu_purchase | Purchase | lucide:package | 1 | 1 | purchase/views/purchase_views.xml |
| resource.menu_resource | Resource Calendar | lucide:calendar | 4 | 4 | resource/views/resource_views.xml |
| sale.menu_sale | Sales | lucide:shopping-cart | 2 | 2 | sale/views/sale_views.xml |
| base.menu_system_settings | Settings | lucide:settings | 28 | 26 | base/data/settings_views.xml |

### 2.2 Menus by module

| Module | Menus | Top-level | With action | Grouping nodes |
| --- | --- | --- | --- | --- |
| account | 13 | 1 | 11 | 2 |
| ai | 12 | 1 | 11 | 1 |
| base | 34 | 2 | 30 | 4 |
| contacts | 12 | 1 | 11 | 1 |
| credit_control | 1 | 0 | 1 | 0 |
| document | 10 | 1 | 9 | 1 |
| mail | 9 | 1 | 8 | 1 |
| message_center | 4 | 1 | 3 | 1 |
| project | 8 | 1 | 7 | 1 |
| purchase | 2 | 1 | 1 | 1 |
| resource | 5 | 1 | 4 | 1 |
| sale | 2 | 1 | 1 | 1 |
| web | 1 | 1 | 1 | 0 |

The complete 113-row menu catalog is in [Appendix A](#appendix-a-menu-catalog).

## 3. Action Inventory

105 actions: **91** `ir.actions.act_window`, **8** `ir.actions.client`, **4** `ir.actions.server`, **2** `ir.actions.report`. **98** are reachable from menus; the remaining **7** are unlinked and used as bindings, reports, or direct client actions. One action declares `target="new"`.

### 3.1 Actions by type and module

| Module | act_window | client | server | report | Total |
| --- | --- | --- | --- | --- | --- |
| account | 11 | 0 | 0 | 0 | 11 |
| ai | 9 | 2 | 0 | 0 | 11 |
| base | 30 | 0 | 0 | 0 | 30 |
| contacts | 10 | 1 | 0 | 0 | 11 |
| credit_control | 1 | 0 | 0 | 0 | 1 |
| document | 8 | 1 | 0 | 0 | 9 |
| mail | 5 | 3 | 0 | 0 | 8 |
| message_center | 2 | 1 | 0 | 0 | 3 |
| project | 7 | 0 | 4 | 2 | 13 |
| purchase | 1 | 0 | 0 | 0 | 1 |
| resource | 4 | 0 | 0 | 0 | 4 |
| sale | 1 | 0 | 0 | 0 | 1 |
| web | 2 | 0 | 0 | 0 | 2 |

### 3.2 Actions not bound to a menu

| Qualified XML ID | Record model | Name | Binding |
| --- | --- | --- | --- |
| project.action_report_task_html | ir.actions.report | Task Report (HTML) | project.model_project_task (report) |
| project.action_report_task_pdf | ir.actions.report | Task Report (PDF) | project.model_project_task (report) |
| project.server_action_archive_done | ir.actions.server | Archive Done Tasks | project.model_project_task (action) |
| project.server_action_archive_done_code | ir.actions.server | Archive Done Tasks (Code Block) | project.model_project_task (action) |
| project.server_action_escalate_overdue | ir.actions.server | Escalate Overdue Tasks | project.model_project_task (action) |
| project.server_action_mark_high | ir.actions.server | Mark Tasks High Priority | project.model_project_task (action) |
| web.action_my_profile | ir.actions.act_window | My Profile |  |

Reports and server actions are attached through `binding_model_id` (6 bindings on `project.model_project_task`, 4 `action` and 2 `report`); `web.action_my_profile` is dispatched from the user menu. The complete 105-row action catalog is in [Appendix B](#appendix-b-action-catalog).

## 4. View Inventory

243 views cover **89** models: `list` 90, `form` 83, `search` 61, `kanban` 6, `qweb` 1, `gantt` 1, `calendar` 1. **241** are primary views and **2** are extending views in `credit_control` (`view_sale_order_form_credit_control`, `view_sale_order_line_list_credit_control`), both inheriting from `sale` views. No view record declares a `groups` access gate.

### 4.1 Views by module and type

| Module | list | form | search | kanban | qweb | gantt | calendar | Total |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| account | 11 | 5 | 1 | 0 | 0 | 0 | 0 | 17 |
| ai | 9 | 9 | 9 | 1 | 0 | 0 | 0 | 28 |
| base | 29 | 30 | 22 | 0 | 0 | 0 | 0 | 81 |
| contacts | 10 | 10 | 10 | 1 | 0 | 0 | 0 | 31 |
| credit_control | 2 | 2 | 0 | 0 | 0 | 0 | 0 | 4 |
| document | 8 | 8 | 3 | 1 | 0 | 0 | 0 | 20 |
| mail | 5 | 5 | 5 | 1 | 0 | 0 | 0 | 16 |
| message_center | 2 | 2 | 2 | 1 | 0 | 0 | 0 | 7 |
| project | 5 | 5 | 5 | 1 | 1 | 1 | 0 | 18 |
| purchase | 2 | 1 | 0 | 0 | 0 | 0 | 0 | 3 |
| resource | 4 | 4 | 4 | 0 | 0 | 0 | 1 | 13 |
| sale | 2 | 1 | 0 | 0 | 0 | 0 | 0 | 3 |
| web | 1 | 1 | 0 | 0 | 0 | 0 | 0 | 2 |

### 4.2 View arch control attributes

The 243 arches contain **1,735** `<field>` tags and **75** `<button type="object">` tags. Arch-level control attribute occurrences:

| Attribute | Occurrences | Where interpreted |
| --- | --- | --- |
| `readonly` | 25 | `sdk/arch.js` → `modifiers.js` → `FormView.prepareField` (client) |
| `states` | 45 | `Modifier.compile` (`states` → `state not in ...`) via `View.visibleButtons` |
| `attrs` | 21 | `Modifier.compile` (`attrs` domain / expression) via `View.visibleButtons` |
| `invisible` | 2 | `Modifier.compile` expression (`state != 'uninstalled'` on `ir.module.module` list buttons) |
| `widget` | 4 | Field component registry resolution |
| `required` | 0 | No view-level required overrides; model metadata supplies `required` |
| `groups` | 0 | `ViewService.postprocessArch` supports it, but no XML arch uses it |
| `force_save` / `password` / `column_invisible` | 0 | Not declared in XML |

**68 of 75** object buttons declare a state-dependent visibility modifier (`states` 45, `attrs` 21, `invisible` 2); the remaining 7 are genuinely state-independent actions (priority/star toggles, archiving child tasks, and access-row revocation). None of the 75 buttons declares `groups`; the only server-side button restrictions in XML are the `base.group_system` check in `WebClientProtocol.moduleRpc` for `ir.module*` lifecycle methods. Client-side button filtering runs through `View.visibleButtons` (form header, list rows, kanban cards) and `FormView.buttonBoxButtons` (button_box stat buttons), both evaluating `Modifier.evaluate(..., { record }).invisible`.

The complete 243-row view catalog is in [Appendix C](#appendix-c-view-catalog).

## 5. Field Read/Write Control Evaluation

### 5.1 Enforcement layers

| Layer | Server enforcement | Client enforcement | Declared usage in XML / Java |
| --- | --- | --- | --- |
| Model ACL (`ir.model.access`) | `AclService.checkModel` on `read`/`create`/`write`/`unlink`; superuser bypass | `fieldsGet` / action descriptor flags | Model ACLs loaded from installed-module data |
| Field groups (`FieldDef.groups`, `ir.model.fields.groups_id`) | `AclService.checkFields`, `visibleFields`, `writableFields`, `Env.fieldsGet` | Field metadata marks non-writable as `readonly` | **0** field-level `groups` declarations; **0** arch `groups` attributes |
| Record rules (`ir.rule`) | `AclService.ruleDomain` / `checkRecords`, global AND + group OR | Not evaluated client-side | 3 XML records |
| Required | `Env.validateRequired` on `create` (`:1076`) and `write` (`:1256`) | `FormView.prepareField` merges `meta.required`; `fields.componentProps` | **245** model `required` fields, **0** arch `required` |
| Computed readonly | `Env.create`/`write` skip `f.readonly && f.isComputed()` (`:1067`, `:1157`) | `fieldsGet` + `FormView.prepareField` | **16** computed fields across 148 models |
| Explicit `readonly()` | **Not enforced on write**; server accepts caller-supplied values | `fieldsGet` reports `readonly`, form disables control | **6** field declarations (`document.document` / `document.version`: `checksum`, `file_size`, `mimetype`) |
| Arch `readonly="1"` | **Not enforced**; `ViewIrCompiler` preserves raw attrs, `postprocessArch` only strips `groups` | `sdk/arch.js` + `Modifier.evaluate` + `FormView.prepareField` | **25** field tags (11 model-backed computed, 14 presentation-only) |
| Audit fields | `Env.checkAuditWritable` rejects caller-supplied `create_uid`/`create_date`/`write_uid`/`write_date` for non-superuser on `logAccess` models | Not rendered as editable | 4 protected audit fields |
| Object buttons | `WebClientProtocol.callButtonPath` → `MethodDispatcher.dispatch` blocks `@Private` methods; no model/record ACL check at the button boundary | `View.visibleButtons` and `FormView.buttonBoxButtons` filter `Modifier.evaluate(...).invisible` | **75** object buttons (68 state-conditional), **0** `groups` gates |

Key conclusion: **write protection is model-ACL + field-group based, not field-readonly based.** A non-superuser who passes `ir.model.access` can submit values for a field rendered `readonly` in the form, unless that field is computed, an audit field, or separately protected by a method/service check.

### 5.2 Arch `readonly="1"` fields (25 tags)

| View | Model | Field | Model-backed readonly / computed | Enforcement gap |
| --- | --- | --- | --- | --- |
| web.view_my_profile_form | res.users | login | no | presentation-only; direct `write` accepted |
| web.view_my_profile_form | res.users | company_id | no | presentation-only; direct `write` accepted |
| contacts.view_contacts_partner_form | res.partner | complete_name | computed | none (computed skipped) |
| contacts.view_contacts_partner_form | res.partner | parent_name | computed | none (computed skipped) |
| contacts.view_contacts_partner_form | res.partner | email_formatted | computed | none (computed skipped) |
| contacts.view_contacts_partner_form | res.partner | country_code | computed | none (computed skipped) |
| contacts.view_contacts_partner_form | res.partner | vat_label | computed | none (computed skipped) |
| contacts.view_contacts_partner_category_form | res.partner.category | parent_path | no | presentation-only; direct `write` accepted |
| contacts.view_contacts_partner_bank_form | res.partner.bank | sanitized_acc_number | no | presentation-only; direct `write` accepted |
| contacts.view_contacts_partner_bank_form | res.partner.bank | bank_name | computed | none (computed skipped) |
| contacts.view_contacts_partner_bank_form | res.partner.bank | bank_bic | computed | none (computed skipped) |
| contacts.view_contacts_partner_bank_form | res.partner.bank | country_code | computed | none (computed skipped) |
| contacts.view_contacts_bank_form | res.bank | country_code | computed | none (computed skipped) |
| contacts.view_contacts_company_form | res.company | parent_path | no | presentation-only; direct `write` accepted |
| contacts.view_contacts_company_form | res.company | country_code | computed | none (computed skipped) |
| contacts.view_contacts_user_form | res.users | active_partner | computed | none (computed skipped) |
| document.view_document_audit_form | document.audit | document_id | no | presentation-only; direct `write` accepted |
| document.view_document_audit_form | document.audit | action | no | presentation-only; direct `write` accepted |
| document.view_document_audit_form | document.audit | from_state | no | presentation-only; direct `write` accepted |
| document.view_document_audit_form | document.audit | to_state | no | presentation-only; direct `write` accepted |
| document.view_document_audit_form | document.audit | actor_uid | no | presentation-only; direct `write` accepted |
| document.view_document_audit_form | document.audit | detail | no | presentation-only; direct `write` accepted |
| document.view_document_audit_form | document.audit | ref_model | no | presentation-only; direct `write` accepted |
| document.view_document_audit_form | document.audit | ref_id | no | presentation-only; direct `write` accepted |
| document.view_document_audit_form | document.audit | recorded_at | no | presentation-only; direct `write` accepted |

The 14 presentation-only arch `readonly` tags are: `res.users.login`, `res.users.company_id` (My Profile; `/web/profile` additionally applies `PROFILE_EDITABLE`, but `/web/dataset/call_kw` does not), `res.partner.category.parent_path`, `res.company.parent_path`, `res.partner.bank.sanitized_acc_number`, and all 9 fields of `document.view_document_audit_form` (`document_id`, `action`, `from_state`, `to_state`, `actor_uid`, `detail`, `ref_model`, `ref_id`, `recorded_at`).

### 5.3 Model-level readonly and computed fields

Explicit non-computed `.readonly()` declarations (6, all in JDM model classes):

| Model | Field | Source |
| --- | --- | --- |
| document.document | checksum | addons/document/models/Document.java |
| document.document | file_size | addons/document/models/Document.java |
| document.document | mimetype | addons/document/models/Document.java |
| document.version | checksum | addons/document/models/DocumentVersion.java |
| document.version | file_size | addons/document/models/DocumentVersion.java |
| document.version | mimetype | addons/document/models/DocumentVersion.java |

Computed fields (16, readonly derived by `FieldDef.Builder`):

| Model | Field | Has arch `readonly="1"` |
| --- | --- | --- |
| ir.ui.menu | complete_name | no |
| res.partner | complete_name | yes |
| res.partner | parent_name | yes |
| res.partner | vat_label | yes |
| res.partner | country_code | yes |
| res.partner | email_formatted | yes |
| res.partner.bank | bank_name | yes |
| res.partner.bank | bank_bic | yes |
| res.partner.bank | country_code | yes |
| res.company | country_code | yes |
| res.users | active_partner | yes |
| res.groups | full_name | no |
| res.bank | country_code | yes |
| ir.actions.server | model_name | no |
| ir.model.data | complete_name | no |
| ir.model.data | reference | no |

Fifteen model-readonly or computed field appearances across 8 views omit arch `readonly="1"` and rely on `fieldsGet` metadata for UI editability: 9 computed tags (`res.partner.bank.bank_name`, `bank_bic`, `country_code`, `res.bank.country_code`, `ir.model.data.complete_name`, `ir.actions.server.model_name`) and 6 explicit `.readonly()` tags (`document.document` form and `document.version` list/form: `checksum`, `file_size`, `mimetype`).

### 5.4 Required fields

245 model fields are declared `required`. Because `Env.validateRequired` runs on both `create` and `write`, requiredness is enforced server-side even when no arch `readonly`/`required` attribute is present. The client receives `required` through `fieldsGet` (unless the field is ACL-hidden or `readonly`). Distribution by addon prefix: ai 101, account 57, document 26, project 22, mail 17, hr 9, purchase 5, sale 5, credit 4.

### 5.5 Field metadata cross-reference

Of 1,735 `<field>` tags, **105** reference a name not declared directly on the view's own model block (42 distinct names). These are delegated `_inherits` fields (notably `res.users` → `res.partner`: 20 tags such as `email`, `phone`, `function`, `lang`, `tz`), inherited search fields from parent models (e.g. `ir.actions.*` search views and `ir.sequence` fields declared via `SequenceDefs` constant indirection), and a single `project.resource` tag. No malformed or unknown field names were found; the remaining 1,630 tags match a declared field.

## 6. Risk Register and Recommended Actions

| Severity | Finding | Evidence | Recommendation |
| --- | --- | --- | --- |
| P1 | Explicit `readonly()` fields are writable via RPC | `Env.create`/`write` skip only `f.readonly && f.isComputed()` (`src/jodoo/core/orm/Env.java:1067`, `:1157`); 6 JDM fields (`document.document`, `document.version`: `checksum`, `file_size`, `mimetype`) | Reject caller-supplied `f.readonly` non-computed fields in `Env.create`/`write` for non-superuser, or delegate all writes to owning service methods with `@Private` field mutation |
| P1 | Arch `readonly="1"` is UI-only for 14 presentation-only fields | `ViewIrCompiler.compile` passes raw attrs; `ViewService.postprocessArch` strips only `groups`; `document.view_document_audit_form` (9 fields), `web.view_my_profile_form` (`login`, `company_id`), `parent_path`, `sanitized_acc_number` | Back these fields with model-level `.readonly()` (immutable audit rows), or enforce explicit immutable/whitelist rules for `res.users` and `document.audit` in `Env`/service layer |
| P2 | No field-level `groups` ACL declared and no `groups` attribute in any view arch | 0 `.groups(` in `addons/*/models/` and `src/jodoo/core/`; 0 `groups` attributes in 243 arches; `AclService.checkFields` and `ViewService.postprocessArch` are wired but unpopulated | Populate `groups` on sensitive fields and view nodes (`document.security_level`, `ai.provider` tokens, `ir.config_parameter`) so `fieldsGet`, `checkFields`, and arch postprocess enforce the same visibility |
| P2 | 75 object buttons have no `groups` gating and no button-boundary model/record ACL | `WebClientProtocol.callButtonPath` (`src/jodoo/core/web/WebClientProtocol.java:1076`) checks only `@Private` via `MethodDispatcher.rpcEnvironment`; each button method must enforce its own ACL | Add `groups` to protected buttons and enforce `checkModel(env, model, "write")` + `checkRecords` at the `call_button` boundary (moduleRpc already does this for `ir.module*`) |
| P2 | No dynamic `attrs` / `states` in view arch; `invisible` used only on 2 buttons | `sdk/modifiers.js` supports `attrs`/`states`, but 243 arches contain 0 of each | Introduce dynamic `attrs` for state-dependent field editability (e.g. posted account moves) instead of relying solely on static form-level `readonly` |
| P3 | No `required` attribute in arch despite 245 model required fields | 0 `required` attributes in 1,735 `<field>` tags | Acceptable because `fieldsGet` supplies `meta.required` and `Env.validateRequired` enforces it; document that view-level required customization is not yet exercised |

## Appendix A: Menu Catalog

| Qualified XML ID | Name | Parent | Action | Sequence | Module | Source |
| --- | --- | --- | --- | --- | --- | --- |
| account.menu_account | Accounting |  |  | 30 | account | account/views/account_views.xml |
| account.menu_account_account | Chart of Accounts | account.menu_account_configuration | account.action_account_account | 10 | account | account/views/account_views.xml |
| account.menu_account_analytic_account | Analytic Accounts | account.menu_account | account.action_account_analytic_account | 70 | account | account/views/account_views.xml |
| account.menu_account_analytic_line | Analytic Lines | account.menu_account | account.action_account_analytic_line | 80 | account | account/views/account_views.xml |
| account.menu_account_analytic_plan | Analytic Plans | account.menu_account | account.action_account_analytic_plan | 60 | account | account/views/account_views.xml |
| account.menu_account_bank_statement | Bank Statements | account.menu_account | account.action_account_bank_statement | 40 | account | account/views/account_views.xml |
| account.menu_account_bank_statement_line | Bank Statement Lines | account.menu_account | account.action_account_bank_statement_line | 50 | account | account/views/account_views.xml |
| account.menu_account_configuration | Configuration | account.menu_account |  | 90 | account | account/views/account_views.xml |
| account.menu_account_journal | Journals | account.menu_account_configuration | account.action_account_journal | 20 | account | account/views/account_views.xml |
| account.menu_account_move | Journal Entries | account.menu_account | account.action_account_move | 10 | account | account/views/account_views.xml |
| account.menu_account_move_line | Journal Items | account.menu_account | account.action_account_move_line | 20 | account | account/views/account_views.xml |
| account.menu_account_payment | Payments | account.menu_account | account.action_account_payment | 30 | account | account/views/account_views.xml |
| account.menu_account_tax | Taxes | account.menu_account_configuration | account.action_account_tax | 30 | account | account/views/account_views.xml |
| ai.menu_ai | AI |  |  | 50 | ai | ai/views/ai_views.xml |
| ai.menu_ai_agents | Agents | ai.menu_ai | ai.action_ai_agent | 15 | ai | ai/views/ai_views.xml |
| ai.menu_ai_chatbox | Chatbox | ai.menu_ai | ai.action_ai_chatbox | 10 | ai | ai/views/ai_views.xml |
| ai.menu_ai_console | Management Console | ai.menu_ai | ai.action_ai_console | 5 | ai | ai/views/ai_views.xml |
| ai.menu_ai_dead_letters | Dead Letters | ai.menu_ai | ai.action_ai_dead_letter | 60 | ai | ai/views/ai_views.xml |
| ai.menu_ai_messages | Messages | ai.menu_ai | ai.action_ai_message | 40 | ai | ai/views/ai_views.xml |
| ai.menu_ai_objectives | Objectives | ai.menu_ai | ai.action_ai_objective | 50 | ai | ai/views/ai_views.xml |
| ai.menu_ai_providers | Providers | ai.menu_ai | ai.action_ai_provider | 17 | ai | ai/views/ai_views.xml |
| ai.menu_ai_reasoning | Reasoning | ai.menu_ai | ai.action_ai_reasoning | 70 | ai | ai/views/ai_views.xml |
| ai.menu_ai_runs | Runs | ai.menu_ai | ai.action_ai_run | 30 | ai | ai/views/ai_views.xml |
| ai.menu_ai_sessions | Sessions | ai.menu_ai | ai.action_ai_session | 20 | ai | ai/views/ai_views.xml |
| ai.menu_ai_skills | Skills | ai.menu_ai | ai.action_ai_agent_skill | 18 | ai | ai/views/ai_views.xml |
| base.menu_fetchmail_server | Incoming Mail Servers | base.menu_system_settings | base.action_fetchmail_server | 100 | base | base/data/settings_views.xml |
| base.menu_ir_actions_act_url | URL Actions | base.menu_settings_technical | base.action_ir_actions_act_url | 60 | base | base/data/settings_views.xml |
| base.menu_ir_actions_act_window | Window Actions | base.menu_settings_technical | base.action_ir_actions_act_window | 30 | base | base/data/settings_views.xml |
| base.menu_ir_actions_act_window_close | Window Close Actions | base.menu_settings_technical | base.action_ir_actions_act_window_close | 50 | base | base/data/settings_views.xml |
| base.menu_ir_actions_act_window_view | Window Action Views | base.menu_settings_technical | base.action_ir_actions_act_window_view | 40 | base | base/data/settings_views.xml |
| base.menu_ir_actions_actions | Actions | base.menu_settings_technical | base.action_ir_actions_actions | 100 | base | base/data/settings_views.xml |
| base.menu_ir_actions_client | Client Actions | base.menu_settings_technical | base.action_ir_actions_client | 70 | base | base/data/settings_views.xml |
| base.menu_ir_actions_report | Report Actions | base.menu_settings_technical | base.action_ir_actions_report | 90 | base | base/data/settings_views.xml |
| base.menu_ir_actions_server | Server Actions | base.menu_settings_technical | base.action_ir_actions_server | 80 | base | base/data/settings_views.xml |
| base.menu_ir_actions_todo | To-Do Actions | base.menu_settings_technical | base.action_ir_actions_todo | 110 | base | base/data/settings_views.xml |
| base.menu_ir_asset | Assets | base.menu_system_settings | base.action_ir_asset | 70 | base | base/data/settings_views.xml |
| base.menu_ir_attachment | Attachments | base.menu_system_settings | base.action_ir_attachment | 60 | base | base/data/settings_views.xml |
| base.menu_ir_config_parameter | System Parameters | base.menu_system_settings | base.action_ir_config_parameter | 20 | base | base/data/settings_views.xml |
| base.menu_ir_cron | Scheduled Actions | base.menu_system_settings | base.action_ir_cron | 50 | base | base/data/settings_views.xml |
| base.menu_ir_mail_server | Mail Servers | base.menu_system_settings | base.action_ir_mail_server | 90 | base | base/data/settings_views.xml |
| base.menu_ir_model | Models | base.menu_meta_model | base.action_ir_model | 10 | base | base/data/base_views.xml |
| base.menu_ir_model_constraint | Constraints | base.menu_meta_model | base.action_ir_model_constraint | 30 | base | base/data/base_views.xml |
| base.menu_ir_model_data | External Identifiers | base.menu_meta_model | base.action_ir_model_data | 40 | base | base/data/base_views.xml |
| base.menu_ir_model_fields | Fields | base.menu_meta_model | base.action_ir_model_fields | 20 | base | base/data/base_views.xml |
| base.menu_ir_module_category | Module Categories | base.menu_settings_applications | base.action_ir_module_category | 20 | base | base/data/settings_views.xml |
| base.menu_ir_module_dependency | Module Dependencies | base.menu_settings_applications | base.action_ir_module_dependency | 30 | base | base/data/settings_views.xml |
| base.menu_ir_module_exclusion | Module Exclusions | base.menu_settings_applications | base.action_ir_module_exclusion | 40 | base | base/data/settings_views.xml |
| base.menu_ir_module_module | Modules | base.menu_settings_applications | base.action_ir_module_module | 10 | base | base/data/settings_views.xml |
| base.menu_ir_neutralization_log | Neutralization Logs | base.menu_system_settings | base.action_ir_neutralization_log | 110 | base | base/data/settings_views.xml |
| base.menu_ir_sequence | Sequences | base.menu_system_settings | base.action_ir_sequence | 30 | base | base/data/settings_views.xml |
| base.menu_ir_sequence_date_range | Sequence Date Ranges | base.menu_system_settings | base.action_ir_sequence_date_range | 40 | base | base/data/settings_views.xml |
| base.menu_ir_ui_menu | Menus | base.menu_settings_technical | base.action_ir_ui_menu | 20 | base | base/data/settings_views.xml |
| base.menu_ir_ui_view | Views | base.menu_settings_technical | base.action_ir_ui_view | 10 | base | base/data/settings_views.xml |
| base.menu_meta_model | Meta Models |  |  | 30 | base | base/data/base_views.xml |
| base.menu_report_paperformat | Paper Formats | base.menu_system_settings | base.action_report_paperformat | 80 | base | base/data/settings_views.xml |
| base.menu_res_config_settings | General Settings | base.menu_system_settings | base.action_res_config_settings | 10 | base | base/data/settings_views.xml |
| base.menu_settings_applications | Applications | base.menu_system_settings |  | 120 | base | base/data/settings_views.xml |
| base.menu_settings_technical | Technical | base.menu_system_settings |  | 130 | base | base/data/settings_views.xml |
| base.menu_system_settings | Settings |  |  | 60 | base | base/data/settings_views.xml |
| contacts.menu_contacts | Contacts |  |  | 45 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_banks | Banks | contacts.menu_contacts | contacts.action_contacts_bank | 50 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_categories | Partner Tags | contacts.menu_contacts | contacts.action_contacts_partner_category | 20 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_companies | Companies | contacts.menu_contacts | contacts.action_contacts_company | 90 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_countries | Countries | contacts.menu_contacts | contacts.action_contacts_country | 60 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_country_groups | Country Groups | contacts.menu_contacts | contacts.action_contacts_country_group | 80 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_country_states | Country States | contacts.menu_contacts | contacts.action_contacts_country_state | 70 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_directory | Directory | contacts.menu_contacts | contacts.action_contacts_directory | 5 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_industries | Industries | contacts.menu_contacts | contacts.action_contacts_partner_industry | 30 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_partner_banks | Bank Accounts | contacts.menu_contacts | contacts.action_contacts_partner_bank | 40 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_partners | Partners | contacts.menu_contacts | contacts.action_contacts_partner | 10 | contacts | contacts/views/contacts_views.xml |
| contacts.menu_contacts_users | Users | contacts.menu_contacts | contacts.action_contacts_user | 100 | contacts | contacts/views/contacts_views.xml |
| credit_control.menu_credit_control_policy | Credit Control | sale.menu_sale | credit_control.action_credit_control_policy | 20 | credit_control | credit_control/views/credit_control_views.xml |
| document.menu_document | Documents |  |  | 40 | document | document/views/document_views.xml |
| document.menu_document_access | Access Grants | document.menu_document | document.action_document_access | 60 | document | document/views/document_views.xml |
| document.menu_document_attachment | Attachments | document.menu_document | document.action_document_attachment | 70 | document | document/views/document_views.xml |
| document.menu_document_audit | Audit Trail | document.menu_document | document.action_document_audit | 80 | document | document/views/document_views.xml |
| document.menu_document_distribution | Distributions | document.menu_document | document.action_document_distribution | 30 | document | document/views/document_views.xml |
| document.menu_document_document | All Documents | document.menu_document | document.action_document_document | 10 | document | document/views/document_views.xml |
| document.menu_document_review | Reviews | document.menu_document | document.action_document_review | 20 | document | document/views/document_views.xml |
| document.menu_document_share | Shares | document.menu_document | document.action_document_share | 50 | document | document/views/document_views.xml |
| document.menu_document_version | Versions | document.menu_document | document.action_document_version | 40 | document | document/views/document_views.xml |
| document.menu_document_workspace | Workspace | document.menu_document | document.action_document_workspace | 5 | document | document/views/document_views.xml |
| mail.menu_mail | Discuss |  |  | 55 | mail | mail/views/mail_views.xml |
| mail.menu_mail_activities | Activities | mail.menu_mail | mail.action_mail_activities | 20 | mail | mail/views/mail_views.xml |
| mail.menu_mail_activity_planner | Activity Planner | mail.menu_mail | mail.action_mail_activity | 50 | mail | mail/views/mail_views.xml |
| mail.menu_mail_activity_types | Activity Types | mail.menu_mail | mail.action_mail_activity_type | 60 | mail | mail/views/mail_views.xml |
| mail.menu_mail_channels | Channels | mail.menu_mail | mail.action_mail_channel | 70 | mail | mail/views/mail_views.xml |
| mail.menu_mail_chatter | Chatter | mail.menu_mail | mail.action_mail_chatter | 5 | mail | mail/views/mail_views.xml |
| mail.menu_mail_discuss | Discuss | mail.menu_mail | mail.action_mail_discuss | 10 | mail | mail/views/mail_views.xml |
| mail.menu_mail_followers | Followers | mail.menu_mail | mail.action_mail_followers | 40 | mail | mail/views/mail_views.xml |
| mail.menu_mail_messages | Messages | mail.menu_mail | mail.action_mail_message | 30 | mail | mail/views/mail_views.xml |
| message_center.menu_message_center | Message Center |  |  | 50 | message_center | message_center/views/message_center_views.xml |
| message_center.menu_message_center_access | Access Grants | message_center.menu_message_center | message_center.action_inbound_message_access | 20 | message_center | message_center/views/message_center_views.xml |
| message_center.menu_message_center_all | All Messages | message_center.menu_message_center | message_center.action_inbound_message | 10 | message_center | message_center/views/message_center_views.xml |
| message_center.menu_message_center_inbox | Inbox | message_center.menu_message_center | message_center.action_message_center_inbox | 5 | message_center | message_center/views/message_center_views.xml |
| project.menu_project | Project Management |  |  | 20 | project | project/views/project_views.xml |
| project.menu_project_assignment | Allocations | project.menu_project | project.action_project_assignment | 60 | project | project/views/project_views.xml |
| project.menu_project_board | Task Board | project.menu_project | project.action_project_board | 10 | project | project/views/project_views.xml |
| project.menu_project_gantt | Gantt | project.menu_project | project.action_project_gantt | 15 | project | project/views/project_views.xml |
| project.menu_project_project | Projects | project.menu_project | project.action_project_project | 30 | project | project/views/project_views.xml |
| project.menu_project_resource | Resources | project.menu_project | project.action_project_resource | 50 | project | project/views/project_views.xml |
| project.menu_project_service | Services | project.menu_project | project.action_project_service | 40 | project | project/views/project_views.xml |
| project.menu_project_task | All Tasks | project.menu_project | project.action_project_task | 20 | project | project/views/project_views.xml |
| purchase.menu_purchase | Purchase |  |  | 50 | purchase | purchase/views/purchase_views.xml |
| purchase.menu_purchase_order | Orders | purchase.menu_purchase | purchase.action_purchase_order | 10 | purchase | purchase/views/purchase_views.xml |
| resource.menu_resource | Resource Calendar |  |  | 25 | resource | resource/views/resource_views.xml |
| resource.menu_resource_attendance | Working Hours | resource.menu_resource | resource.action_resource_attendance | 20 | resource | resource/views/resource_views.xml |
| resource.menu_resource_calendar | Calendars | resource.menu_resource | resource.action_resource_calendar | 10 | resource | resource/views/resource_views.xml |
| resource.menu_resource_leave | Leaves & Holidays | resource.menu_resource | resource.action_resource_leave | 30 | resource | resource/views/resource_views.xml |
| resource.menu_resource_resource | Resources | resource.menu_resource | resource.action_resource_resource | 40 | resource | resource/views/resource_views.xml |
| sale.menu_sale | Sales |  |  | 40 | sale | sale/views/sale_views.xml |
| sale.menu_sale_order | Orders | sale.menu_sale | sale.action_sale_order | 10 | sale | sale/views/sale_views.xml |
| web.menu_applications | Applications |  | web.action_apps | 5 | web | web/data/web_views.xml |

## Appendix B: Action Catalog

| Qualified XML ID | Record model | Name | res_model | view_mode | Target | Module | Source |
| --- | --- | --- | --- | --- | --- | --- | --- |
| account.action_account_account | ir.actions.act_window | Chart of Accounts | account.account | list,form |  | account | account/views/account_views.xml |
| account.action_account_analytic_account | ir.actions.act_window | Analytic Accounts | account.analytic.account | list |  | account | account/views/account_views.xml |
| account.action_account_analytic_line | ir.actions.act_window | Analytic Lines | account.analytic.line | list |  | account | account/views/account_views.xml |
| account.action_account_analytic_plan | ir.actions.act_window | Analytic Plans | account.analytic.plan | list |  | account | account/views/account_views.xml |
| account.action_account_bank_statement | ir.actions.act_window | Bank Statements | account.bank.statement | list |  | account | account/views/account_views.xml |
| account.action_account_bank_statement_line | ir.actions.act_window | Bank Statement Lines | account.bank.statement.line | list |  | account | account/views/account_views.xml |
| account.action_account_journal | ir.actions.act_window | Journals | account.journal | list,form |  | account | account/views/account_views.xml |
| account.action_account_move | ir.actions.act_window | Journal Entries | account.move | list,form,search |  | account | account/views/account_views.xml |
| account.action_account_move_line | ir.actions.act_window | Journal Items | account.move.line | list |  | account | account/views/account_views.xml |
| account.action_account_payment | ir.actions.act_window | Payments | account.payment | list,form |  | account | account/views/account_views.xml |
| account.action_account_tax | ir.actions.act_window | Taxes | account.tax | list,form |  | account | account/views/account_views.xml |
| ai.action_ai_agent | ir.actions.act_window | Agents | ai.agent | list,form,search |  | ai | ai/views/ai_views.xml |
| ai.action_ai_agent_skill | ir.actions.act_window | Agent Skills | ai.agent.skill | list,form,search |  | ai | ai/views/ai_views.xml |
| ai.action_ai_chatbox | ir.actions.client | AI Chatbox | ai.agent.session |  |  | ai | ai/views/ai_views.xml |
| ai.action_ai_console | ir.actions.client | AI Management Console | ai.agent.session |  |  | ai | ai/views/ai_views.xml |
| ai.action_ai_dead_letter | ir.actions.act_window | Agent Dead Letters | ai.agent.dead_letter | list,form,search |  | ai | ai/views/ai_views.xml |
| ai.action_ai_message | ir.actions.act_window | Agent Messages | ai.agent.message | list,form,search |  | ai | ai/views/ai_views.xml |
| ai.action_ai_objective | ir.actions.act_window | Agent Objectives | ai.agent.objective | list,form,search |  | ai | ai/views/ai_views.xml |
| ai.action_ai_provider | ir.actions.act_window | Model Providers | ai.provider | list,form,search |  | ai | ai/views/ai_views.xml |
| ai.action_ai_reasoning | ir.actions.act_window | Agent Reasoning | ai.agent.reasoning | list,form,search |  | ai | ai/views/ai_views.xml |
| ai.action_ai_run | ir.actions.act_window | Agent Runs | ai.agent.run | list,form,search |  | ai | ai/views/ai_views.xml |
| ai.action_ai_session | ir.actions.act_window | Agent Sessions | ai.agent.session | kanban,list,form,search |  | ai | ai/views/ai_views.xml |
| base.action_fetchmail_server | ir.actions.act_window | Incoming Mail Servers | fetchmail.server | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_actions_act_url | ir.actions.act_window | URL Actions | ir.actions.act_url | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_actions_act_window | ir.actions.act_window | Window Actions | ir.actions.act_window | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_actions_act_window_close | ir.actions.act_window | Window Close Actions | ir.actions.act_window_close | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_actions_act_window_view | ir.actions.act_window | Window Action Views | ir.actions.act_window.view | list,form |  | base | base/data/settings_views.xml |
| base.action_ir_actions_actions | ir.actions.act_window | Actions | ir.actions.actions | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_actions_client | ir.actions.act_window | Client Actions | ir.actions.client | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_actions_report | ir.actions.act_window | Report Actions | ir.actions.report | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_actions_server | ir.actions.act_window | Server Actions | ir.actions.server | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_actions_todo | ir.actions.act_window | To-Do Actions | ir.actions.todo | list,form |  | base | base/data/settings_views.xml |
| base.action_ir_asset | ir.actions.act_window | Assets | ir.asset | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_attachment | ir.actions.act_window | Attachments | ir.attachment | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_config_parameter | ir.actions.act_window | System Parameters | ir.config_parameter | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_cron | ir.actions.act_window | Scheduled Actions | ir.cron | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_mail_server | ir.actions.act_window | Mail Servers | ir.mail_server | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_model | ir.actions.act_window | Models | ir.model | list,form,search |  | base | base/data/base_views.xml |
| base.action_ir_model_constraint | ir.actions.act_window | Constraints | ir.model.constraint | list,form |  | base | base/data/base_views.xml |
| base.action_ir_model_data | ir.actions.act_window | External Identifiers | ir.model.data | list,form,search |  | base | base/data/base_views.xml |
| base.action_ir_model_fields | ir.actions.act_window | Fields | ir.model.fields | list,form,search |  | base | base/data/base_views.xml |
| base.action_ir_module_category | ir.actions.act_window | Module Categories | ir.module.category | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_module_dependency | ir.actions.act_window | Module Dependencies | ir.module.module.dependency | list,form |  | base | base/data/settings_views.xml |
| base.action_ir_module_exclusion | ir.actions.act_window | Module Exclusions | ir.module.module.exclusion | list,form |  | base | base/data/settings_views.xml |
| base.action_ir_module_module | ir.actions.act_window | Modules | ir.module.module | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_neutralization_log | ir.actions.act_window | Neutralization Logs | ir.neutralization.log | list,form |  | base | base/data/settings_views.xml |
| base.action_ir_sequence | ir.actions.act_window | Sequences | ir.sequence | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_sequence_date_range | ir.actions.act_window | Sequence Date Ranges | ir.sequence.date_range | list,form |  | base | base/data/settings_views.xml |
| base.action_ir_ui_menu | ir.actions.act_window | Menus | ir.ui.menu | list,form,search |  | base | base/data/settings_views.xml |
| base.action_ir_ui_view | ir.actions.act_window | Views | ir.ui.view | list,form,search |  | base | base/data/settings_views.xml |
| base.action_report_paperformat | ir.actions.act_window | Paper Formats | report.paperformat | list,form,search |  | base | base/data/settings_views.xml |
| base.action_res_config_settings | ir.actions.act_window | General Settings | res.config.settings | form |  | base | base/data/settings_views.xml |
| contacts.action_contacts_bank | ir.actions.act_window | Banks | res.bank | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_company | ir.actions.act_window | Companies | res.company | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_country | ir.actions.act_window | Countries | res.country | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_country_group | ir.actions.act_window | Country Groups | res.country.group | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_country_state | ir.actions.act_window | Country States | res.country.state | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_directory | ir.actions.client | Contacts Directory | res.partner |  |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_partner | ir.actions.act_window | Partners | res.partner | list,kanban,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_partner_bank | ir.actions.act_window | Partner Bank Accounts | res.partner.bank | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_partner_category | ir.actions.act_window | Partner Tags | res.partner.category | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_partner_industry | ir.actions.act_window | Partner Industries | res.partner.industry | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| contacts.action_contacts_user | ir.actions.act_window | Users | res.users | list,form,search |  | contacts | contacts/views/contacts_views.xml |
| credit_control.action_credit_control_policy | ir.actions.act_window | Credit Control Policies | credit.control.policy | list,form |  | credit_control | credit_control/views/credit_control_views.xml |
| document.action_document_access | ir.actions.act_window | Document Access | document.access | list,form |  | document | document/views/document_views.xml |
| document.action_document_attachment | ir.actions.act_window | Document Attachments | document.attachment | list,form |  | document | document/views/document_views.xml |
| document.action_document_audit | ir.actions.act_window | Document Audit Trail | document.audit | list,form |  | document | document/views/document_views.xml |
| document.action_document_distribution | ir.actions.act_window | Document Distributions | document.distribution | list,form,search |  | document | document/views/document_views.xml |
| document.action_document_document | ir.actions.act_window | Documents | document.document | list,kanban,form,search |  | document | document/views/document_views.xml |
| document.action_document_review | ir.actions.act_window | Document Reviews | document.review | list,form,search |  | document | document/views/document_views.xml |
| document.action_document_share | ir.actions.act_window | Document Shares | document.share | list,form |  | document | document/views/document_views.xml |
| document.action_document_version | ir.actions.act_window | Document Versions | document.version | list,form |  | document | document/views/document_views.xml |
| document.action_document_workspace | ir.actions.client | Document Workspace | document.document |  |  | document | document/views/document_views.xml |
| mail.action_mail_activities | ir.actions.client | Activities | mail.activity |  |  | mail | mail/views/mail_views.xml |
| mail.action_mail_activity | ir.actions.act_window | Activities | mail.activity | list,kanban,form,search |  | mail | mail/views/mail_views.xml |
| mail.action_mail_activity_type | ir.actions.act_window | Activity Types | mail.activity.type | list,form,search |  | mail | mail/views/mail_views.xml |
| mail.action_mail_channel | ir.actions.act_window | Channels | mail.channel | list,form,search |  | mail | mail/views/mail_views.xml |
| mail.action_mail_chatter | ir.actions.client | Chatter |  |  |  | mail | mail/views/mail_views.xml |
| mail.action_mail_discuss | ir.actions.client | Discuss | mail.channel |  |  | mail | mail/views/mail_views.xml |
| mail.action_mail_followers | ir.actions.act_window | Followers | mail.followers | list,form,search |  | mail | mail/views/mail_views.xml |
| mail.action_mail_message | ir.actions.act_window | Messages | mail.message | list,form,search |  | mail | mail/views/mail_views.xml |
| message_center.action_inbound_message | ir.actions.act_window | Inbound Messages | mail.inbound.message | list,kanban,form,search |  | message_center | message_center/views/message_center_views.xml |
| message_center.action_inbound_message_access | ir.actions.act_window | Inbound Message Access | mail.inbound.message.access | list,form,search |  | message_center | message_center/views/message_center_views.xml |
| message_center.action_message_center_inbox | ir.actions.client | Message Center Inbox | mail.inbound.message |  |  | message_center | message_center/views/message_center_views.xml |
| project.action_project_assignment | ir.actions.act_window | Allocations | project.assignment | list,form,search |  | project | project/views/project_views.xml |
| project.action_project_board | ir.actions.act_window | Task Board | project.task | kanban,list,form |  | project | project/views/project_views.xml |
| project.action_project_gantt | ir.actions.act_window | Gantt | project.task | gantt,list,form |  | project | project/views/project_views.xml |
| project.action_project_project | ir.actions.act_window | Projects | project.project | list,form,search |  | project | project/views/project_views.xml |
| project.action_project_resource | ir.actions.act_window | Resources | project.resource | list,form,search |  | project | project/views/project_views.xml |
| project.action_project_service | ir.actions.act_window | Services | project.service | list,form,search |  | project | project/views/project_views.xml |
| project.action_project_task | ir.actions.act_window | Tasks | project.task | kanban,list,form,search |  | project | project/views/project_views.xml |
| project.action_report_task_html | ir.actions.report | Task Report (HTML) |  |  |  | project | project/data/project_reports.xml |
| project.action_report_task_pdf | ir.actions.report | Task Report (PDF) |  |  |  | project | project/data/project_reports.xml |
| project.server_action_archive_done | ir.actions.server | Archive Done Tasks |  |  |  | project | project/data/project_server_actions.xml |
| project.server_action_archive_done_code | ir.actions.server | Archive Done Tasks (Code Block) |  |  |  | project | project/data/project_server_actions.xml |
| project.server_action_escalate_overdue | ir.actions.server | Escalate Overdue Tasks |  |  |  | project | project/data/project_server_actions.xml |
| project.server_action_mark_high | ir.actions.server | Mark Tasks High Priority |  |  |  | project | project/data/project_server_actions.xml |
| purchase.action_purchase_order | ir.actions.act_window | Purchase Orders | purchase.order | list,form |  | purchase | purchase/views/purchase_views.xml |
| resource.action_resource_attendance | ir.actions.act_window | Working Hours | resource.calendar.attendance | list,form,search |  | resource | resource/views/resource_views.xml |
| resource.action_resource_calendar | ir.actions.act_window | Calendars | resource.calendar | list,form,search |  | resource | resource/views/resource_views.xml |
| resource.action_resource_leave | ir.actions.act_window | Leaves & Holidays | resource.calendar.leaves | calendar,list,form,search |  | resource | resource/views/resource_views.xml |
| resource.action_resource_resource | ir.actions.act_window | Resources | resource.resource | list,form,search |  | resource | resource/views/resource_views.xml |
| sale.action_sale_order | ir.actions.act_window | Sales Orders | sale.order | list,form |  | sale | sale/views/sale_views.xml |
| web.action_apps | ir.actions.act_window | Applications | ir.module.module | list,form |  | web | web/data/web_views.xml |
| web.action_my_profile | ir.actions.act_window | My Profile | res.users | form | new | web | web/data/web_views.xml |

## Appendix C: View Catalog

| Qualified XML ID | Type | Model | Inherits | Fields | Arch readonly | Buttons | Module | Source |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| account.view_account_form | form | account.account |  | 8 |  | 0 | account | account/views/account_views.xml |
| account.view_account_list | list | account.account |  | 6 |  | 0 | account | account/views/account_views.xml |
| account.view_analytic_account_list | list | account.analytic.account |  | 5 |  | 0 | account | account/views/account_views.xml |
| account.view_analytic_line_list | list | account.analytic.line |  | 7 |  | 0 | account | account/views/account_views.xml |
| account.view_analytic_plan_list | list | account.analytic.plan |  | 5 |  | 0 | account | account/views/account_views.xml |
| account.view_bank_statement_line_list | list | account.bank.statement.line |  | 7 |  | 0 | account | account/views/account_views.xml |
| account.view_bank_statement_list | list | account.bank.statement |  | 6 |  | 0 | account | account/views/account_views.xml |
| account.view_journal_form | form | account.journal |  | 10 |  | 0 | account | account/views/account_views.xml |
| account.view_journal_list | list | account.journal |  | 6 |  | 0 | account | account/views/account_views.xml |
| account.view_move_form | form | account.move |  | 15 |  | 2 | account | account/views/account_views.xml |
| account.view_move_line_list | list | account.move.line |  | 9 |  | 0 | account | account/views/account_views.xml |
| account.view_move_list | list | account.move |  | 9 |  | 2 | account | account/views/account_views.xml |
| account.view_move_search | search | account.move |  | 6 |  | 0 | account | account/views/account_views.xml |
| account.view_payment_form | form | account.payment |  | 11 |  | 2 | account | account/views/account_views.xml |
| account.view_payment_list | list | account.payment |  | 8 |  | 1 | account | account/views/account_views.xml |
| account.view_tax_form | form | account.tax |  | 8 |  | 0 | account | account/views/account_views.xml |
| account.view_tax_list | list | account.tax |  | 7 |  | 0 | account | account/views/account_views.xml |
| ai.view_ai_agent_dead_letter_form | form | ai.agent.dead_letter |  | 6 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_dead_letter_list | list | ai.agent.dead_letter |  | 5 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_dead_letter_search | search | ai.agent.dead_letter |  | 4 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_form | form | ai.agent |  | 10 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_list | list | ai.agent |  | 10 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_message_form | form | ai.agent.message |  | 7 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_message_list | list | ai.agent.message |  | 6 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_message_search | search | ai.agent.message |  | 5 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_objective_form | form | ai.agent.objective |  | 18 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_objective_list | list | ai.agent.objective |  | 8 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_objective_search | search | ai.agent.objective |  | 4 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_reasoning_form | form | ai.agent.reasoning |  | 8 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_reasoning_list | list | ai.agent.reasoning |  | 7 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_reasoning_search | search | ai.agent.reasoning |  | 4 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_run_form | form | ai.agent.run |  | 11 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_run_list | list | ai.agent.run |  | 8 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_run_search | search | ai.agent.run |  | 6 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_search | search | ai.agent |  | 6 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_session_form | form | ai.agent.session |  | 32 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_session_kanban | kanban | ai.agent.session |  | 8 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_session_list | list | ai.agent.session |  | 9 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_session_search | search | ai.agent.session |  | 6 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_skill_form | form | ai.agent.skill |  | 6 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_skill_list | list | ai.agent.skill |  | 5 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_agent_skill_search | search | ai.agent.skill |  | 3 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_provider_form | form | ai.provider |  | 7 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_provider_list | list | ai.provider |  | 6 |  | 0 | ai | ai/views/ai_views.xml |
| ai.view_ai_provider_search | search | ai.provider |  | 4 |  | 0 | ai | ai/views/ai_views.xml |
| base.res_config_settings_view_form | form | res.config.settings |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_fetchmail_server_form | form | fetchmail.server |  | 10 |  | 0 | base | base/data/settings_views.xml |
| base.view_fetchmail_server_list | list | fetchmail.server |  | 9 |  | 0 | base | base/data/settings_views.xml |
| base.view_fetchmail_server_search | search | fetchmail.server |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_url_form | form | ir.actions.act_url |  | 7 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_url_list | list | ir.actions.act_url |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_url_search | search | ir.actions.act_url |  | 3 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_window_close_form | form | ir.actions.act_window_close |  | 7 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_window_close_list | list | ir.actions.act_window_close |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_window_close_search | search | ir.actions.act_window_close |  | 2 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_window_form | form | ir.actions.act_window |  | 16 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_window_list | list | ir.actions.act_window |  | 6 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_window_search | search | ir.actions.act_window |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_window_view_form | form | ir.actions.act_window.view |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_act_window_view_list | list | ir.actions.act_window.view |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_actions_form | form | ir.actions.actions |  | 8 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_actions_list | list | ir.actions.actions |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_actions_search | search | ir.actions.actions |  | 2 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_client_form | form | ir.actions.client |  | 10 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_client_list | list | ir.actions.client |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_client_search | search | ir.actions.client |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_report_form | form | ir.actions.report |  | 11 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_report_list | list | ir.actions.report |  | 6 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_report_search | search | ir.actions.report |  | 3 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_server_form | form | ir.actions.server |  | 17 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_server_list | list | ir.actions.server |  | 6 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_server_search | search | ir.actions.server |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_todo_form | form | ir.actions.todo |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_actions_todo_list | list | ir.actions.todo |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_asset_form | form | ir.asset |  | 7 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_asset_list | list | ir.asset |  | 7 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_asset_search | search | ir.asset |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_attachment_form | form | ir.attachment |  | 13 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_attachment_list | list | ir.attachment |  | 7 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_attachment_search | search | ir.attachment |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_config_parameter_form | form | ir.config_parameter |  | 2 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_config_parameter_list | list | ir.config_parameter |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_config_parameter_search | search | ir.config_parameter |  | 2 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_cron_form | form | ir.cron |  | 14 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_cron_list | list | ir.cron |  | 9 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_cron_search | search | ir.cron |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_mail_server_form | form | ir.mail_server |  | 9 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_mail_server_list | list | ir.mail_server |  | 7 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_mail_server_search | search | ir.mail_server |  | 4 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_model_constraint_form | form | ir.model.constraint |  | 3 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_constraint_list | list | ir.model.constraint |  | 3 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_data_form | form | ir.model.data |  | 7 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_data_list | list | ir.model.data |  | 6 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_data_search | search | ir.model.data |  | 3 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_fields_form | form | ir.model.fields |  | 15 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_fields_list | list | ir.model.fields |  | 9 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_fields_search | search | ir.model.fields |  | 3 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_form | form | ir.model |  | 9 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_list | list | ir.model |  | 6 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_model_search | search | ir.model |  | 3 |  | 0 | base | base/data/base_views.xml |
| base.view_ir_module_category_form | form | ir.module.category |  | 7 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_category_list | list | ir.module.category |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_category_search | search | ir.module.category |  | 3 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_dependency_form | form | ir.module.module.dependency |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_dependency_list | list | ir.module.module.dependency |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_exclusion_form | form | ir.module.module.exclusion |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_exclusion_list | list | ir.module.module.exclusion |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_module_form | form | ir.module.module |  | 22 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_module_list | list | ir.module.module |  | 8 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_module_module_search | search | ir.module.module |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_neutralization_log_form | form | ir.neutralization.log |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_neutralization_log_list | list | ir.neutralization.log |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_sequence_date_range_form | form | ir.sequence.date_range |  | 6 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_sequence_date_range_list | list | ir.sequence.date_range |  | 6 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_sequence_form | form | ir.sequence |  | 11 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_sequence_list | list | ir.sequence |  | 9 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_sequence_search | search | ir.sequence |  | 3 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_ui_menu_form | form | ir.ui.menu |  | 6 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_ui_menu_list | list | ir.ui.menu |  | 6 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_ui_menu_search | search | ir.ui.menu |  | 3 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_ui_view_form | form | ir.ui.view |  | 11 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_ui_view_list | list | ir.ui.view |  | 8 |  | 0 | base | base/data/settings_views.xml |
| base.view_ir_ui_view_search | search | ir.ui.view |  | 5 |  | 0 | base | base/data/settings_views.xml |
| base.view_report_paperformat_form | form | report.paperformat |  | 13 |  | 0 | base | base/data/settings_views.xml |
| base.view_report_paperformat_list | list | report.paperformat |  | 7 |  | 0 | base | base/data/settings_views.xml |
| base.view_report_paperformat_search | search | report.paperformat |  | 3 |  | 0 | base | base/data/settings_views.xml |
| contacts.view_contacts_bank_form | form | res.bank |  | 12 | country_code | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_bank_list | list | res.bank |  | 11 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_bank_search | search | res.bank |  | 5 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_company_form | form | res.company |  | 33 | parent_path,country_code | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_company_list | list | res.company |  | 11 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_company_search | search | res.company |  | 6 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_form | form | res.country |  | 13 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_group_form | form | res.country.group |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_group_list | list | res.country.group |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_group_search | search | res.country.group |  | 2 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_list | list | res.country |  | 8 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_search | search | res.country |  | 4 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_state_form | form | res.country.state |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_state_list | list | res.country.state |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_country_state_search | search | res.country.state |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_bank_form | form | res.partner.bank |  | 15 | sanitized_acc_number,bank_name,bank_bic,country_code | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_bank_list | list | res.partner.bank |  | 11 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_bank_search | search | res.partner.bank |  | 6 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_category_form | form | res.partner.category |  | 7 | parent_path | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_category_list | list | res.partner.category |  | 5 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_category_search | search | res.partner.category |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_form | form | res.partner |  | 39 | complete_name,parent_name,email_formatted,country_code,vat_label | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_industry_form | form | res.partner.industry |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_industry_list | list | res.partner.industry |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_industry_search | search | res.partner.industry |  | 3 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_kanban | kanban | res.partner |  | 12 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_list | list | res.partner |  | 14 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_partner_search | search | res.partner |  | 11 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_user_form | form | res.users |  | 21 | active_partner | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_user_list | list | res.users |  | 11 |  | 0 | contacts | contacts/views/contacts_views.xml |
| contacts.view_contacts_user_search | search | res.users |  | 6 |  | 0 | contacts | contacts/views/contacts_views.xml |
| credit_control.view_credit_control_policy_form | form | credit.control.policy |  | 10 |  | 0 | credit_control | credit_control/views/credit_control_views.xml |
| credit_control.view_credit_control_policy_list | list | credit.control.policy |  | 10 |  | 0 | credit_control | credit_control/views/credit_control_views.xml |
| credit_control.view_sale_order_form_credit_control | form | sale.order | sale.view_sale_order_form | 9 |  | 0 | credit_control | credit_control/views/credit_control_views.xml |
| credit_control.view_sale_order_line_list_credit_control | list | sale.order.line | sale.view_sale_order_line_list | 2 |  | 0 | credit_control | credit_control/views/credit_control_views.xml |
| document.view_document_access_form | form | document.access |  | 4 |  | 0 | document | document/views/document_views.xml |
| document.view_document_access_list | list | document.access |  | 4 |  | 0 | document | document/views/document_views.xml |
| document.view_document_attachment_form | form | document.attachment |  | 4 |  | 0 | document | document/views/document_views.xml |
| document.view_document_attachment_list | list | document.attachment |  | 4 |  | 0 | document | document/views/document_views.xml |
| document.view_document_audit_form | form | document.audit |  | 9 | document_id,action,from_state,to_state,actor_uid,detail,ref_model,ref_id,recorded_at | 0 | document | document/views/document_views.xml |
| document.view_document_audit_list | list | document.audit |  | 9 |  | 0 | document | document/views/document_views.xml |
| document.view_document_distribution_form | form | document.distribution |  | 5 |  | 3 | document | document/views/document_views.xml |
| document.view_document_distribution_list | list | document.distribution |  | 5 |  | 3 | document | document/views/document_views.xml |
| document.view_document_distribution_search | search | document.distribution |  | 3 |  | 0 | document | document/views/document_views.xml |
| document.view_document_document_form | form | document.document |  | 19 |  | 3 | document | document/views/document_views.xml |
| document.view_document_document_kanban | kanban | document.document |  | 8 |  | 0 | document | document/views/document_views.xml |
| document.view_document_document_list | list | document.document |  | 10 |  | 2 | document | document/views/document_views.xml |
| document.view_document_document_search | search | document.document |  | 8 |  | 0 | document | document/views/document_views.xml |
| document.view_document_review_form | form | document.review |  | 7 |  | 2 | document | document/views/document_views.xml |
| document.view_document_review_list | list | document.review |  | 7 |  | 2 | document | document/views/document_views.xml |
| document.view_document_review_search | search | document.review |  | 4 |  | 0 | document | document/views/document_views.xml |
| document.view_document_share_form | form | document.share |  | 4 |  | 1 | document | document/views/document_views.xml |
| document.view_document_share_list | list | document.share |  | 4 |  | 1 | document | document/views/document_views.xml |
| document.view_document_version_form | form | document.version |  | 7 |  | 0 | document | document/views/document_views.xml |
| document.view_document_version_list | list | document.version |  | 7 |  | 0 | document | document/views/document_views.xml |
| mail.view_mail_activity_form | form | mail.activity |  | 8 |  | 2 | mail | mail/views/mail_views.xml |
| mail.view_mail_activity_kanban | kanban | mail.activity |  | 7 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_activity_list | list | mail.activity |  | 7 |  | 2 | mail | mail/views/mail_views.xml |
| mail.view_mail_activity_search | search | mail.activity |  | 7 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_activity_type_form | form | mail.activity.type |  | 3 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_activity_type_list | list | mail.activity.type |  | 3 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_activity_type_search | search | mail.activity.type |  | 2 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_channel_form | form | mail.channel |  | 4 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_channel_list | list | mail.channel |  | 4 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_channel_search | search | mail.channel |  | 4 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_followers_form | form | mail.followers |  | 5 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_followers_list | list | mail.followers |  | 5 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_followers_search | search | mail.followers |  | 5 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_message_form | form | mail.message |  | 11 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_message_list | list | mail.message |  | 10 |  | 0 | mail | mail/views/mail_views.xml |
| mail.view_mail_message_search | search | mail.message |  | 5 |  | 0 | mail | mail/views/mail_views.xml |
| message_center.view_inbound_message_access_form | form | mail.inbound.message.access |  | 4 |  | 1 | message_center | message_center/views/message_center_views.xml |
| message_center.view_inbound_message_access_list | list | mail.inbound.message.access |  | 4 |  | 1 | message_center | message_center/views/message_center_views.xml |
| message_center.view_inbound_message_access_search | search | mail.inbound.message.access |  | 4 |  | 0 | message_center | message_center/views/message_center_views.xml |
| message_center.view_inbound_message_form | form | mail.inbound.message |  | 15 |  | 0 | message_center | message_center/views/message_center_views.xml |
| message_center.view_inbound_message_kanban | kanban | mail.inbound.message |  | 8 |  | 0 | message_center | message_center/views/message_center_views.xml |
| message_center.view_inbound_message_list | list | mail.inbound.message |  | 10 |  | 0 | message_center | message_center/views/message_center_views.xml |
| message_center.view_inbound_message_search | search | mail.inbound.message |  | 8 |  | 0 | message_center | message_center/views/message_center_views.xml |
| project.report_task_qweb | qweb | project.task |  | 0 |  | 0 | project | project/data/project_reports.xml |
| project.view_assignment_form | form | project.assignment |  | 10 |  | 4 | project | project/views/project_views.xml |
| project.view_assignment_list | list | project.assignment |  | 9 |  | 2 | project | project/views/project_views.xml |
| project.view_assignment_search | search | project.assignment |  | 4 |  | 0 | project | project/views/project_views.xml |
| project.view_project_form | form | project.project |  | 11 |  | 5 | project | project/views/project_views.xml |
| project.view_project_list | list | project.project |  | 7 |  | 1 | project | project/views/project_views.xml |
| project.view_project_search | search | project.project |  | 5 |  | 0 | project | project/views/project_views.xml |
| project.view_resource_form | form | project.resource |  | 10 |  | 2 | project | project/views/project_views.xml |
| project.view_resource_list | list | project.resource |  | 8 |  | 1 | project | project/views/project_views.xml |
| project.view_resource_search | search | project.resource |  | 4 |  | 0 | project | project/views/project_views.xml |
| project.view_service_form | form | project.service |  | 8 |  | 2 | project | project/views/project_views.xml |
| project.view_service_list | list | project.service |  | 7 |  | 1 | project | project/views/project_views.xml |
| project.view_service_search | search | project.service |  | 3 |  | 0 | project | project/views/project_views.xml |
| project.view_task_form | form | project.task |  | 10 |  | 4 | project | project/views/project_views.xml |
| project.view_task_gantt | gantt | project.task |  | 13 |  | 0 | project | project/views/project_views.xml |
| project.view_task_kanban | kanban | project.task |  | 7 |  | 4 | project | project/views/project_views.xml |
| project.view_task_list | list | project.task |  | 9 |  | 3 | project | project/views/project_views.xml |
| project.view_task_search | search | project.task |  | 5 |  | 0 | project | project/views/project_views.xml |
| purchase.view_purchase_order_form | form | purchase.order |  | 10 |  | 5 | purchase | purchase/views/purchase_views.xml |
| purchase.view_purchase_order_line_list | list | purchase.order.line |  | 7 |  | 0 | purchase | purchase/views/purchase_views.xml |
| purchase.view_purchase_order_list | list | purchase.order |  | 6 |  | 1 | purchase | purchase/views/purchase_views.xml |
| resource.view_resource_attendance_form | form | resource.calendar.attendance |  | 9 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_attendance_list | list | resource.calendar.attendance |  | 8 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_attendance_search | search | resource.calendar.attendance |  | 3 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_calendar_form | form | resource.calendar |  | 10 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_calendar_list | list | resource.calendar |  | 6 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_calendar_search | search | resource.calendar |  | 3 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_leave_calendar | calendar | resource.calendar.leaves |  | 3 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_leave_form | form | resource.calendar.leaves |  | 7 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_leave_list | list | resource.calendar.leaves |  | 7 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_leave_search | search | resource.calendar.leaves |  | 3 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_resource_form | form | resource.resource |  | 6 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_resource_list | list | resource.resource |  | 6 |  | 0 | resource | resource/views/resource_views.xml |
| resource.view_resource_resource_search | search | resource.resource |  | 3 |  | 0 | resource | resource/views/resource_views.xml |
| sale.view_sale_order_form | form | sale.order |  | 10 |  | 7 | sale | sale/views/sale_views.xml |
| sale.view_sale_order_line_list | list | sale.order.line |  | 7 |  | 0 | sale | sale/views/sale_views.xml |
| sale.view_sale_order_list | list | sale.order |  | 6 |  | 1 | sale | sale/views/sale_views.xml |
| web.view_module_list | list | ir.module.module |  | 4 |  | 2 | web | web/data/web_views.xml |
| web.view_my_profile_form | form | res.users |  | 9 | login,company_id | 0 | web | web/data/web_views.xml |
