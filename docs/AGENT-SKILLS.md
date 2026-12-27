# Generation-Scoped Agent Skills

An agent skill is an addon-contributed, generation-scoped bundle of bounded instructions, a non-empty tool allowlist and an optional named model provider. Skills are declared in compiled Java alongside other addon AI contributions, published atomically with one `Registry` generation, validated against the generation's tool catalog, and audited on the durable agent session and run. Skills contain static instructions only: they are never executable scripts and do not introduce a script runtime, and every tool call still executes on the caller's `Env` under ACL, transactions and neutralization (invariant 22).

## Declaration and validation

`src/jodoo/core/meta/AiSkillSpec.java` is an immutable record `(name, description, instructions, allowedTools, providerName)` in the neutral `meta` package, so it imports no `agent`, `orm` or `config` types:

- `name` matches `^[a-z][a-z0-9_.-]{0,39}$`.
- `description` is required, non-blank and at most `MAX_DESCRIPTION = 256` characters.
- `instructions` is required, non-blank and at most `MAX_INSTRUCTIONS = 8_192` characters.
- `allowedTools` is required, non-empty, each entry matches `^[a-z][a-z0-9_]*$` and duplicates are removed preserving first-seen order.
- `providerName` is optional: blank strings normalize to `null`; otherwise it matches `^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$`.
- A four-argument constructor passes `null` for `providerName`.

`AddonCode.aiSkills()` (`src/jodoo/core/module/AddonCode.java`) defaults to an empty list. `AddonPackage.codeAiSkills(addon)` (`src/jodoo/core/module/AddonPackage.java`) collects one addon's declared skills, and `AiContributions` (`src/jodoo/core/meta/AiContributions.java`) carries them in its fourth component `skills`. `AiContributions` rejects null entries and duplicate skill names with `IllegalArgumentException("duplicate AI skill: ...")`, keeps a compatibility constructor without roles/skills, and exposes `skill(name)` for exact lookup.

## Generation publishing and rollback

`ModuleManager` aggregates `defsFor`, `handlersFor` and `aiFor` and publishes them together through `RegistryManager.setModuleDefs(defs, handlers, ai)`, so `Registry.ai.skills()` is pinned to the immutable generation created by the install/upgrade/uninstall operation (`features/agent_skills.feature`, `features/agent_runtime.feature`). Uninstall and failed-operation rollback (`rollback`/`rollbackTo`) withdraw or restore the whole `AiContributions` with the generation; earlier `Env` instances keep their pinned generation unchanged. Malformed or duplicate declarations fail during publication before the generation is committed. `meta` stays free of `agent`/`orm` imports; typed bridges remain in `agent` (`AiTool`, `AiProvider`).

## Skill execution and audit

`src/jodoo/core/agent/AgentSkillService.java` is the generation-scoped facade:

- `list(env)` returns deterministic descriptors with `name`, `description`, `allowed_tools` and an optional `provider`; it intentionally omits `instructions`.
- `describe(env, name)` returns the same descriptor plus `instructions`.
- `require(env, name)` rejects blank or unknown names with `IllegalArgumentException("unknown AI skill: ...")`.
- `requireRunnable(env, name)` additionally checks every tool in `allowedTools` against `new ToolRegistry(env.reg).names()` and fails when any declared tool is absent from the generation.
- `start(env, name, prompt, config)` resolves the skill's named provider through `AgentService.provider(env, config, providerName)` or the default provider through `AgentService.provider(env, config)`, both of which enforce `Neutralization.assertEgressAllowed(env, "ai.provider")` and `ai.enabled`.
- `run(env, name, prompt, provider, maxIterations, timeoutMillis)` runs with an injected provider after the same `requireRunnable` check.
- `systemPrompt(skill)` composes `AgentLoop.SYSTEM + "\n\nSkill " + name + ": " + description + "\n" + instructions`.

`runSkill` builds `new ToolRegistry(env.reg, Set.copyOf(skill.allowedTools()))`, so the provider is offered only the skill's declared tools and calls to any other tool are rejected by `ToolRegistry`; execution then calls `AgentLoop.run(env, prompt, provider, tools, maxIterations, timeoutMillis, attributes)` with `attributes = {"skill": name, "system_prompt": systemPrompt}`. `AgentLoop.run` constructs its `AgentSessionService` with `.withApprovalTools(Set.of()).withAllowedTools(tools.names())` and passes the attributes into session creation, preventing the loop from dispatching tools outside the supplied `ToolRegistry`.

`AgentSessionService` (`src/jodoo/core/agent/AgentSessionService.java`) reads optional `system_prompt` from creation attributes, bounds it to 16,384 characters (`boundedSystemPrompt`) and otherwise falls back to `AgentLoop.SYSTEM`; it persists `system_prompt` and `system_prompt_hash` (`Integer.toHexString(systemPrompt.hashCode())`) on `ai.agent.session`, passes the persisted prompt to `provider.complete` in `step`, and propagates `skill` (plus existing `role`, `envelope_id`, `correlation_id`, `agent`) attributes to session and run rows. `src/jodoo/core/ir/AgentDefs.java` declares `ai.agent.session.skill` (`CHAR`), `ai.agent.session.system_prompt` (`TEXT`), `ai.agent.session.system_prompt_hash` (`CHAR`) and `ai.agent.run.skill` (`CHAR`).

Business tools invoked by a skill run on the caller's `Env` without `sudo()`: the caller's ACL, field groups and record rules apply, denied operations surface as tool error steps, and neutralization rejects the run before a provider call or audit row. Unknown skills, declared tools missing from the generation, missing named providers, `ai.enabled=false` and null providers all fail closed with `IllegalArgumentException` before the session/run rows are written; the registry generation and stored data stay unchanged.

## JSON-RPC and the `ai` addon

`src/jodoo/core/agent/AgentService.java` adds `provider(env, config, name)`, `startSkill(env, skillName, prompt, config)` (delegating to `AgentSkillService.start`) and `runSkill(env, skillName, prompt, provider, maxIterations, timeoutMillis)`. `src/jodoo/core/http/RpcServer.java` dispatches three model-scoped JSON-RPC methods on the same `ai` model surface:

| Method | Arguments (positional or keyword) | Result |
| :--- | :--- | :--- |
| `ai_agent_skill_list` | none | deterministic list of safe skill descriptors without `instructions` |
| `ai_agent_skill_describe` | `name` (or `args[0]`) | one descriptor including `instructions` |
| `ai_agent_skill_run` | `skill` and `prompt` (or `args[0]`, `args[1]`) | `AgentLoop.Result.toMap()` with `status`, `output`, `steps`, `iterations` and audit metadata |

The opt-in `addons/ai/` package (`manifest.toml`: `name = "ai"`, `category = "AI"`, `sequence = 250`, `auto_install = false`, `depends = ["base", "web"]`, `code = ["jodoo.addons.ai.models.AiModels"]`) is the shipped example and production carrier for the SPI. `AiModels implements AddonCode` contributes:

- `aiTools()` — `partner_count`, a read-only tool returning `env.search("res.partner", Query.of()).size()` with no accepted arguments.
- `aiProviders()` — the deterministic `scripted` provider, which calls `partner_count` on its first completion and returns `"addon provider done"` once a `tool` message is present.
- `aiRoles()` — internal agent role declarations (see the agent routing and objective mechanisms).
- `aiSkills()` — `partner_review` (description "Review accessible partners with a read-only count and summary", instructions to use `partner_count` without modifying data, allowlist `["partner_count", "search_read"]`, provider `scripted`) and `partner_summary` (description "Summarize accessible partners using the configured agent provider", instructions to use `partner_count`, allowlist `["partner_count"]`, no named provider).
- `models()` / `methods()` — via `AiDefs` and `AiConfigService`, declares addon-owned `ai.agent` and `ai.agent.skill` management models with `ir.model.access` rows and validated `create`/`write` method layers.

Installing `ai` publishes its one tool, one provider, two skills, the `ai.agent` and `ai.agent.skill` management models and their ACL/UI data with the new generation; uninstalling withdraws them (together with the addon's XML views, actions, menus, assets and stale agent principals) while a pinned earlier generation still observes them (`addons/ai/tests/java/jodoo/addons/ai/AgentSkillBddTest.java`, `AiConsoleBddTest.java`, `AiAgentManagementBddTest.java`). `addons/ai/README.rst` and `addons/ai/DESCRIPTION.rst` document the package layout, contributions, UI and opt-in installation.

## Chatbox and management console

`addons/ai/views/ai_views.xml` declares primary list/form/search views for `ai.agent.session`, `ai.agent.run`, `ai.agent.message`, `ai.agent.objective`, `ai.agent.dead_letter`, `ai.agent.reasoning`, `ai.agent` and `ai.agent.skill`, a session kanban view (`js_class="ai_session_board"`, `default_group_by="state"`), window actions (including `action_ai_agent` and `action_ai_agent_skill`), the `ai.console` and `ai.chatbox` client actions (`ir.actions.client` with `res_model="ai.agent.session"`) and nested `lucide:sparkles` menus (including Agent Definitions and Skills); `[assets]` `web.assets_backend` bundles `static/src/css/ai_console.css` and `static/src/js/ai_console.js`. The `ai.chatbox` component lists safe skill descriptors through `ai_agent_skill_list`, submits prompts through `ai_agent_skill_run` (or `ai_agent_run` when no skill is selected, rejecting undeclared skills), loads recent sessions and their transcripts, links session/run forms and renders all dynamic values with `escapeHtml`. The `ai.console` component aggregates model counts across the AI runtime and management models, state distributions, agent and skill management sections, available skill cards and recent sessions, runs, objectives and dead letters, offers header links to the agent and skill management lists, navigates only allowlisted models through `ui.openView` and opens records with `openForm`; `ai_session_board` extends the kanban view with metadata badges for `state`, `skill`, `provider_name`, `iteration_count` and `tool_calls_used`. Both assets are served only while `ai` is installed and return 404 otherwise.

## Agent and skill management models

`addons/ai/models/AiDefs.java` declares two addon-owned models protected by `security/ir.model.access.csv`:

- `ai.agent` — `name`, `description`, `message_kind` (default `"task"`), `domain`, `model`, `xmlid`, `allowed_tools` (text allowlist), `provider_name`, `handoff_policy` (`human` / `dead_letter` / `auto`, default `"human"`) and `active` (default true).
- `ai.agent.skill` — `name`, `description`, `instructions`, `allowed_tools` (text allowlist), `provider_name` and `active` (default true).

`AiConfigService.createAgent`/`writeAgent`/`createSkill`/`writeSkill` install `create`/`write` method layers that build an `AiAgentSpec`/`AiSkillSpec` from the merged record values, validate names, required fields, tool allowlists, providers and handoff policies with the same contracts as addon declarations, reject duplicates and names already declared by an installed addon, then delegate to the base ORM through `Call.superWith`; rejected writes leave stored records unchanged. The management screens expose primary list/form/search views, window actions, nested menus and console cards/records.

At runtime `AgentRoleService.roles`/`role` and `AgentSkillService.list`/`require` resolve generation declarations first and then active stored records (read through `env.sudo()` for system lookup only; tool execution still uses the caller's `Env`), deduplicating by name and skipping malformed rows fail-closed. Inactive records are hidden from routing, provisioning and skill listing. Uninstalling `ai` withdraws the management models, ACL rows, views, actions, menus and skill/role resolution, and `AgentRoleService.withdrawUninstalled` removes agent `res.users` principals that no longer resolve.

## Verification and boundaries

- Core specification `features/agent_skills.feature` has five scenarios in 1:1 correspondence with `test/jodoo/core/bdd/AgentSkillBddTest.java`, registered in `TestSuite.CLASSES`: generation publish/rollback and rejection of duplicate/malformed skills; skill run composing the prompt, restricting tools to the allowlist, executing on the caller `Env` and auditing `skill`/`system_prompt`; caller ACL preservation and neutralization blocking with no side effects; fail-closed rejection of unknown skills, missing tools, missing providers and `ai.enabled=false`; JSON-RPC list/describe/run.
- Addon specification `addons/ai/tests/features/agent_skills.feature` has three scenarios with `addons/ai/tests/java/jodoo/addons/ai/AgentSkillBddTest.java` declared in `manifest.toml` `[tests]`: install/uninstall generation lifecycle, provider-backed runs of `partner_review` and `partner_summary`, and fail-closed validation.
- Addon specification `addons/ai/tests/features/ai_console.feature` has two scenarios with `addons/ai/tests/java/jodoo/addons/ai/AiConsoleBddTest.java` declared in `manifest.toml` `[tests]`: the `ai` addon's views, actions, menus, served dedicated CSS/JS assets and dataset/action entry points while installed (withdrawn on uninstall), and the chatbox JSON-RPC flow (`ai_agent_skill_list`, `ai_agent_skill_run`) persisting session skill and system prompt audit; `addons/ai/tests/js/ai_console.test.js` covers the `ai_session_board`, `ai.chatbox` and `ai.console` components against mocked dataset/RPC services, including the agent and skill management tiles, cards and navigation.
- Addon specification `addons/ai/tests/features/ai_agent_management.feature` has three scenarios with `addons/ai/tests/java/jodoo/addons/ai/AiAgentManagementBddTest.java` declared in `manifest.toml` `[tests]`: management views/actions/menus/ACL and webclient CRUD validation with duplicate/declaration-collision rejection, active stored records driving runtime skill listing/runs and agent role resolution/provisioning while inactive records are hidden and writes are validated, and uninstall withdrawal of models, UI data, stored-record resolution and stale agent principals.
- `features/agent_runtime.feature` and `AgentRuntimeBddTest.java` assert the `ai` addon's tool, provider and skills per generation and their withdrawal on uninstall.
- Boundaries: skills are generation-scoped declarations pinned to a `Registry` generation (changing declarations requires an install/upgrade/uninstall publish) optionally supplemented by validated active `ai.agent.skill` records owned by an installed addon (`ai.agent` records equally supplement roles); a skill cannot add tools or providers itself and cannot bypass `ToolRegistry`, ACL, `Env` transactions or the neutralization/`ai.enabled` gates; `list` never exposes instructions, and instructions should be treated as non-secret operational guidance rather than credentials; loop iteration/timeout bounds, 32 KiB tool-output truncation and 16,384-character system-prompt bounds remain the only runtime limits.
