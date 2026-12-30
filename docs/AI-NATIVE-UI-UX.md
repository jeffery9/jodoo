# AI-Native UI/UX Plan

**Status**: Planning document (no implementation yet)
**Scope**: Next-generation Web Client interaction model that makes AI a first-class, context-aware capability rather than a standalone chatbox
**Related documents**: `docs/WEB-DESIGN-SYSTEM.md` (visual authority), `docs/WEB-CLIENT-SPEC.md` (component/action/dataset contract), `docs/AGENT-SKILLS.md` (skill declarations), `docs/AGENT-HANDOFF-PAGE-SPEC.md` (JAH-* checkpoint contract), `docs/ROADMAP.md` R21/R46–R50/R54

## 1. Vision and Problem

The current `ai` addon delivers a solid agent runtime (R21), durable sessions with pause/resume (R46), agent roles and inbound routing (R47), rule reasoning (R48), autonomous objectives (R49), generation-scoped skills (R50), and Handoff Pages (R54). Its Web Client surfaces — `ai.chatbox` and `ai.console` — are **AI-centric destinations**: the user must leave the record they are working on, open a separate client action, pick a skill, and re-describe the context in prose.

"AI-native" means three shifts:

1. **From destination to context**: the assistant knows the active app, action, view, model, selected record ids, and form values, and carries that context into every request.
2. **From chat to bounded skills**: the primary unit of work is a declared, allowlisted `AiSkillSpec` or agent tool running on the caller's `Env`, not an unbounded free-form prompt.
3. **From answer to durable workflow**: every interaction maps to an `ai.agent.session` / `ai.agent.run` / `ai.agent.message` transcript, with explicit human confirmation at checkpoints and Handoff Pages (R54) when authority or external effects are involved.

Visual language stays governed by `docs/WEB-DESIGN-SYSTEM.md`: no new brand hue, token-only colors, frosted-glass overlays, first-class `runtime.Component` + QWeb composition, strict CSP.

## 2. Current Baseline

| Area | Implemented today |
| :--- | :--- |
| UI surfaces | `addons/ai/static/src/js/ai_console.js`, `ai_console.css`, `ai_console.xml`: `ai.chatbox` (client action tag) and `ai.console`; QWeb templates `ai.AiChatbox`, `ai.AiComposer`, `ai.AiConversation`, `ai.AiBubble`, `ai.AiSessions`, `ai.AiConsole` |
| Agent JSON-RPC | `ai_agent_run`, `ai_agent_inspect`, `ai_agent_session_start`, `ai_agent_session_advance`, `ai_agent_session_handoff`, `ai_agent_session_inspect`, `ai_agent_skill_list`, `ai_agent_skill_describe`, `ai_agent_skill_run` |
| Runtime | `AgentService`, `AgentSessionService`, `AgentSkillService`, `AgentRoleService`, `AgentProviderService`, `ToolRegistry` (nine built-in CRUD/metadata tools plus generation-scoped addon tools), all executing on the caller's `Env` |
| Durable state | `ai.agent`, `ai.agent.skill`, `ai.provider`, `ai.agent.session`, `ai.agent.run`, `ai.agent.message`, `ai.agent.objective`, `ai.agent.dead_letter`, `ai.agent.reasoning` |
| Checkpoints | R54 Handoff Pages, bound-operator Page Sessions, grant-scoped operations, Read-only Receipt, channel delivery |
| Shell | One `data-shell-surface` container set in `addons/web/static/index.html`; `#command-open` command palette; systray registry; `web.HtmlEditor` shared component |
| Safety | `ai.enabled=false` default, R34 neutralization egress gate, invariant 22 no implicit elevation, invariant 43 componentization, strict CSP and escaped text |

## 3. Information Architecture

Five user-facing surfaces, ordered by priority, plus the existing admin console:

### 3.1 Global AI Dock (P1)
- Entry in the existing `#command-open` command palette (`chrome.command_palette`) and, optionally, a systray `ai.assistant` item registered in `registry.category("systray")` with `isDisplayed` gated by `ai.enabled` and user permission.
- Opens a frosted-glass side panel (`chrome.ai_dock` slot) overlaying the workspace without unmounting the active view.
- Shows: context chip (active app / action / model / selection), skill picker from `ai_agent_skill_list`, prompt composer, session history, and run status.
- Reuses `web.AppsGrid`-style glass surface tokens and `@keyframes surface-in`; `Escape` closes the dock.

### 3.2 Record-Context Panel (P2)
- A composable `data-slot="ai:context"` host in `web.FormView` and `web.ListView` (or `web.ControlPanel` secondary row) populated by an `ai.context_panel` registry provider when the active model declares AI context.
- Context payload is assembled from the current view descriptor, `resModel`, `resIds`, `activeFields`, and search/filter state — never from hidden privileged fields.
- Offers contextual skill chips (e.g. "Summarize record", "Explain this view", "Draft follow-up") plus a free-form prompt constrained to the same context.
- Actions that write require the same ACL/field-group/record-rule checks and an explicit confirmation step.

### 3.3 Inline AI Affordances (P3)
- Field-level or row-level suggestion chips rendered as leaf components, never auto-mutating values: "Suggest value", "Explain", "Check consistency".
- Accepting a suggestion writes through the normal `Env` path so undo, onchange, and validation apply; rejecting leaves the record untouched.
- Optional visual cue (quiet purple dot / sparkle glyph from the offline allowlist) rather than noisy decorations.

### 3.4 Conversation-First Workspace (P2–P3)
- Modernize `ai.chatbox` from imperative DOM construction into first-class QWeb components with slots: `ai.AiDock`, `ai.AiComposer`, `ai.AiTranscript`, `ai.AiRunTimeline`, `ai.AiContextChip`, `ai.AiCheckpointCard`, `ai.AiSessionList`.
- True message stream with session/run state (`draft`, `running`, `paused`, `awaiting_human`, `done`, `failed`), tool-call timeline, and escaped rendering of model output (no raw HTML injection).
- Links to `ai.agent.session` / `ai.agent.run` inspection and to R54 Handoff Pages for checkpoint continuation.

### 3.5 Human-in-the-Loop Checkpoint Surface (P3)
- When a run enters `awaiting_human` or produces a Handoff Page, show an inline `ai.AiCheckpointCard` with the bounded decision, required fields, and a link to the isolated Page Runtime (`/web/ai/handoff/...`).
- Never bypass the bound-operator authority, `Idempotency-Key`, CSRF/Origin checks, or the Read-only Receipt defined by `docs/AGENT-HANDOFF-PAGE-SPEC.md`.

### 3.6 AI Console (existing, P4 polish)
- `ai.console` remains the administration plane (agents, skills, providers, sessions, runs, objectives, dead letters, reasoning). Align its CSS with `docs/WEB-DESIGN-SYSTEM.md` tokens; do not mix admin controls into the end-user dock.

## 4. Context Contract

A single neutral context descriptor is passed from the Web Client to every AI surface:

```json
{
  "app": "project",
  "action": { "id": 12, "model": "ir.actions.act_window" },
  "view": { "type": "form", "resModel": "project.task", "resIds": [42] },
  "selection": [42],
  "fields": ["name", "state", "deadline"],
  "filters": [],
  "generation": 17,
  "uid": 1
}
```

- **Origin**: produced by the active `ActionContainer` / `View` descriptor, never inferred from URL strings or global DOM scraping.
- **Least privilege**: context is advisory display metadata; the backend always re-reads records through the caller's `Env` and enforces `AclService`, field groups, record rules, and R18 `allowed_company_ids`.
- **Pinning**: `generation` is passed for UI consistency; the server resolves the current generation and rejects stale implied assumptions without elevating privileges.
- **No uid override**: the logged-in uid remains fixed (uid-switching is forbidden); `on_behalf_of_uid` on objectives is an explicit backend-governed property, not a client switch.

## 5. Interaction Patterns

| Pattern | Rule |
| :--- | :--- |
| Explicit intent | AI never writes, sends, or deletes without an explicit user action (click, keyboard confirmation, or bound Handoff Page completion) |
| Skill-first | Declared skills are the default entry; free-form prompts use the configured default agent provider only when enabled |
| Progress and cancellation | Long runs show session state, iteration/tool count, and a Cancel/Pause control mapped to `ai_agent_session_advance` / `ai_agent_session_handoff` |
| Tool transparency | Tool calls are displayed as read-only timeline entries (tool name, target model, bounded result summary); secrets and credentials never appear |
| Confirmation for writes | Prospective writes preview the target model, record ids, and field names before execution; ACL denial is surfaced as a plain error |
| Checkpoint handoff | `awaiting_human` opens a checkpoint card or Handoff Page; no silent auto-approval |
| Failure and retry | Provider errors, disabled runtime, neutralization denial, and invalid context show actionable messages with Retry / Open Console |
| Motion | Dock and checkpoint cards use `surface-in .2s var(--ease)`; `prefers-reduced-motion: reduce` honored |
| Keyboard | `Ctrl+K` opens command palette; `Escape` closes dock; focus trapped in modal/dock and restored on close |

## 6. Component and Composition Architecture

- Follow AGENTS.md invariant 43: every AI UI unit is a first-class `runtime.Component` with an external QWeb template registered by `t-name` and referenced through `static get template()`. No structural `innerHTML` concatenation in JS.
- Composition: `ai.AiDock` mounts `ai.AiComposer`, `ai.AiTranscript`, `ai.AiContextChip`, and `ai.AiSessionList` into `[data-slot="..."]` hosts via `Component.add(child, "slot")`.
- Registry contributions (generation-scoped where addon-owned):
  - `registry.category("ai.context_provider")`: maps `resModel` to a context descriptor and allowed skill hints.
  - `registry.category("ai.surface")` (planned): lets addons contribute contextual affordances without modifying core views.
- Addon ownership: `addons/ai/static/src/xml/ai_console.xml` and `ai_console.js` migrate to composed templates, registered in `addons/ai/manifest.toml` `[assets]`; `ai.console` and `ai.chatbox` remain available as client actions during migration.
- Shared components: reuse `web.HtmlEditor` for rich prompt drafting; reuse `web.EmptyState`, `web.About` dialog patterns, and `--glass-*` / `--radius-*` / `--shadow-lg` tokens from `docs/WEB-DESIGN-SYSTEM.md`.

## 7. Visual Design Alignment

- **Color**: no new hue; brand purple `--odoo-purple` / `--accent`, soft fills `--odoo-purple-soft`, semantic states `--ok`, `--warn`, `--error`. Running/paused/done states use semantic tokens plus text labels, not color alone.
- **Surfaces**: dock and checkpoint cards use `--glass-panel`, `backdrop-filter`, `--glass-border`, inset highlight, `--shadow-lg`; workspace stays untouched behind the dock.
- **Typography & controls**: same font stack, uppercase small labels, pill buttons, segmented skill picker, focus halo `--ring`.
- **Iconography**: offline allowlisted `fa-*` glyphs or the built-in default icon; no external icon fonts or Apple/other-product assets.
- **Dark mode**: deep purple bar (`#5B4F80`), light lavender `--accent`, readable muted text; verified with screenshots in both themes.

## 8. Security, Privacy and Verification Boundaries

- `ai.enabled=false` remains the default; no UI affordance initiates network egress when disabled or when R34 neutralization denies the caller.
- All AI tool calls execute on the caller's `Env` (invariant 22); the UI never sends `sudo` flags, raw credentials, or provider keys; `ai.provider.access_token` stays read-masked (R35).
- Model output is untrusted: escaped text only, bounded length, no `safe_eval`, no raw HTML injection, no script execution.
- CSP-safe: no inline `<style>` or inline style attributes; strict `Content-Security-Policy` headers unchanged.
- Handoff Pages remain isolated sandboxed documents with their own Page Session and grant checks (R54); the dock only links to them.
- Deterministic ESM bundles rebuilt by `./run-tests.sh` after runtime JS changes.

## 9. Phased Delivery

| Phase | Deliverables | Gates |
| :--- | :--- | :--- |
| **P1 — Global AI Dock** | Context descriptor from `ActionContainer`; `ai.AiDock` / `ai.AiComposer` / `ai.AiContextChip` in `#command-open` palette; skill list + run/pause/cancel; light/dark screenshots | `features/ai_native_ui.feature` + `addons/ai/tests/js/ai_native_ui.test.js`; `ai.enabled=false` and hostile-output tests; `./run-tests.sh` green |
| **P2 — Durable Transcript & Record Context** | Migrate `ai.chatbox` to composed QWeb components; `ai.context_panel` registry; Form/List `ai:context` slot; run timeline and session inspection | Gherkin scenarios for context accuracy, ACL-filtered reads, transcript escaping; browser screenshots on Home, Form, List |
| **P3 — Inline Affordances & Checkpoints** | Opt-in field/row suggestion chips with preview+confirm; `ai.AiCheckpointCard` and Handoff Page linking; addon `ai.surface` contributions | Rollback/undo and denial tests, checkpoint authority tests, no silent writes |
| **P4 — Console & Polish** | Align `ai.console` with `docs/WEB-DESIGN-SYSTEM.md`; accessibility pass (focus trap, ARIA, reduced motion), responsive 360/768/1280 px UAT | Full JS/Java suite, screenshot baseline update in `docs/WEB-DESIGN-SYSTEM.md` §9 |

Each phase ships Gherkin scenarios, TDD red→green→refactor tests registered in `TestSuite.CLASSES`, English Conventional Commit, and `./run-tests.sh` PASS with no external network call.

## 10. Open Decisions

1. **Transport for progress**: bounded long-poll on `ai_agent_session_inspect` (pure JDK, matches existing bus/session patterns) versus a new SSE route; default to bounded polling to avoid a new transport surface.
2. **Default surface priority**: command-palette dock first (P1) versus record-context panel first; default to the dock because it works on every view without per-model declarations.
3. **Inline suggestions**: first phase limited to read-only explanations and previews, with writes only after explicit confirm; confirm before enabling any field value suggestion.
4. **Localization**: all UI labels remain English in source, localized through `i18n` catalogs when needed.
