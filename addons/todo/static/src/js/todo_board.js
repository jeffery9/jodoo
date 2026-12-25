(function () {
  "use strict";

  const COLUMNS = [
    { key: "todo", label: "To Do", next: "in_progress", action: "Start" },
    { key: "in_progress", label: "In Progress", next: "done", action: "Complete" },
    { key: "done", label: "Done", next: "todo", action: "Reopen" }
  ];
  const PRIORITIES = [
    { key: "low", label: "Low" },
    { key: "normal", label: "Normal" },
    { key: "high", label: "High" }
  ];
  const STATES = [
    ...COLUMNS.map((c) => ({ key: c.key, label: c.label })),
    { key: "cancelled", label: "Cancelled" }
  ];
  function labelFor(list, key) {
    const found = list.find((x) => x.key === key);
    return found ? found.label : (key || "");
  }
  const FIELDS = ["name", "description", "state", "priority", "due_date",
    "is_starred", "active", "sequence", "project_id"];

  function mount(container, action, jodoo) {
    const esc = jodoo.escapeHtml;
    const view = { tasks: [], projects: [], text: "", priority: "", project: "", showCancelled: false };
    let modal = null;

    function projectLabel(id) {
      const p = view.projects.find((x) => String(x.id) === String(id));
      return p ? p.name : "";
    }
    function visibleTasks() {
      const text = view.text.trim().toLowerCase();
      return view.tasks.filter((t) => {
        if (!view.showCancelled && t.state === "cancelled") return false;
        if (view.priority && t.priority !== view.priority) return false;
        if (view.project && String(t.project_id || "") !== String(view.project)) return false;
        if (text && !String(t.name || "").toLowerCase().includes(text)) return false;
        return true;
      });
    }
    function headerHtml(rows) {
      const projectOptions = view.projects.map((p) =>
        '<option value="' + esc(p.id) + '"' + (String(view.project) === String(p.id) ? " selected" : "")
        + ">" + esc(p.name) + "</option>").join("");
      const priorityOptions = PRIORITIES.map((p) =>
        '<option value="' + p.key + '"' + (view.priority === p.key ? " selected" : "") + ">" + p.label + "</option>").join("");
      return '<div class="todo-toolbar">'
        + '<input class="todo-search" type="search" placeholder="Search tasks..." value="' + esc(view.text) + '">'
        + '<select class="todo-priority"><option value="">All priorities</option>' + priorityOptions + "</select>"
        + '<select class="todo-project"><option value="">All projects</option>' + projectOptions + "</select>"
        + '<label class="todo-cancelled"><input type="checkbox" class="todo-show-cancelled"'
        + (view.showCancelled ? " checked" : "") + "> Show cancelled</label>"
        + '<button type="button" class="todo-new primary">New Task</button>'
        + '<span class="todo-count">' + rows.length + " task(s)</span></div>";
    }
    function cardHtml(t, col) {
      const star = t.is_starred ? "★" : "☆";
      const tag = projectLabel(t.project_id);
      return '<div class="todo-card priority-' + esc(t.priority || "normal") + '" data-id="' + esc(t.id) + '">'
        + '<div class="todo-card-top">'
        + '<button type="button" class="todo-star" data-star="' + esc(t.id) + '" title="Toggle star">' + star + "</button>"
        + '<span class="todo-title">' + esc(t.name) + "</span>"
        + '<button type="button" class="todo-delete" data-delete="' + esc(t.id) + '" title="Delete">×</button>'
        + "</div>"
        + '<div class="todo-card-meta">'
        + '<span class="todo-badge priority-' + esc(t.priority || "normal") + '">'
        + esc(labelFor(PRIORITIES, t.priority || "normal")) + "</span>"
        + (t.state === "cancelled" ? '<span class="todo-badge">Cancelled</span>' : "")
        + (tag ? '<span class="todo-badge project">' + esc(tag) + "</span>" : "")
        + (t.due_date ? '<span class="todo-due">' + esc(t.due_date) + "</span>" : "")
        + "</div>"
        + '<div class="todo-card-actions">'
        + '<button type="button" data-move="' + esc(t.id) + '" data-state="' + col.next + '">' + col.action + "</button>"
        + '<button type="button" data-edit="' + esc(t.id) + '">Edit</button>'
        + "</div></div>";
    }
    function columnsHtml(rows) {
      return '<div class="todo-columns">' + COLUMNS.map((col) => {
        const inCol = rows.filter((t) => (t.state || "todo") === col.key);
        const cards = inCol.map((t) => cardHtml(t, col)).join("");
        return '<section class="todo-column" data-state="' + col.key + '">'
          + '<header class="todo-column-head"><h4>' + col.label + "</h4>"
          + '<span class="todo-column-count">' + inCol.length + "</span>"
          + '<button type="button" class="todo-add" data-new="' + col.key + '">+</button></header>'
          + '<div class="todo-card-list">' + (cards || '<p class="todo-empty">No tasks</p>') + "</div>"
          + "</section>";
      }).join("") + "</div>";
    }
    function render() {
      const rows = visibleTasks();
      container.innerHTML = '<div class="todo-board">' + headerHtml(rows) + columnsHtml(rows)
        + '<div class="todo-modal" hidden></div></div>';
      modal = container.querySelector(".todo-modal");
      bind(rows);
    }
    function bind(rows) {
      const board = container.querySelector(".todo-board");
      board.querySelector(".todo-search").addEventListener("input", (e) => {
        view.text = e.target.value; render();
      });
      board.querySelector(".todo-priority").addEventListener("change", (e) => {
        view.priority = e.target.value; render();
      });
      board.querySelector(".todo-project").addEventListener("change", (e) => {
        view.project = e.target.value; render();
      });
      board.querySelector(".todo-show-cancelled").addEventListener("change", (e) => {
        view.showCancelled = e.target.checked; render();
      });
      board.querySelector(".todo-new").addEventListener("click", () => openForm(null, "todo"));
      board.querySelectorAll("[data-new]").forEach((el) =>
        el.addEventListener("click", () => openForm(null, el.dataset.new)));
      board.querySelectorAll("[data-star]").forEach((el) =>
        el.addEventListener("click", () =>
          jodoo.controller("POST", "/todo/task/" + encodeURIComponent(el.dataset.star) + "/star")
            .then(() => { jodoo.notify("Star updated", "ok"); return load(); })
            .catch((e) => jodoo.notify(e.message || e, "error"))));
      board.querySelectorAll("[data-delete]").forEach((el) =>
        el.addEventListener("click", () => {
          const id = Number(el.dataset.delete);
          jodoo.dataset.callKw("todo.task", "unlink", [[id]], {})
            .then(() => { jodoo.notify("Task deleted", "ok"); return load(); })
            .catch((e) => jodoo.notify(e.message || e, "error"));
        }));
      board.querySelectorAll("[data-move]").forEach((el) =>
        el.addEventListener("click", () => {
          const action = el.dataset.state === "done" ? "done"
                  : el.dataset.state === "in_progress" ? "start" : "reset";
          jodoo.controller("POST", "/todo/task/" + encodeURIComponent(el.dataset.move) + "/" + action)
            .then(() => { jodoo.notify("Task updated", "ok"); return load(); })
            .catch((e) => jodoo.notify(e.message || e, "error"));
        }));
      board.querySelectorAll("[data-edit]").forEach((el) =>
        el.addEventListener("click", () => {
          const t = rows.find((x) => String(x.id) === el.dataset.edit);
          if (t) openForm(t.id, t.state);
        }));
    }
    function save(id, vals) {
      const method = id ? "write" : "create";
      const args = id ? [[id], vals] : [vals];
      jodoo.dataset.callKw("todo.task", method, args, {})
        .then(() => { jodoo.notify(id ? "Task updated" : "Task created", "ok"); return load(); })
        .catch((e) => jodoo.notify(e.message || e, "error"));
    }
    function openForm(id, defaultState) {
      const t = id ? view.tasks.find((x) => String(x.id) === String(id)) : null;
      const val = (k, dflt) => esc(t && t[k] != null ? t[k] : (dflt === undefined ? "" : dflt));
      const options = (list, current) => list.map((v) =>
        '<option value="' + v.key + '"' + (String(current) === v.key ? " selected" : "")
        + ">" + v.label + "</option>").join("");
      const projectOptions = '<option value="">None</option>' + view.projects.map((p) =>
        '<option value="' + esc(p.id) + '"' + (t && String(t.project_id) === String(p.id) ? " selected" : "")
        + ">" + esc(p.name) + "</option>").join("");
      const stateOptions = options(STATES, t ? t.state : defaultState);
      const priorityOptions = options(PRIORITIES, t ? t.priority : "normal");
      modal.innerHTML = '<div class="panel"><h3>' + (t ? "Edit Task" : "New Task") + "</h3>"
        + '<div class="todo-field"><label>Name</label><input name="name" value="' + val("name") + '" required></div>'
        + '<div class="todo-field"><label>Description</label><textarea name="description">' + val("description") + "</textarea></div>"
        + '<div class="todo-field"><label>Status</label><select name="state">' + stateOptions + "</select></div>"
        + '<div class="todo-field"><label>Priority</label><select name="priority">' + priorityOptions + "</select></div>"
        + '<div class="todo-field"><label>Due Date</label><input name="due_date" type="date" value="' + val("due_date") + '"></div>'
        + '<div class="todo-field"><label>Project</label><select name="project_id">' + projectOptions + "</select></div>"
        + '<div class="todo-field"><label><input name="is_starred" type="checkbox"'
        + (t && t.is_starred ? " checked" : "") + "> Starred</label></div>"
        + '<div class="todo-form-actions"><button type="button" class="todo-cancel">Cancel</button>'
        + '<button type="button" class="todo-save primary">Save</button></div></div>';
      modal.hidden = false;
      modal.querySelector(".todo-cancel").addEventListener("click", () => { modal.hidden = true; });
      modal.querySelector(".todo-save").addEventListener("click", () => {
        const vals = {};
        modal.querySelectorAll("[name]").forEach((el) => {
          if (el.name === "is_starred") vals[el.name] = el.checked;
          else if (el.name === "project_id") vals[el.name] = el.value ? Number(el.value) : null;
          else if (el.name === "due_date") vals[el.name] = el.value || null;
          else vals[el.name] = el.value;
        });
        if (!vals.name) return jodoo.notify("Task name is required", "warn");
        modal.hidden = true;
        save(t ? t.id : null, vals);
      });
    }
    function load() {
      return Promise.all([
        jodoo.dataset.searchRead("todo.task", [["active", "=", true]], FIELDS, "sequence,id", 200, 0),
        jodoo.dataset.searchRead("todo.project", [["active", "=", true]], ["name", "color"], "id", 200, 0)
      ]).then(([tasks, projects]) => {
        view.tasks = tasks.records || [];
        view.projects = projects.records || [];
        render();
      }).catch((e) => jodoo.notify(e.message || e, "error"));
    }
    load();
    return { reload: load };
  }

  window.jodooComponents.register("todo.board", { mount: mount });
})();
