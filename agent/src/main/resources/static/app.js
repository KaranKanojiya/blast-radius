// Blast Radius GameDay console. No framework, no external scripts.
// Every piece of text from the server is inserted with textContent, never innerHTML.
"use strict";

const $ = (id) => document.getElementById(id);
const PRESETS = {
  gameday: [
    "What happens to checkout when payments gets slow?",
    "What happens to checkout when the database gets slow?",
    "Would we notice a bad pricing-v2 deploy?",
    "Does checkout survive a payments outage?",
  ],
  investigate: [
    "Customers report that checkout is failing. What is going on?",
    "The on-call channel is full of checkout errors. Is it real?",
  ],
};
const HELP = {
  gameday: "The agent plans one fault, asks you to approve it, injects it, diagnoses the impact and proposes a fix.",
  investigate: "No fault is injected. The agent diagnoses whatever is happening right now and proposes a fix if one would help.",
};
const KIND_LABEL = { step: "step", tool: "tool", result: "result", approval: "approval", decision: "decision", warning: "warning", done: "done" };

let mode = "gameday";
const PARAMS = new URLSearchParams(location.search);
const SNAPSHOT = PARAMS.has("snapshot");
const history = { error: [], p95: [] };

function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined && text !== null) e.textContent = text;
  return e;
}

function renderPresets() {
  const box = $("presets");
  box.replaceChildren();
  for (const p of PRESETS[mode]) {
    const b = el("button", null, p);
    b.type = "button";
    b.onclick = () => { $("goal").value = p; };
    box.append(b);
  }
  $("mode-help").textContent = HELP[mode];
  $("clean-wrap").hidden = mode !== "gameday"; // investigating must not reset the system it investigates
}

document.querySelectorAll('input[name="mode"]').forEach((r) =>
  r.addEventListener("change", (e) => { mode = e.target.value; $("goal").value = PRESETS[mode][0]; renderPresets(); }));

async function post(url, body) {
  const res = await fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body || {}) });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error || res.statusText);
  return data;
}

$("start").onclick = async () => {
  try {
    await post("/api/gameday", { mode, goal: $("goal").value, cleanStart: mode === "gameday" && $("clean").checked, useRunbooks: $("runbooks").checked });
  } catch (e) { alert(e.message); }
};
$("stop").onclick = async () => { await post("/api/stop"); };
$("reset").onclick = async () => {
  try { await post("/api/reset"); history.error = []; history.p95 = []; } catch (e) { alert(e.message); }
};

// ── timeline ───────────────────────────────────────────────────────────────
function addEvent(ev) {
  const list = $("timeline");
  list.querySelector(".empty")?.remove();
  const li = el("li", "ev " + ev.kind);
  li.dataset.seq = ev.seq;
  const head = el("header");
  head.append(el("span", "kind", KIND_LABEL[ev.kind] || ev.kind), el("span", "title", ev.title),
    el("span", "time", new Date(ev.at).toLocaleTimeString()));
  li.append(head);

  const d = ev.data || {};
  if (ev.kind === "step" && d.category) {
    li.append(el("div", "text", "Root cause: " + d.rootCause));
    li.append(el("div", "text", "Customer impact: " + d.customerImpact));
    if (d.evidence?.length) {
      const ul = el("ul");
      d.evidence.forEach((x) => ul.append(el("li", null, x)));
      li.append(ul);
    }
    li.append(el("span", "verdict", "confidence: " + d.confidence + " · fixes proposed: " + (d.fix?.length || 0)));
    if (d.citations?.length) li.append(el("div", "text", "Cited: " + d.citations.join(", ")));
  } else if (ev.text) {
    li.append(el("div", "text", ev.text));
  }

  if (ev.kind === "approval") {
    const id = d.approvalId;
    const actions = el("div", "actions");
    const yes = el("button", "approve", "Approve");
    const no = el("button", "decline", "Decline");
    const decide = async (approved) => {
      yes.disabled = no.disabled = true;
      try { await post("/api/approvals/" + encodeURIComponent(id), { approved }); } catch (e) { alert(e.message); }
    };
    yes.onclick = () => decide(true);
    no.onclick = () => decide(false);
    actions.append(yes, no);
    actions.id = "actions-" + id;
    li.append(actions);
  }
  if (ev.kind === "decision") {
    document.querySelectorAll("#actions-" + CSS.escape(d.approvalId) + " button").forEach((b) => { b.disabled = true; });
  }
  if (ev.kind === "done" && d.usage) {
    const u = d.usage;
    li.append(el("span", "usage", `${u.calls} model calls · ${u.totalTokens.toLocaleString()} tokens · ${u.modelSeconds} s of model time`));
    li.append(el("br"));
  }
  if (ev.kind === "done" && d.report) {
    const a = el("a", null, "Open report: " + d.report);
    a.onclick = () => openReport(d.report);
    li.append(a);
    loadReports();
  }
  list.append(li);
  if (!SNAPSHOT) li.scrollIntoView({ block: "end", behavior: "smooth" });
}

function connect() {
  const src = new EventSource("/api/events");
  src.addEventListener("event", (m) => addEvent(JSON.parse(m.data)));
  src.addEventListener("reset", () => {
    $("timeline").replaceChildren(el("li", "empty", "Timeline cleared. Start a new GameDay."));
  });
  src.onerror = () => { src.close(); setTimeout(connect, 2000); };
}

// ── live metrics ───────────────────────────────────────────────────────────
function spark(svg, values) {
  if (!values.length) return;
  const max = Math.max(...values, 1e-9);
  const pts = values.map((v, i) => `${(i / Math.max(values.length - 1, 1)) * 100},${24 - (v / max) * 22 - 1}`).join(" ");
  const line = document.createElementNS("http://www.w3.org/2000/svg", "polyline");
  line.setAttribute("points", pts);
  svg.replaceChildren(line);
}

function setValue(id, text, level) {
  const e = $(id);
  e.textContent = text;
  e.className = "value " + (level || "");
}

async function poll() {
  try {
    const res = await fetch("/api/live");
    const live = await res.json();
    const err = live.error_rate ?? 0, p95 = live.p95_latency_ms ?? 0;
    setValue("m-error", (err * 100).toFixed(1) + "%", err > 0.05 ? "bad" : err > 0.02 ? "warn" : "ok");
    setValue("m-p95", p95 + " ms", p95 > 1000 ? "bad" : p95 > 500 ? "warn" : "ok");
    setValue("m-rps", (live.throughput_rps ?? 0).toFixed(1) + " /s");
    setValue("m-threads", (live.checkout_busy_threads ?? 0) + " / 40", live.checkout_busy_threads >= 40 ? "bad" : "");
    history.error = [...history.error, err].slice(-60);
    history.p95 = [...history.p95, p95].slice(-60);
    spark($("s-error"), history.error);
    spark($("s-p95"), history.p95);

    const run = $("run-pill");
    run.textContent = live.running ? "Running" : "Idle";
    run.className = "pill " + (live.running ? "running" : "idle");
    $("start").disabled = !!live.running;
    const f = live.active_fault;
    const fp = $("fault-pill");
    if (f && f !== "none") {
      fp.textContent = `${f.id}: ${f.type} on ${f.target}`;
      fp.className = "pill fault";
    } else {
      fp.textContent = "No active fault";
      fp.className = "pill quiet";
    }
    const cfg = $("config");
    cfg.replaceChildren();
    for (const [k, v] of Object.entries(live.config || {})) {
      if (k.startsWith("noise.")) continue;
      cfg.append(el("dt", null, k), el("dd", null, v));
    }
  } catch (e) {
    setValue("m-error", "offline", "bad");
  }
}

// ── reports ────────────────────────────────────────────────────────────────
async function loadReports() {
  const names = await (await fetch("/api/reports")).json();
  const ul = $("reports");
  ul.replaceChildren();
  if (!names.length) { ul.append(el("li", "help", "No reports yet.")); return; }
  for (const n of names.slice(0, 8)) {
    const li = el("li");
    const a = el("a", null, n);
    a.onclick = () => openReport(n);
    li.append(a);
    ul.append(li);
  }
}

async function openReport(name) {
  const text = await (await fetch("/api/reports/" + encodeURIComponent(name))).text();
  $("report-title").textContent = name;
  $("report-body").textContent = text;
  $("report-dialog").showModal();
}
$("report-close").onclick = () => $("report-dialog").close();

renderPresets();
if (SNAPSHOT) {
  // Static render (no live stream), e.g. for headless screenshots. ?focus=<title prefix> starts the timeline at that step.
  fetch("/api/timeline").then((r) => r.json()).then((events) => {
    events.forEach(addEvent);
    const focus = PARAMS.get("focus");
    const items = [...document.querySelectorAll("#timeline .ev")];
    const at = focus ? items.findIndex((e) => e.querySelector(".title")?.textContent.startsWith(focus)) : -1;
    items.slice(0, Math.max(at, 0)).forEach((e) => e.remove());
  });
} else {
  connect();
  setInterval(poll, 3000);
}
poll();
loadReports();
