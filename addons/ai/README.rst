AI Addon
========

Production AI addon for jodoo extending the built-in agent runtime through the
generation-scoped AI SPI.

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
   └── tests/
       ├── features/agent_skills.feature   Addon-owned Gherkin specifications
       └── java/jodoo/addons/ai/AgentSkillBddTest.java

Contributions
-------------

The addon is opt-in (``auto_install = false``). Installing it publishes the
read-only ``partner_count`` tool, the deterministic ``scripted`` model provider
and the ``partner_review`` and ``partner_summary`` agent skills with the active
``Registry`` generation; uninstalling withdraws them while earlier pinned
generations remain immutable. Every tool executes on the caller's ``Env`` and no
provider call or tool execution bypasses ACL, transactions, neutralization or
the bounded agent loop.
