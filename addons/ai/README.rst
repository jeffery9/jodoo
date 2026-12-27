AI Addon
========

Production AI addon for jodoo extending the built-in agent runtime through the
generation-scoped AI SPI, with persisted agent, skill and model-provider
management records, a chatbox client action and an AI management console.

Layout
------

The package follows the Odoo addon physical layout, with compiled Java in place
of Python modules:

.. code-block:: text

   addons/ai/
   ├── manifest.toml                       Addon descriptor
   ├── README.rst                          This document
   ├── DESCRIPTION.rst                     Application description
   ├── models/AiModels.java                AI tool, provider and agent skills
   ├── models/AiDefs.java                  ai.agent, ai.agent.skill and ai.provider models
   ├── models/AiConfigService.java         Validated CRUD method layers
   ├── security/ir.model.access.csv        Management model ACL rows
   ├── views/ai_views.xml                  Primary views, actions and menus
   ├── static/src/
   │   ├── js/ai_console.js                Chatbox, console and kanban board
   │   └── css/ai_console.css              Dedicated offline styles
   └── tests/
       ├── features/agent_skills.feature   Addon-owned Gherkin specifications
       ├── features/ai_console.feature
       ├── features/ai_agent_management.feature
       ├── features/ai_provider_management.feature
       ├── java/jodoo/addons/ai/AgentSkillBddTest.java
       ├── java/jodoo/addons/ai/AiConsoleBddTest.java
       ├── java/jodoo/addons/ai/AiAgentManagementBddTest.java
       ├── java/jodoo/addons/ai/AiProviderManagementBddTest.java
       └── js/ai_console.test.js           Executable component tests

Contributions
-------------

The addon depends on ``base`` and ``web`` and is not auto-installed
(``auto_install = false``). Installing it publishes the read-only
``partner_count`` tool, the deterministic ``scripted`` model provider, internal
agent roles and the ``partner_review`` and ``partner_summary`` agent skills with
the active ``Registry`` generation; uninstalling withdraws them (including its
XML views, actions, menus, management models/ACL rows and assets) while earlier
pinned generations remain immutable. Every tool executes on the caller's ``Env``
and no provider call or tool execution bypasses ACL, transactions,
neutralization or the bounded agent loop.

Agent and skill management
--------------------------

``models/AiDefs.java`` declares two addon-owned, ACL-protected models:
``ai.agent`` (name, description, message kind, domain, model, xmlid, allowed
tools, provider name, handoff policy and active) and ``ai.agent.skill`` (name,
description, instructions, allowed tools, provider name and active).
``AiConfigService`` installs ``create``/``write`` method layers that validate
every record against the same ``AiAgentSpec`` / ``AiSkillSpec`` contracts as
addon declarations, reject duplicate names and names already declared by an
installed addon, and delegate accepted writes to the base ORM. The core
At runtime ``AgentRoleService.roles``/``role`` and ``AgentSkillService.list``/``require``
merge generation-scoped declarations with active stored records (declarations
first; malformed rows fail closed and are skipped), so managed records drive
routing, provisioning and skill runs without bypassing caller ACLs. Uninstalling
the addon withdraws the models, ACL rows, views, actions and menus, and the
runtime returns to the generation declarations only.

Provider management
-------------------

``ai.provider`` (name, description, url, model, ``access_token``, timeout millis
and active) stores OpenAI-compatible provider configurations validated by
``AiConfigService`` through ``AiProviderConfig``: URLs must be absolute
``http``/``https`` URIs without embedded credentials, models default to
``"default"``, timeouts must lie in 100..600000 ms (default 30000), and duplicate
or addon-declared names are rejected. ``access_token`` is encrypted at rest and
masked on reads (``******`` for non-superuser callers) and is never included in
list/search views, console payloads or diagnostics. The host registers the
``ai.provider.secret`` masking key from ``JODOO_AI_PROVIDER_SECRET_KEY`` through
``host/AiProviderComposition.java``; without that key protected token access
fails closed. ``AgentProviderService`` resolves active stored providers and
``AgentService.provider`` uses a named generation provider, then a named stored
provider, otherwise the first generation provider, first active stored provider
or the built-in provider; durable sessions persist the selected provider name and
re-resolve it on later steps. Uninstalling the addon withdraws provider
management and stored provider resolution.

User interface
--------------

``views/ai_views.xml`` declares primary list/form/search views for
``ai.agent.session``, ``ai.agent.run``, ``ai.agent.message``,
``ai.agent.objective``, ``ai.agent.dead_letter``, ``ai.agent.reasoning``,
``ai.agent``, ``ai.agent.skill`` and ``ai.provider``, a kanban view of sessions
backed by the ``ai_session_board`` renderer (``js_class="ai_session_board"``,
``default_group_by="state"``), window actions for each model, the ``ai.console``
and ``ai.chatbox`` client actions and nested ``lucide:sparkles`` menus,
including Agent Definitions, Skills and Providers entries; provider
list/search views omit ``access_token`` and only the provider form exposes it.
``static/src/js/ai_console.js`` registers the session kanban board, the
``ai.chatbox`` component (skill picker, prompt submission through
``ai_agent_skill_run`` / ``ai_agent_run`` over the JSON-RPC channel, transcript
inspection and session/run navigation) and the ``ai.console`` management console
(model tiles for agents, skills and providers, management sections, declared
skill cards and recent sessions, runs, objectives and dead letters with safe
escaped rendering and navigation to the management views and forms; provider
cards and requests never include ``access_token``). Both assets are bundled
through the manifest ``[assets]`` ``web.assets_backend`` entry and served only
while the addon is installed.
