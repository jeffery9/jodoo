"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { loadSdk, ROOT } = require("./helpers");

const WASM_BYTES = fs.readFileSync(path.join(ROOT, "addons/web/static/wasm/domain.wasm"));

test("The checked-in kernel is a valid WebAssembly MVP binary with the semantic exports", () => {
  assert.equal(WebAssembly.validate(WASM_BYTES), true);
  const instance = new WebAssembly.Instance(new WebAssembly.Module(WASM_BYTES));
  assert.deepEqual(Object.keys(instance.exports).sort(),
    ["combine", "eval_leaf", "memory", "prefix_eval"]);
  assert.equal(instance.exports.eval_leaf(4, 7, 7), 1);
  assert.equal(instance.exports.eval_leaf(6, 3, 7), 1);
  assert.equal(instance.exports.eval_leaf(99, 1, 1), -1);
  assert.equal(instance.exports.combine(1, 1, 0), 0);
  assert.equal(instance.exports.combine(2, 0, 1), 1);
  assert.equal(instance.exports.combine(3, 1, 0), 0);
});

test("WasmDomain evaluates numeric prefix domains in the kernel and agrees with the JS evaluator", () => {
  const sdk = loadSdk();
  const kernel = new sdk.WasmDomain();
  kernel.attach(new WebAssembly.Instance(new WebAssembly.Module(WASM_BYTES)).exports);
  assert.equal(kernel.available(), true);
  const domain = ["&", "&", ["name", "=", 5], ["state", "=", 4],
    "|", ["amount", ">=", 10], ["active", "=", 1]];
  const fields = { name: { type: "integer" }, state: { type: "integer" },
    amount: { type: "integer" }, active: { type: "boolean" } };
  const falseRecord = { name: 5, state: 3, amount: 7, active: true };
  const trueRecord = { name: 5, state: 4, amount: 12, active: false };
  assert.equal(kernel.evaluate(domain, falseRecord, fields), false);
  assert.equal(kernel.evaluate(domain, trueRecord, fields), true);
  assert.equal(sdk.Domain.evaluate(domain, falseRecord), false);
  assert.equal(sdk.Domain.evaluate(domain, trueRecord), true);
  assert.equal(kernel.evaluate(["!", ["name", "=", 5]], { name: 5 }, fields), false);
  assert.equal(kernel.evaluate(["!", ["name", "=", 5]], { name: 9 }, fields), true);
  assert.equal(kernel.evaluate(["name", "=", 5], { state: 1 }, fields), null);
});

test("WasmDomain falls back to JavaScript for unsupported operators and missing kernels", async () => {
  const sdk = loadSdk();
  const kernel = new sdk.WasmDomain();
  assert.equal(kernel.available(), false);
  assert.equal(kernel.evaluate(["name", "=", 5], { name: 5 }, {}), null);
  kernel.attach(new WebAssembly.Instance(new WebAssembly.Module(WASM_BYTES)).exports);
  assert.equal(kernel.evaluate(["name", "ilike", "%Alp%"], { name: "Alpha" },
    { name: { type: "char" } }), null);
  assert.equal(sdk.Domain.evaluate(["name", "ilike", "%Alp%"], { name: "Alpha" }), true);
  assert.equal(kernel.evalLeaf(4, 5, 5), 1);
  assert.equal(kernel.combine(2, 0, 1), 1);
});
