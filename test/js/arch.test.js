"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

const FORM_XML = `<form>
  <sheet>
    <group string="Identity">
      <field name="name" placeholder="Task name" required="1"/>
      <field name="state" attrs="{'invisible': [('id','=',0)]}"/>
    </group>
    <notebook>
      <page string="Details">
        <group>
          <field name="priority" readonly="1"/>
          <field name="project_id" context="{'default_state':'open'}"/>
        </group>
      </page>
    </notebook>
  </sheet>
  <footer><button type="object" name="action_done" string="Done" class="btn-primary"/></footer>
</form>`;

test("ArchCompiler compiles XML into a semantic IR with modifiers and buttons", () => {
  const sdk = loadSdk();
  const ir = sdk.ArchCompiler.compile(FORM_XML);
  assert.equal(ir.tag, "form");
  assert.deepEqual(sdk.ArchCompiler.fields(ir), ["name", "state", "priority", "project_id"]);
  const buttons = sdk.ArchCompiler.buttons(ir, "form");
  assert.equal(buttons.length, 1);
  assert.equal(buttons[0].name, "action_done");
  assert.equal(buttons[0].cls, "btn-primary");
  assert.equal(sdk.ArchCompiler.compile("<form><unclosed>"), null);
});

test("ArchCompiler compiles object, action and url buttons and rejects unsafe urls", () => {
  const sdk = loadSdk();
  const ir = sdk.ArchCompiler.compile(`<form>
    <button type="object" name="action_done" string="Done"/>
    <button type="action" name="base.action_partner_form" string="Partners"/>
    <button type="url" name="docs" url="https://example.com/docs" string="Docs" target="_blank"/>
    <button type="url" name="local" url="/web/help" string="Help" target="_self"/>
    <button type="url" name="bad" url="javascript:alert(1)" string="Bad"/>
    <button type="url" name="proto" url="//evil.example/x" string="Proto"/>
  </form>`);
  const buttons = sdk.ArchCompiler.buttons(ir, "form");
  assert.equal(buttons.length, 4);
  assert.equal(buttons[0].type, "object");
  assert.equal(buttons[0].name, "action_done");
  assert.equal(buttons[1].type, "action");
  assert.equal(buttons[1].action, "base.action_partner_form");
  assert.equal(buttons[2].type, "url");
  assert.equal(buttons[2].url, "https://example.com/docs");
  assert.equal(buttons[2].target, "_blank");
  assert.equal(buttons[3].url, "/web/help");
  assert.equal(buttons[3].target, "_self");
});

test("ArchCompiler.layout extracts grouped field structure and field metadata from form IR", () => {
  const sdk = loadSdk();
  const ir = sdk.ArchCompiler.compile(FORM_XML);
  const layout = sdk.ArchCompiler.layout(ir, "form");
  assert.equal(layout.groups.length, 2);
  assert.equal(layout.groups[0].label, "Identity");
  assert.deepEqual(layout.groups[0].fields.map((f) => f.name), ["name", "state"]);
  assert.equal(layout.groups[0].fields[0].placeholder, "Task name");
  assert.equal(layout.groups[0].fields[0].required, true);
  assert.deepEqual(layout.groups[0].fields[1].modifiers.invisible, ["id", "=", 0]);
  assert.equal(layout.groups[1].label, "");
  assert.deepEqual(layout.groups[1].fields.map((f) => f.name), ["priority", "project_id"]);
  assert.equal(layout.groups[1].fields[0].readonly, true);
  assert.equal(layout.groups[1].fields[1].context, "{'default_state':'open'}");
  assert.equal(layout.fields.length, 4);
});

test("ArchCompiler consumes server-compiled semantic IR without XML parsing", () => {
  const sdk = loadSdk();
  const ir = {
    tag: "form", attrs: {}, children: [
      { tag: "group", attrs: { string: "Identity" }, children: [
        { tag: "field", attrs: { name: "name", required: "1" } },
        { tag: "field", attrs: { name: "state", invisible: "1" } },
        { type: "text", text: "notes" }
      ] }
    ]
  };
  const compiled = sdk.ArchCompiler.fromIr(ir);
  assert.equal(compiled.tag, "form");
  assert.equal(sdk.ArchCompiler.cached.get(ir), compiled);
  assert.deepEqual(sdk.ArchCompiler.fields(compiled), ["name", "state"]);
  const layout = sdk.ArchCompiler.layout(compiled, "form");
  assert.equal(layout.groups[0].label, "Identity");
  assert.equal(layout.groups[0].fields[0].required, true);
  assert.equal(layout.groups[0].fields[1].modifiers.invisible, true);
  assert.equal(sdk.ArchCompiler.compile("<form><broken>", ir), compiled);
  assert.equal(sdk.ArchCompiler.compile("<form><broken>"), null);
});

test("ArchCompiler.layout returns ordered field columns for list and kanban IR", () => {
  const sdk = loadSdk();
  const ir = sdk.ArchCompiler.compile("<list><field name=\"name\"/><field name=\"state\"/><button type=\"object\" name=\"act\"/></list>");
  const layout = sdk.ArchCompiler.layout(ir, "list");
  assert.deepEqual(layout.fields.map((f) => f.name), ["name", "state"]);
  assert.equal(layout.groups.length, 0);
});

test("ArchCompiler requires an injected parser for XML while semantic IR stays available", () => {
  const sdk = loadSdk();
  const ir = { tag: "form", children: [{ tag: "field", attrs: { name: "name" } }] };
  sdk.ArchCompiler.setParser(null);
  assert.equal(sdk.ArchCompiler.compile("<form><field name=\"name\"/></form>"), null);
  assert.deepEqual(sdk.ArchCompiler.fields(sdk.ArchCompiler.fromIr(ir)), ["name"]);
  sdk.ArchCompiler.setParser((xml) => new global.DOMParser().parseFromString(xml));
  assert.ok(sdk.ArchCompiler.compile("<form><field name=\"name\"/></form>"));
  assert.throws(() => sdk.ArchCompiler.setParser("xml"), /parser must be a function/);
});
