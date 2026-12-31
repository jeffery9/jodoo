(function () {
  "use strict";

  const runtime = window.jodooRuntime;
  if (!runtime || !runtime.Component || !runtime.FieldComponent) return;

  const DAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

  /** First-class QWeb component showing a calendar's weekly attendance grid. */
  class ResourceCalendarPanel extends runtime.Component {
    static get template() { return "resource.CalendarPanel"; }

    get tz() { return (this.props && this.props.tz) || "UTC"; }
    get title() { return (this.props && this.props.title) || "Weekly Working Hours"; }
    get days() {
      const perDay = Number((this.props && this.props.hoursPerDay) || 8);
      const hours = Number((this.props && this.props.hoursPerWeek) || 40);
      const rows = (this.props && this.props.attendance) || [];
      return DAYS.map((label, index) => {
        const dayRows = rows.filter((a) => String(a.dayofweek) === String(index));
        return {
          key: String(index),
          label: label,
          hours: dayRows.length
            ? dayRows.map((a) => a.hour_from + "-" + a.hour_to).join(", ")
            : (index < 5 && hours > 0 ? perDay + "h" : "Off")
        };
      });
    }
  }

  /** Field component mounting ResourceCalendarPanel through the composition slot. */
  class FieldResourceCalendar extends runtime.FieldComponent {
    static get template() { return "resource.FieldResourceCalendar"; }

    constructor(props, env) {
      super(props, env);
      this.panel = new ResourceCalendarPanel(this.panelProps(), env);
      this.add(this.panel, "calendar");
    }

    panelProps() {
      const rec = (this.props && this.props.record) || null;
      const get = rec && typeof rec.get === "function" ? (k) => rec.get(k) : () => null;
      return {
        tz: get("tz") || "UTC",
        hoursPerDay: get("hours_per_day"),
        hoursPerWeek: get("hours_per_week"),
        attendance: get("attendance_ids") || []
      };
    }

    updateProps(next) {
      const result = super.updateProps(next);
      if (this.panel) this.panel.updateProps(this.panelProps());
      return result;
    }
  }

  runtime.ResourceCalendarPanel = ResourceCalendarPanel;
  runtime.FieldResourceCalendar = FieldResourceCalendar;
  if (window.jodooComponents && typeof window.jodooComponents.register === "function")
    window.jodooComponents.register("resource.calendar.panel", ResourceCalendarPanel);
  runtime.widgetRegistry.add("resource_calendar", FieldResourceCalendar,
    { supportedTypes: ["float", "integer"] });
})();
