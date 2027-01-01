"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

test("project addon declares and ships its own JavaScript test and js_class board", () => {
  const root = path.join(__dirname, "../..");
  const manifest = fs.readFileSync(path.join(root, "manifest.toml"), "utf8");
  assert.ok(manifest.includes("[tests]") && manifest.includes("tests/js/project.test.js"));
  assert.ok(manifest.includes("tests/features/project_management.feature"));
  assert.ok(manifest.includes("tests/features/project_scheduling.feature"));
  const board = fs.readFileSync(path.join(root, "static/src/js/project_board.js"), "utf8");
  assert.ok(board.includes('sdk.registry.category("views").add("project_board"'));
  assert.ok(board.includes("cardDecoration") && board.includes("service_id"));
  const feature = fs.readFileSync(
    path.join(root, "tests/features/project_management.feature"), "utf8");
  assert.ok(feature.includes("service resource"));
  const modelsDir = path.join(root, "models");
  const models = fs.readdirSync(modelsDir)
    .filter((name) => name.endsWith(".java"))
    .map((name) => fs.readFileSync(path.join(modelsDir, name), "utf8"))
    .join("\n");
  for (const name of ["project.service", "project.resource", "project.assignment",
    "calculate_cost", "workload_summary"]) {
    assert.ok(models.includes(name), "missing model capability: " + name);
  }
  const gantt = fs.readFileSync(path.join(root, "static/src/js/project_gantt.js"), "utf8");
  assert.ok(gantt.includes('views").add("project_gantt"'));
  assert.ok(gantt.includes("extends runtime.GanttView") && gantt.includes("project.GanttSummary"));
  const ganttTemplate = fs.readFileSync(path.join(root, "static/src/xml/project_gantt.xml"), "utf8");
  assert.ok(ganttTemplate.includes('t-name="project.GanttSummary"'));
  const runtimeGantt = fs.readFileSync(
    path.join(__dirname, "../../../web/static/runtime/gantt-view.js"), "utf8");
  assert.ok(runtimeGantt.includes('static get template() { return "web.GanttView"; }'));
  assert.ok(runtimeGantt.includes("gantt_data") && !runtimeGantt.includes(' style="'));
  assert.ok(manifest.includes("static/src/js/project_gantt.js"));
  const views = fs.readFileSync(path.join(root, "views/project_views.xml"), "utf8");
  assert.ok(views.includes('js_class="project_gantt"') && views.includes(">gantt<"));
  assert.ok(views.includes("action_project_gantt") && views.includes("menu_project_gantt"));
  assert.ok(views.includes("Project Management") && views.includes("lucide:briefcase"));
});
