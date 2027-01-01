"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");
const { createHarness } = require("./dom-harness");

test("sdk.Decimal provides exact HALF_UP arithmetic, comparison and formatting", () => {
  const sdk = loadSdk();
  const D = sdk.Decimal;
  assert.equal(D.number(D.add(0.1, 0.2)), 0.3);
  assert.equal(D.format(D.add(0.1, 0.2), 2), "0.30");
  assert.equal(D.number(D.subtract(1.0, 0.9)), 0.1);
  assert.equal(D.number(D.multiply(1.1, 3.0)), 3.3);
  assert.equal(D.number(D.divide(1.0, 3.0, 2)), 0.33);
  assert.equal(D.format(D.round(1.005, 2), 2), "1.01");
  assert.equal(D.format(D.round(-1.5, 0), 0), "-2");
  assert.equal(D.compare(0.1, 0.1), 0);
  assert.equal(D.equals(D.add(0.1, 0.2), 0.3), true);
  assert.equal(D.equals("abc", 10), false);
  assert.equal(D.format("1e-3", 4), "0.0010");
  assert.equal(D.parse(NaN), null);
  assert.equal(D.divide(1, 0, 2), null);
});

test("Expression and domain evaluation use exact decimal arithmetic", () => {
  const sdk = loadSdk();
  const evaluate = (src) => sdk.Expression.evaluate(sdk.Expression.parse(src), {});
  assert.equal(evaluate("0.1 + 0.2"), 0.3);
  assert.equal(evaluate("0.1 + 0.2 == 0.3"), true);
  assert.equal(evaluate("0.1 + 0.2 >= 0.3"), true);
  assert.equal(evaluate("round(1.005, 2)"), 1.01);
  assert.equal(evaluate("round(-1.5, 0)"), -2);
  assert.equal(evaluate("sum([0.1, 0.2])"), 0.3);
  assert.equal(evaluate("0.3 % 0.1"), 0);
  assert.equal(evaluate("0.3 // 0.1"), 3);
  assert.equal(evaluate("-0.1 + 0.4"), 0.3);
  const amount = evaluate("0.1 + 0.2");
  assert.equal(sdk.Domain.evaluate(["amount", ">", 0.3], { amount: amount }), false);
  assert.equal(sdk.Domain.evaluate(["amount", ">=", 0.3], { amount: amount }), true);
});

test("Float and monetary display formatters use exact HALF_UP quantization", async () => {
  const h = createHarness({ deferApp: true });
  try {
    const formatters = h.sandbox.jodooRuntime.formatterRegistry;
    assert.equal(formatters.find("float")(1.005), "1.01");
    assert.equal(formatters.find("monetary")(-1.5, {}, { symbol: "$" }), "$-1.50");
    assert.equal(formatters.find("percentage")(0.1005), "10.1%");
    assert.equal(formatters.find("float_time")(0.1), "0:06");
    assert.equal(formatters.find("float_time")(1.5), "1:30");
    assert.equal(formatters.find("float_factor")(1.005, {}, { factor: 1 }), "1.01");
    assert.equal(formatters.find("float_factor")(0.1, {}, { factor: 3 }), "0.30");
  } finally {
    await h.finishTimers();
  }
});

test("JWC-ARCH-004 expression grammar restricts calls to allowedFns and supports ObjLookup", () => {
  const sdk = loadSdk();
  const E = sdk.Expression;
  const evaluate = (src, env) => E.evaluate(E.parse(src), env || {});
  for (const name of ["time.strftime", "context_today", "datetime.datetime.now",
      "datetime.datetime.combine", "datetime.date.today", "relativedelta",
      "PyDate", "PyDateTime", "PyTime", "PyRelativeDelta", "PyTimeDelta",
      "SET", "DICT", "STRING"])
    assert.ok(E.ALLOWED_FNS.includes(name), "allowedFns must include " + name);

  assert.equal(evaluate('time.strftime("%Y-%m-%d", context_today())',
    { context_today: "2026-03-10" }), "2026-03-10");
  assert.equal(evaluate('"hello".upper()'), "HELLO");
  assert.equal(evaluate('{"a": 1}.get("a")'), 1);
  assert.equal(evaluate("set([1, 2]).union(set([2, 3]))").length, 3);
  assert.equal(evaluate("record['partner_id']['name']",
    { record: { partner_id: { name: "Acme" } } }), "Acme");
  assert.equal(evaluate("context.uid + 1", { context: { uid: 6 } }), 7);
  assert.equal(evaluate("(context_today() + relativedelta(days=1)).strftime('%Y-%m-%d')",
    { context_today: "2026-03-10" }), "2026-03-11");
  assert.throws(() => evaluate('eval("1+1")'), /Invalid Function Call/);
  assert.throws(() => evaluate("context.fetch('x')", { context: { fetch: () => 1 } }),
    /Invalid Function Call/);
  assert.throws(() => evaluate("record.constructor()", { record: {} }),
    /Invalid Function Call/);
});
