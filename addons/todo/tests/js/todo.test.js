"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

test("todo addon declares and ships its own JavaScript test and js_class board", () => {
  const root = path.join(__dirname, "../..");
  const manifest = fs.readFileSync(path.join(root, "manifest.toml"), "utf8");
  assert.ok(manifest.includes("[tests]") && manifest.includes("tests/js/todo.test.js"));
  const board = fs.readFileSync(path.join(root, "static/src/js/todo_board.js"), "utf8");
  assert.ok(board.includes('sdk.registry.category("views").add("todo_board"'));
});
