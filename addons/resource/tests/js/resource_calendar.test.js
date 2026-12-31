"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

test("resource calendar panel is a first-class QWeb component with weekly attendance grid", () => {
  const root = path.join(__dirname, "../..");
  const source = fs.readFileSync(path.join(root, "static/src/js/resource_calendar.js"), "utf8");
  const registered = {};
  const widgets = {};
  class Component {
    constructor(props, env) { this.props = props; this.env = env; this.children = []; }
    add(child, slot) { this.children.push({ child, slot }); }
    updateProps(next) { this.props = next; }
  }
  class FieldComponent extends Component {}
  const sandbox = {
    window: {
      jodooRuntime: {
        Component, FieldComponent,
        widgetRegistry: { add: (name, cls) => { widgets[name] = cls; } }
      },
      jodooComponents: { register: (name, cls) => { registered[name] = cls; } }
    }
  };
  vm.runInNewContext(source, sandbox);
  const runtime = sandbox.window.jodooRuntime;
  assert.equal(registered["resource.calendar.panel"], runtime.ResourceCalendarPanel);
  assert.equal(widgets.resource_calendar, runtime.FieldResourceCalendar);
  const panel = new runtime.ResourceCalendarPanel({
    tz: "Asia/Tokyo", hoursPerDay: 8, hoursPerWeek: 40,
    attendance: [{ dayofweek: "0", hour_from: 9, hour_to: 17 }]
  });
  assert.equal(runtime.ResourceCalendarPanel.template, "resource.CalendarPanel");
  assert.equal(panel.days.length, 7);
  assert.equal(panel.days[0].hours, "9-17");
  assert.equal(panel.days[1].hours, "8h");
  assert.equal(panel.days[5].hours, "Off");
  const field = new runtime.FieldResourceCalendar({
    record: { get: (k) => ({ tz: "UTC", hours_per_week: 40, hours_per_day: 8 }[k]) }
  });
  assert.equal(field.children.length, 1);
  assert.equal(field.children[0].slot, "calendar");
  assert.equal(field.children[0].child.tz, "UTC");
});
