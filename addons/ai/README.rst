AI Addon
========

Production AI addon for jodoo extending the built-in agent runtime through the
generation-scoped AI SPI, with a chatbox client action and an AI management
console.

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
   ├── views/ai_views.xml                  Primary views, actions and menus
   ├── static/src/
   │   ├── js/ai_console.js                Chatbox, console and kanban board
   │   └── css/ai_console.css              Dedicated offline styles
   └── tests/
       ├── features/agent_skills.feature   Addon-owned Gherkin specifications
       ├── features/ai_console.feature
       ├── java/jodoo/addons/ai/AgentSkillBddTest.java
       ├── java/jodoo/addons/ai/AiConsoleBddTest.java
       └── js/ai_console.test.js           Executable component tests

Contributions
-------------

The addon depends on ``base`` and ``web`` and is not auto-installed
(``auto_install = false``). Installing it publishes the read-only
``partner_count`` tool, the deterministic ``scripted`` model provider, internal
agent roles and the ``partner_review`` and ``partner_summary`` agent skills with
the active ``Registry`` generation; uninstalling withdraws them (including its
XML views, actions, menus and assets) while earlier pinned generations remain
immutable. Every tool executes on the caller's ``Env`` and no provider call or
tool execution bypasses ACL, transactions, neutralization or the bounded agent
loop.

User interface
--------------

``views/ai_views.xml`` declares primary list/form/search views for
``ai.agent.session``, ``ai.agent.run``, ``ai.agent.message``,
``ai.agent.objective``, ``ai.agent.dead_letter`` and ``ai.agent.reasoning``,
a kanban view of sessions backed by the ``ai_session_board`` renderer
(``js_class="ai_session_board"``, ``default_group_by="state"``), window actions
for each model, the ``ai.console`` and ``ai.chatbox`` client actions and nested
``lucide:sparkles`` menus. ``static/src/js/ai_console.js`` registers the
session kanban board, the ``ai.chatbox`` component (skill picker, prompt
submission through ``ai_agent_skill_run`` / ``ai_agent_run`` over the JSON-RPC
channel, transcript inspection and session/run navigation) and the
``ai.console`` management console (model tiles, declared skill cards and recent
sessions, runs, objectives and dead letters with safe escaped rendering). Both
assets are bundled through the manifest ``[assets]`` ``web.assets_backend``
entry and served only while the addon is installed.
