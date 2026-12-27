AI Agent Extensions
===================

Extend the built-in agent runtime with read-only business tools, deterministic
model providers, managed agent, skill and provider definitions, generation-scoped
agent skills, an AI chatbox and an AI management console.

Features
--------

* Read-only partner count tool executed on the caller's environment
* Deterministic scripted model provider for offline testing and demos
* Validated ``ai.agent`` and ``ai.agent.skill`` management records with ACLs,
  create/write validation, duplicate and declaration-collision rejection and
  active-record runtime resolution
* ``ai.provider`` model provider management with validated URLs, models,
  timeouts, encrypted and masked access tokens and runtime resolution for agent
  runs and durable sessions
* Agent skills bundling bounded instructions with explicit tool allowlists and
  optional named providers
* Session and run audit records carrying the skill name and system prompt
* Primary list/form/search views, a session kanban board, window actions and
  menus for agents, skills, providers, AI sessions, runs, messages, objectives,
  dead letters and reasoning records
* AI chatbox client action to pick a skill, submit prompts, inspect session
  transcripts and open session/run records
* AI management console showing model counts, agent, skill and provider
  management sections, available skills and recent agent, skill, provider,
  session, run, objective and dead-letter records
