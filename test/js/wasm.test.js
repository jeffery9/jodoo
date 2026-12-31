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

test("WasmDomain never truncates floats or out-of-range integers into wrong results", () => {
  const sdk = loadSdk();
  const kernel = new sdk.WasmDomain();
  kernel.attach(new WebAssembly.Instance(new WebAssembly.Module(WASM_BYTES)).exports);
  for (const value of [1.5, 1.1, 2147483648, -2147483649, NaN, Infinity]) {
    assert.equal(kernel.evaluate(["amount", ">", 1], { amount: value }), null,
      "non-i32 value must fall back to JS: " + value);
    assert.equal(sdk.Domain.evaluate(["amount", ">", 1], { amount: value }), value > 1);
  }
  assert.equal(kernel.evaluate(["amount", ">", 1], { amount: 2147483647 }), true,
    "maximum i32 stays in the kernel");
  assert.equal(kernel.evaluate(["amount", ">=", -2147483648],
    { amount: -2147483648 }), true, "minimum i32 stays in the kernel");
  assert.equal(kernel.evaluate(["active", "=", true], { active: false }), false);
});

test("WasmDomain falls back to JavaScript when the exported kernel traps", () => {
  const sdk = loadSdk();
  const kernel = new sdk.WasmDomain();
  kernel.attach({
    prefix_eval: () => { throw new WebAssembly.RuntimeError("out of bounds memory access"); },
    eval_leaf: () => 0,
    combine: () => 0,
    memory: new WebAssembly.Memory({ initial: 1 })
  });
  assert.equal(kernel.evaluate(["name", "=", 5], { name: 5 }), null);
  assert.equal(sdk.Domain.evaluate(["name", "=", 5], { name: 5 }), true);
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
