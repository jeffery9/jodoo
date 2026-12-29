(function () {
  "use strict";
  var METHODS = ["describe", "call_kw", "complete", "revoke"];
  var bootEl = document.getElementById("jodoo-handoff-boot");
  if (!bootEl) return;
  var boot = null;
  try { boot = JSON.parse(bootEl.textContent || "{}"); } catch (e) { boot = null; }
  bootEl.remove();
  var statusEl = document.getElementById("jodoo-handoff-status");
  var frame = document.getElementById("jodoo-handoff-frame");
  if (!boot || !frame) return;
  var sessionToken = boot.session_token || "";
  var csrfToken = boot.csrf_token || "";
  var path = (boot && boot.base_path) || window.location.pathname.replace(/\/+$/, "");
  var terminal = false;
  var port = null;

  function setStatus(text) {
    if (statusEl) statusEl.textContent = text;
  }

  function clearSecrets() {
    sessionToken = "";
    csrfToken = "";
    boot = null;
  }

  function problem(status, detail) {
    return {
      type: "urn:jodoo:problem:handoff/client",
      title: "Request failed",
      status: status,
      detail: detail,
      instance: path.replace(/[^/]+$/, "<redacted>")
    };
  }

  function readError(response) {
    return response.json().then(function (body) {
      return body || problem(response.status, "request failed");
    }, function () {
      return problem(response.status, "request failed");
    });
  }

  function bridge(method, params) {
    var headers = { "X-Jodoo-Page-Session": sessionToken };
    if (method === "describe") {
      return fetch(path + "/describe", {
        method: "GET",
        credentials: "same-origin",
        headers: headers
      }).then(function (response) {
        if (!response.ok) {
          return readError(response).then(function (err) { throw err; });
        }
        return response.json();
      });
    }
    headers["Content-Type"] = "application/json";
    headers["X-Jodoo-CSRF"] = csrfToken;
    var target = path + "/" + method;
    return fetch(target, {
      method: "POST",
      credentials: "same-origin",
      headers: headers,
      body: JSON.stringify(params || {})
    }).then(function (response) {
      if (!response.ok) {
        return readError(response).then(function (err) { throw err; });
      }
      return response.json();
    });
  }

  function removeFrame() {
    if (frame && frame.parentNode) frame.parentNode.removeChild(frame);
  }

  function showTerminal(message) {
    terminal = true;
    clearSecrets();
    removeFrame();
    setStatus(message);
  }

  function showReceipt() {
    terminal = true;
    var token = sessionToken;
    clearSecrets();
    removeFrame();
    if (!token) {
      setStatus("This handoff page is complete.");
      return;
    }
    fetch(path + "/receipt", {
      method: "GET",
      credentials: "same-origin",
      headers: { "X-Jodoo-Page-Session": token }
    }).then(function (response) {
      return response.ok ? response.json() : null;
    }).then(function (receipt) {
      if (receipt) setStatus("Completed: " + JSON.stringify(receipt.result || {}));
      else setStatus("This handoff page is complete.");
    }).catch(function () {
      setStatus("This handoff page is complete.");
    });
  }

  function respond(id, ok, value) {
    if (!port) return;
    var message = ok
      ? { id: id, ok: true, result: value }
      : { id: id, ok: false, error: value };
    port.postMessage(message);
  }

  function handleMessage(event) {
    var data = event && event.data;
    if (!data || typeof data !== "object") return;
    var id = data.id;
    var method = data.method;
    if (METHODS.indexOf(method) < 0) {
      respond(id, false, problem(400, "bridge method is not permitted"));
      return;
    }
    if (terminal) {
      respond(id, false, problem(404, "handoff page is not available"));
      return;
    }
    bridge(method, data.params).then(function (result) {
      respond(id, true, result);
      if (method === "complete") showReceipt();
      else if (method === "revoke") showTerminal("This handoff page was revoked.");
    }).catch(function (error) {
      var err = error && typeof error === "object" ? error : problem(500, "request failed");
      respond(id, false, err);
      if (err.status === 404) showTerminal("This handoff page is no longer available.");
    });
  }

  function startBridge() {
    if (port) return;
    var channel = new MessageChannel();
    port = channel.port1;
    port.onmessage = handleMessage;
    if (frame.contentWindow) {
      frame.contentWindow.postMessage(
        { type: "jodoo.handoff.init", protocol: "jodoo.handoff.v1" },
        "*",
        [channel.port2]
      );
    }
  }

  window.addEventListener("message", function (event) {
    if (!frame || event.source !== frame.contentWindow) return;
    if (event.data && event.data.type === "jodoo.handoff.ready") startBridge();
  });
  frame.addEventListener("load", startBridge);
  frame.src = path + "/document";
})();
