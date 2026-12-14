"use strict";

const view = document.querySelector("#view");
const breadcrumb = document.querySelector("#breadcrumb");
const dialog = document.querySelector("#payment-dialog");
const paymentForm = document.querySelector("#payment-form");
const scorePreview = document.querySelector("#score-preview-box");
const globalSearch = document.querySelector("#global-search");
const analystSelect = document.querySelector("#analyst-profile");
const healthDot = document.querySelector("#health-dot");
const healthLabel = document.querySelector("#health-label");
const healthMeta = document.querySelector("#health-meta");
const openCountBadge = document.querySelector("#nav-open-count");
const toastRegion = document.querySelector("#toast-region");

const answers = new Map();
const labels = {
  OPEN: "Open",
  NEEDS_MORE_INFORMATION: "Needs more info",
  ESCALATED: "Escalated",
  CLOSED: "Closed",
  VELOCITY: "Rapid payment attempts",
  NEW_DEVICE_BENEFICIARY: "New device & beneficiary",
  LARGE_TRANSFER: "Unusually large transfer",
  REPEAT_PAYMENT: "Possible repeat payment",
  ML_ANOMALY: "ML ensemble anomaly",
  SUFFICIENT: "Sufficient",
  LIMITED: "Limited",
  INSUFFICIENT: "Insufficient",
  CASE_FACT: "Case fact",
  RULE: "Rule",
  RUNBOOK: "Runbook",
  HISTORY: "Historical example",
  NOTE: "Case note",
  ALERT_CREATED: "Alert created",
  QUESTION_ANSWERED: "Copilot answered",
  NOTE_ADDED: "Note added",
  REVIEW_RECORDED: "Review recorded",
  AUTO_APPROVE: "Auto approve",
  MONITOR: "Monitor",
  STEP_UP_CHALLENGE: "Step-up challenge",
  MANUAL_REVIEW: "Manual review",
  CRITICAL_HOLD: "Critical hold",
  ISOLATED: "Isolated",
  MODERATE_LINKAGE: "Moderate linkage",
  RING_SUSPECT: "Ring suspect"
};

const statuses = ["OPEN", "NEEDS_MORE_INFORMATION", "ESCALATED", "CLOSED"];
const rules = ["VELOCITY", "NEW_DEVICE_BENEFICIARY", "LARGE_TRANSFER", "REPEAT_PAYMENT", "ML_ANOMALY"];
const bands = ["CRITICAL_HOLD", "MANUAL_REVIEW", "STEP_UP_CHALLENGE", "MONITOR", "AUTO_APPROVE"];
const filters = { status: "", rule: "", band: "", q: "", sort: "time" };
let navigation = 0;

const money = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR" });
const compactMoney = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR", maximumFractionDigits: 0 });
const calendar = new Intl.DateTimeFormat("en-GB", {
  timeZone: "UTC", day: "2-digit", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit"
});

const escape = value => String(value ?? "").replace(/[&<>"']/g, c => ({
  "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
}[c]));
const name = value => escape(labels[value] ?? value);
const amount = value => money.format(value);
const pct = value => `${(Number(value || 0) * 100).toFixed(1)}%`;
const date = value => calendar.format(new Date(value)) + " UTC";
const badge = value => `<span class="pill ${escape(String(value).toLowerCase())}">${name(value)}</span>`;
const options = (values, selected, placeholder) =>
  (placeholder ? `<option value="">${escape(placeholder)}</option>` : "") +
  values.map(v => `<option value="${escape(v)}" ${v === selected ? "selected" : ""}>${name(v)}</option>`).join("");
const casePath = id => "/api/cases/" + encodeURIComponent(id);
const caseHref = id => "#case/" + encodeURIComponent(id);
const empty = text => `<p class="empty">${escape(text)}</p>`;

function showToast(text, isError = false) {
  const el = document.createElement("div");
  el.className = "toast" + (isError ? " error" : "");
  el.textContent = text;
  toastRegion.appendChild(el);
  setTimeout(() => el.remove(), 4200);
}

function riskColor(score) {
  if (score >= 80) return "#dc2626";
  if (score >= 60) return "#d97706";
  if (score >= 38) return "#4f46e5";
  return "#1d6b4e";
}

function riskGaugeSvg(score, size = 56) {
  const r = 21;
  const circ = 2 * Math.PI * r;
  const clamped = Math.max(0, Math.min(100, Number(score) || 0));
  const offset = circ * (1 - clamped / 100);
  const stroke = riskColor(clamped);
  return `<svg width="${size}" height="${size}" viewBox="0 0 54 54" aria-label="ML risk score ${clamped} out of 100">
    <circle cx="27" cy="27" r="${r}" fill="none" stroke="currentColor" stroke-opacity="0.14" stroke-width="5"/>
    <circle cx="27" cy="27" r="${r}" fill="none" stroke="${stroke}" stroke-width="5"
      stroke-dasharray="${circ.toFixed(1)}" stroke-dashoffset="${offset.toFixed(1)}"
      stroke-linecap="round" transform="rotate(-90 27 27)"/>
    <text x="27" y="31" text-anchor="middle" font-size="13" font-weight="700" fill="currentColor">${clamped}</text>
  </svg>`;
}

function miniRiskBarSvg(score) {
  const clamped = Math.max(0, Math.min(100, Number(score) || 0));
  const fill = riskColor(clamped);
  const w = Math.max(4, Math.round(clamped * 0.68));
  return `<span class="risk-meter"><span class="risk-score-num">${clamped}</span>
    <svg width="70" height="8" viewBox="0 0 70 8" aria-hidden="true">
      <rect x="0" y="1" width="70" height="6" rx="3" fill="currentColor" fill-opacity="0.12"/>
      <rect x="0" y="1" width="${w}" height="6" rx="3" fill="${fill}"/>
    </svg></span>`;
}

function attributionBarSvg(contrib, maxAbs) {
  const norm = maxAbs > 0 ? Math.min(1, Math.abs(contrib) / maxAbs) : 0;
  const barW = Math.max(3, Math.round(norm * 68));
  const isPos = contrib >= 0;
  const x = isPos ? 75 : 75 - barW;
  const fill = isPos ? "#dc2626" : "#1d6b4e";
  return `<svg width="150" height="14" viewBox="0 0 150 14" aria-hidden="true">
    <rect x="0" y="5" width="150" height="4" rx="2" fill="currentColor" fill-opacity="0.08"/>
    <line x1="75" y1="1" x2="75" y2="13" stroke="currentColor" stroke-opacity="0.3" stroke-width="1"/>
    <rect x="${x}" y="3" width="${barW}" height="8" rx="3" fill="${fill}"/>
  </svg>`;
}

function histogramSvg(buckets) {
  const maxVal = Math.max(1, ...buckets.map(b => b.count));
  const colors = ["#1d6b4e", "#0f766e", "#4f46e5", "#d97706", "#dc2626"];
  const w = 480;
  const h = 158;
  const barW = 64;
  const gap = 24;
  const startX = 30;
  const chartBottom = 122;
  const maxH = 88;
  const bars = buckets.map((b, i) => {
    const bh = b.count === 0 ? 3 : Math.max(8, Math.round((b.count / maxVal) * maxH));
    const x = startX + i * (barW + gap);
    const y = chartBottom - bh;
    return `<g>
      <rect x="${x}" y="${y}" width="${barW}" height="${bh}" rx="5" fill="${colors[i % colors.length]}" fill-opacity="0.88"/>
      <text x="${x + barW / 2}" y="${y - 6}" text-anchor="middle" font-size="11" font-weight="700" fill="currentColor">${b.count}</text>
      <text x="${x + barW / 2}" y="140" text-anchor="middle" font-size="10" fill="currentColor" fill-opacity="0.72">${escape(b.label.split(" ")[0])}</text>
      <text x="${x + barW / 2}" y="152" text-anchor="middle" font-size="9" fill="currentColor" fill-opacity="0.55">${escape(b.label.split(" ")[1] || "")}</text>
    </g>`;
  }).join("");
  return `<svg class="svg-chart" viewBox="0 0 ${w} ${h}" role="img" aria-label="ML risk score distribution">${bars}</svg>`;
}

function ruleBreakdownSvg(items) {
  const active = items.filter(r => r.count > 0);
  if (!active.length) return empty("No triggered rule data available yet.");
  const maxCnt = Math.max(1, ...active.map(r => r.count));
  const rowH = 30;
  const h = active.length * rowH + 14;
  const rows = active.map((r, idx) => {
    const y = idx * rowH + 10;
    const bw = Math.max(10, Math.round((r.count / maxCnt) * 210));
    const fill = r.rule === "ML_ANOMALY" ? "#4f46e5" : "#1d6b4e";
    return `<g>
      <text x="4" y="${y + 13}" font-size="11" font-weight="600" fill="currentColor">${escape(r.label)}</text>
      <rect x="195" y="${y + 3}" width="210" height="12" rx="4" fill="currentColor" fill-opacity="0.09"/>
      <rect x="195" y="${y + 3}" width="${bw}" height="12" rx="4" fill="${fill}"/>
      <text x="415" y="${y + 13}" font-size="11" font-weight="700" fill="currentColor">${r.count} (avg ${r.avgRiskScore})</text>
    </g>`;
  }).join("");
  return `<svg class="svg-chart" viewBox="0 0 510 ${h}" role="img" aria-label="Alert count by rule">${rows}</svg>`;
}

function activityComparisonSvg(payment, activity) {
  const ordered = activity.slice(0, 11).reverse().concat([payment]);
  const maxAmt = Math.max(100, ...ordered.map(p => Number(p.amount)));
  const approved = activity.filter(p => p.paymentStatus === "APPROVED");
  const meanAmt = approved.length ? approved.reduce((s, p) => s + Number(p.amount), 0) / approved.length : 0;

  const w = 540, h = 150, padL = 42, padB = 26, chartH = 98;
  const step = (w - padL - 16) / Math.max(1, ordered.length);
  const bw = Math.min(28, Math.max(10, step - 6));

  const bars = ordered.map((p, idx) => {
    const val = Number(p.amount);
    const bh = Math.max(4, Math.round((val / maxAmt) * chartH));
    const x = Math.round(padL + idx * step + (step - bw) / 2);
    const y = 16 + chartH - bh;
    const isFocal = p.id === payment.id;
    const fill = isFocal ? "#dc2626" : (p.paymentStatus === "DECLINED" ? "#d97706" : "#1d6b4e");
    return `<g>
      <rect x="${x}" y="${y}" width="${bw}" height="${bh}" rx="3" fill="${fill}" fill-opacity="${isFocal ? "0.95" : "0.75"}">
        <title>${escape(p.id)}: INR ${val.toFixed(2)} (${p.paymentStatus})</title>
      </rect>
      <text x="${x + bw / 2}" y="${h - 8}" text-anchor="middle" font-size="8.5" fill="currentColor" fill-opacity="${isFocal ? "1" : "0.65"}">${isFocal ? "FLAG" : escape(p.id.slice(-4))}</text>
    </g>`;
  }).join("");

  let meanLine = "";
  if (meanAmt > 0) {
    const my = Math.round(16 + chartH - (meanAmt / maxAmt) * chartH);
    meanLine = `<line x1="${padL}" y1="${my}" x2="${w - 10}" y2="${my}" stroke="#4f46e5" stroke-width="1.4" stroke-dasharray="4 3"/>
      <text x="${w - 12}" y="${Math.max(11, my - 4)}" text-anchor="end" font-size="9.5" font-weight="700" fill="#4f46e5">30d mean ${compactMoney.format(meanAmt)}</text>`;
  }
  return `<svg class="svg-chart" viewBox="0 0 ${w} ${h}" role="img" aria-label="Payment amount history chart">
    <line x1="${padL}" y1="16" x2="${padL}" y2="${16 + chartH}" stroke="currentColor" stroke-opacity="0.2"/>
    <line x1="${padL}" y1="${16 + chartH}" x2="${w - 10}" y2="${16 + chartH}" stroke="currentColor" stroke-opacity="0.2"/>
    <text x="${padL - 4}" y="22" text-anchor="end" font-size="9" fill="currentColor" fill-opacity="0.6">${compactMoney.format(maxAmt)}</text>
    <text x="${padL - 4}" y="${16 + chartH}" text-anchor="end" font-size="9" fill="currentColor" fill-opacity="0.6">₹0</text>
    ${bars}${meanLine}
  </svg>`;
}

function entityGraphSvg(graph) {
  if (!graph || !graph.nodes.length) return empty("No entity connections found.");
  const accs = graph.nodes.filter(n => n.type === "ACCOUNT").slice(0, 10);
  const devs = graph.nodes.filter(n => n.type === "DEVICE").slice(0, 10);
  const bens = graph.nodes.filter(n => n.type === "BENEFICIARY").slice(0, 10);
  const maxRows = Math.max(accs.length, devs.length, bens.length, 1);
  const w = 680;
  const h = Math.max(210, maxRows * 46 + 44);
  const pos = new Map();

  function placeColumn(list, x) {
    const span = h - 54;
    list.forEach((node, idx) => {
      const y = list.length === 1 ? h / 2 : 34 + (idx * span) / (list.length - 1);
      pos.set(node.id, { x, y, node });
    });
  }
  placeColumn(accs, 112);
  placeColumn(devs, 340);
  placeColumn(bens, 568);

  const edgeSvg = graph.edges.map(e => {
    const s = pos.get(e.source);
    const t = pos.get(e.target);
    if (!s || !t) return "";
    const mx = (s.x + t.x) / 2;
    const stroke = e.anomalous ? "#dc2626" : "#64748b";
    const opacity = e.anomalous ? "0.78" : "0.35";
    const width = e.anomalous ? "2.1" : "1.3";
    return `<path d="M ${s.x} ${s.y} C ${mx} ${s.y}, ${mx} ${t.y}, ${t.x} ${t.y}"
      fill="none" stroke="${stroke}" stroke-opacity="${opacity}" stroke-width="${width}">
      <title>${escape(e.relation)} (${e.txCount} tx · ${amount(e.totalAmount)})</title>
    </path>`;
  }).join("");

  const colorMap = { ACCOUNT: "#1d6b4e", DEVICE: "#4338ca", BENEFICIARY: "#d97706" };
  const nodeSvg = [...pos.values()].map(({ x, y, node }) => {
    const r = node.focal ? 14 : 10;
    const fill = node.flagged ? "#dc2626" : (colorMap[node.type] || "#475569");
    const ring = node.focal ? `<circle cx="${x}" cy="${y}" r="19" fill="none" stroke="${fill}" stroke-width="2" stroke-dasharray="3 2"/>` : "";
    const labelText = node.label.length > 15 ? node.label.slice(0, 14) + "…" : node.label;
    return `<g>
      ${ring}
      <circle cx="${x}" cy="${y}" r="${r}" fill="${fill}" stroke="#ffffff" stroke-width="2">
        <title>${escape(node.type)}: ${escape(node.label)} (degree ${node.degree})</title>
      </circle>
      <text x="${x}" y="${y + r + 13}" text-anchor="middle" font-size="10" font-weight="${node.focal ? "700" : "600"}" fill="currentColor">${escape(labelText)}</text>
    </g>`;
  }).join("");

  return `<svg class="svg-chart" viewBox="0 0 ${w} ${h}" role="img" aria-label="Account, device, and beneficiary link graph">
    <text x="112" y="16" text-anchor="middle" font-size="10" font-weight="700" fill="currentColor" fill-opacity="0.55">ACCOUNTS</text>
    <text x="340" y="16" text-anchor="middle" font-size="10" font-weight="700" fill="currentColor" fill-opacity="0.55">DEVICES</text>
    <text x="568" y="16" text-anchor="middle" font-size="10" font-weight="700" fill="currentColor" fill-opacity="0.55">BENEFICIARIES</text>
    ${edgeSvg}${nodeSvg}
  </svg>`;
}

function curveChartSvg(title, seriesList, xLabel, yLabel) {
  const w = 440, h = 225, padL = 42, padB = 30, padT = 18, padR = 16;
  const cw = w - padL - padR;
  const ch = h - padT - padB;
  const palette = ["#1d6b4e", "#4338ca", "#d97706", "#64748b"];

  const grid = [0, 0.25, 0.5, 0.75, 1].map(v => {
    const y = Math.round(padT + ch * (1 - v));
    return `<line x1="${padL}" y1="${y}" x2="${w - padR}" y2="${y}" stroke="currentColor" stroke-opacity="0.1"/>
      <text x="${padL - 6}" y="${y + 3}" text-anchor="end" font-size="9" fill="currentColor" fill-opacity="0.6">${v.toFixed(2)}</text>`;
  }).join("");

  const paths = seriesList.map((s, idx) => {
    if (!s.points || !s.points.length) return "";
    const d = s.points.map((pt, i) => {
      const px = (padL + pt.x * cw).toFixed(1);
      const py = (padT + (1 - pt.y) * ch).toFixed(1);
      return `${i === 0 ? "M" : "L"} ${px} ${py}`;
    }).join(" ");
    return `<path d="${d}" fill="none" stroke="${palette[idx % palette.length]}" stroke-width="${idx === 0 ? "2.6" : "1.6"}" stroke-opacity="${idx === 0 ? "1" : "0.78"}"/>`;
  }).join("");

  const legend = seriesList.map((s, idx) => {
    const lx = padL + idx * 102;
    return `<rect x="${lx}" y="${h - 13}" width="10" height="4" rx="2" fill="${palette[idx % palette.length]}"/>
      <text x="${lx + 14}" y="${h - 9}" font-size="9" fill="currentColor">${escape(s.name)}</text>`;
  }).join("");

  return `<svg class="svg-chart" viewBox="0 0 ${w} ${h}" role="img" aria-label="${escape(title)}">
    ${grid}
    <line x1="${padL}" y1="${padT}" x2="${padL}" y2="${padT + ch}" stroke="currentColor" stroke-opacity="0.25"/>
    <line x1="${padL}" y1="${padT + ch}" x2="${w - padR}" y2="${padT + ch}" stroke="currentColor" stroke-opacity="0.25"/>
    <line x1="${padL}" y1="${padT + ch}" x2="${w - padR}" y2="${padT}" stroke="currentColor" stroke-opacity="0.18" stroke-dasharray="4 3"/>
    ${paths}
    <text x="${padL + cw / 2}" y="${padT + ch + 14}" text-anchor="middle" font-size="9.5" fill="currentColor" fill-opacity="0.6">${escape(xLabel)} vs ${escape(yLabel)}</text>
    ${legend}
  </svg>`;
}

function featureImportanceSvg(items) {
  const top = items.slice(0, 10);
  const maxImp = Math.max(0.01, ...top.map(f => f.importance));
  const rowH = 26;
  const h = top.length * rowH + 14;
  const rows = top.map((f, idx) => {
    const y = idx * rowH + 8;
    const bw = Math.max(6, Math.round((f.importance / maxImp) * 230));
    return `<g>
      <text x="4" y="${y + 13}" font-size="11" font-weight="600" fill="currentColor">${escape(f.label)}</text>
      <rect x="220" y="${y + 4}" width="230" height="10" rx="4" fill="currentColor" fill-opacity="0.1"/>
      <rect x="220" y="${y + 4}" width="${bw}" height="10" rx="4" fill="${idx < 3 ? "#4338ca" : "#1d6b4e"}"/>
      <text x="458" y="${y + 13}" font-size="10.5" font-weight="700" fill="currentColor">${(f.importance * 100).toFixed(0)}%</text>
    </g>`;
  }).join("");
  return `<svg class="svg-chart" viewBox="0 0 510 ${h}" role="img" aria-label="Global ML feature importance">${rows}</svg>`;
}

async function api(url, body) {
  const response = await fetch(url, body === undefined ? {} : {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body)
  });
  const data = await response.json().catch(() => null);
  if (!response.ok || data === null) {
    const extra = data?.errors?.length ? " " + data.errors.join(". ") : "";
    throw new Error((data?.message ?? `Server response ${response.status}.`) + extra);
  }
  return data;
}

async function refreshSidebarTelemetry() {
  try {
    const [health, alerts] = await Promise.all([api("/api/system/health"), api("/api/alerts")]);
    const openCnt = alerts.filter(r => r.status === "OPEN" || r.status === "NEEDS_MORE_INFORMATION").length;
    openCountBadge.textContent = String(openCnt);
    healthDot.className = "environment-dot" + (health.status === "HEALTHY" ? "" : " warn");
    healthLabel.textContent = `${health.status} · ${health.mlModelVersion}`;
    healthMeta.textContent = `ROC-AUC ${health.mlRocAuc.toFixed(3)} · P95 ${health.p95LatencyMs.toFixed(1)} ms · ${health.totalPayments} tx`;
  } catch {
    healthDot.className = "environment-dot warn";
    healthLabel.textContent = "Telemetry offline";
  }
}

function parseRoute() {
  const h = location.hash || "#queue";
  const caseMatch = h.match(/^#case\/([A-Za-z0-9_-]+)$/);
  if (caseMatch) return { page: "case", id: caseMatch[1] };
  if (h === "#analytics") return { page: "analytics" };
  if (h === "#ml-lab") return { page: "ml-lab" };
  if (h === "#simulator") return { page: "simulator" };
  return { page: "queue" };
}

function highlightNav(page) {
  const map = { queue: "nav-queue", case: "nav-queue", analytics: "nav-analytics", "ml-lab": "nav-ml-lab", simulator: "nav-simulator" };
  document.querySelectorAll(".nav-item").forEach(a => {
    a.setAttribute("aria-current", a.id === map[page] ? "page" : "false");
  });
}

async function renderRoute(showLoading = true) {
  const version = ++navigation;
  const route = parseRoute();
  highlightNav(route.page);

  const crumbMap = {
    queue: "Workspace / Alert Queue",
    case: "Alert Queue / " + route.id,
    analytics: "Workspace / Intelligence & Ledger",
    "ml-lab": "Workspace / ML Model Lab",
    simulator: "Workspace / Live Attack Simulator"
  };
  breadcrumb.textContent = crumbMap[route.page] || "Workspace";

  if (showLoading) view.innerHTML = '<div class="panel blank" role="status">Loading workspace…</div>';
  view.setAttribute("aria-busy", "true");

  try {
    if (route.page === "case") {
      const [detail, audit, graph] = await Promise.all([
        api(casePath(route.id)),
        api(casePath(route.id) + "/audit"),
        api(casePath(route.id) + "/graph")
      ]);
      if (version === navigation) renderCase(detail, audit, graph);
    } else if (route.page === "analytics") {
      const [overview, network, txs] = await Promise.all([
        api("/api/analytics/overview"),
        api("/api/analytics/network"),
        api("/api/transactions")
      ]);
      if (version === navigation) renderAnalytics(overview, network, txs);
    } else if (route.page === "ml-lab") {
      const [mlStatus, rulesCfg, health, alerts] = await Promise.all([
        api("/api/ml/status"),
        api("/api/rules"),
        api("/api/system/health"),
        api("/api/alerts")
      ]);
      if (version === navigation) renderMlLab(mlStatus, rulesCfg, health, alerts);
    } else if (route.page === "simulator") {
      renderSimulator();
    } else {
      const [rows, overview, mlStatus] = await Promise.all([
        api("/api/alerts"),
        api("/api/analytics/overview"),
        api("/api/ml/status")
      ]);
      if (version === navigation) renderQueue(rows, overview, mlStatus);
    }
    refreshSidebarTelemetry();
  } catch (error) {
    if (version === navigation) {
      view.innerHTML = `<section class="panel blank error-panel" role="alert">
        <h2>Workspace unavailable</h2>
        <p>${escape(error.message)}</p>
        <button type="button" class="button secondary mt-12" id="retry">Retry</button>
      </section>`;
      document.querySelector("#retry").addEventListener("click", () => renderRoute());
    }
  } finally {
    if (version === navigation) view.setAttribute("aria-busy", "false");
  }
}

function renderQueue(rows, overview, mlStatus) {
  const openCnt = rows.filter(r => r.status === "OPEN").length;
  const reviewCnt = rows.filter(r => ["NEEDS_MORE_INFORMATION", "ESCALATED"].includes(r.status)).length;
  const closedCnt = rows.filter(r => r.status === "CLOSED").length;

  view.innerHTML = `
    <header class="page-head">
      <div>
        <h1>Fraud Operations Queue</h1>
        <p class="subtle">Real-time triage combining deterministic rules, entity ring telemetry, and calibrated ML ensemble scoring.</p>
      </div>
      <div class="head-actions">
        <a href="/api/alerts/export.csv" class="button secondary">Export CSV</a>
        <a href="#ml-lab" class="button secondary">Model Lab (AUC ${mlStatus.ensembleMetrics.rocAuc.toFixed(3)})</a>
      </div>
    </header>

    <section aria-label="Operational metrics" class="stats">
      <div class="stat"><span>Total Alerts</span><strong>${rows.length}</strong><small>${overview.mlOnlyDetections} ML-only catches</small></div>
      <div class="stat"><span>Open Triage</span><strong>${openCnt}</strong><small>Awaiting analyst review</small></div>
      <div class="stat"><span>Escalated / Pending</span><strong>${reviewCnt}</strong><small>${closedCnt} closed decisions</small></div>
      <div class="stat"><span>Mean Risk Score</span><strong>${overview.meanRiskScore.toFixed(1)}</strong><small>Flagged volume ${compactMoney.format(overview.flaggedVolumeInr)}</small></div>
      <div class="stat"><span>Ensemble ROC-AUC</span><strong>${mlStatus.ensembleMetrics.rocAuc.toFixed(3)}</strong><small>${mlStatus.version} · ${mlStatus.trainingSamples} samples</small></div>
    </section>

    <section class="charts-row" aria-label="Queue telemetry charts">
      <article class="panel pad">
        <div class="case-hero-meta"><h2>ML Risk Distribution</h2><span class="panel-sub">All ${overview.totalTransactions} ledger payments</span></div>
        <div class="mt-12">${histogramSvg(overview.riskDistribution)}</div>
      </article>
      <article class="panel pad">
        <div class="case-hero-meta"><h2>Rule &amp; ML Hit Attribution</h2><span class="panel-sub">Alert count &amp; average score</span></div>
        <div class="mt-12">${ruleBreakdownSvg(overview.ruleBreakdown)}</div>
      </article>
    </section>

    <section class="panel queue" aria-labelledby="queue-title">
      <div class="panel-head">
        <div>
          <h2 id="queue-title">Flagged Payment Alerts</h2>
          <span class="panel-sub">Click any case ID to inspect SHAP attributions, entity network graph, and AI copilot evidence.</span>
        </div>
        <div class="filters">
          <label><span>Status</span><select id="status-filter">${options(statuses, filters.status, "All statuses")}</select></label>
          <label><span>Signal</span><select id="rule-filter">${options(rules, filters.rule, "All signals")}</select></label>
          <label><span>Band</span><select id="band-filter">${options(bands, filters.band, "All risk bands")}</select></label>
          <label><span>Sort</span>
            <select id="sort-filter">
              <option value="time" ${filters.sort === "time" ? "selected" : ""}>Newest first</option>
              <option value="risk" ${filters.sort === "risk" ? "selected" : ""}>Highest ML risk</option>
              <option value="amount" ${filters.sort === "amount" ? "selected" : ""}>Largest INR amount</option>
            </select>
          </label>
        </div>
      </div>
      <div id="queue-results" aria-live="polite"></div>
    </section>
  `;

  function updateRows() {
    const q = filters.q.trim().toLowerCase();
    let visible = rows.filter(row => {
      if (filters.status && row.status !== filters.status) return false;
      if (filters.rule && !row.alert.triggers.some(t => t.rule === filters.rule)) return false;
      if (filters.band && row.mlAssessment?.decisionBand !== filters.band) return false;
      if (q) {
        const hay = `${row.caseId} ${row.payment.id} ${row.payment.accountId} ${row.payment.deviceId} ${row.payment.beneficiaryId}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });

    if (filters.sort === "risk") {
      visible = visible.slice().sort((a, b) => (b.mlAssessment?.riskScore ?? 0) - (a.mlAssessment?.riskScore ?? 0));
    } else if (filters.sort === "amount") {
      visible = visible.slice().sort((a, b) => Number(b.payment.amount) - Number(a.payment.amount));
    }

    document.querySelector("#queue-results").innerHTML = visible.length ? `<div class="table-scroll"><table>
      <thead>
        <tr>
          <th scope="col">Case &amp; Account</th>
          <th scope="col">ML Risk</th>
          <th scope="col">Decision Band</th>
          <th scope="col">Triggered Signals</th>
          <th scope="col">Amount</th>
          <th scope="col">Occurred (UTC)</th>
          <th scope="col">Status</th>
        </tr>
      </thead>
      <tbody>${visible.map(row => {
        const ml = row.mlAssessment;
        const score = ml ? ml.riskScore : 0;
        const band = ml ? ml.decisionBand : "MONITOR";
        return `<tr>
          <td>
            <a class="case-link" href="${caseHref(row.caseId)}">${escape(row.caseId)}</a>
            <span class="cell-sub mono">${escape(row.payment.accountId)} · ${escape(row.payment.deviceId)}</span>
          </td>
          <td>${miniRiskBarSvg(score)}<span class="cell-sub">${ml ? pct(ml.fraudProbability) + " prob" : ""}</span></td>
          <td>${badge(band)}</td>
          <td>${row.alert.triggers.map(t => `<span class="rule-chip ${escape(t.rule.toLowerCase())}">${name(t.rule)}</span>`).join("")}</td>
          <td class="amount">${amount(row.payment.amount)}<span class="cell-sub">${escape(row.payment.paymentStatus)}</span></td>
          <td>${date(row.payment.occurredAt)}</td>
          <td>${badge(row.status)}</td>
        </tr>`;
      }).join("")}</tbody>
    </table></div>` : '<div class="blank">No flagged cases match your current search and filters.</div>';
  }

  document.querySelector("#status-filter").addEventListener("change", e => { filters.status = e.target.value; updateRows(); });
  document.querySelector("#rule-filter").addEventListener("change", e => { filters.rule = e.target.value; updateRows(); });
  document.querySelector("#band-filter").addEventListener("change", e => { filters.band = e.target.value; updateRows(); });
  document.querySelector("#sort-filter").addEventListener("change", e => { filters.sort = e.target.value; updateRows(); });
  updateRows();
}

const paragraphs = items => `<ul>${items.map(item => `<li>${escape(item)}</li>`).join("")}</ul>`;

function answerPanel(answer) {
  if (!answer) return "";
  return `<div class="answer">
    ${badge(answer.evidenceLevel)}
    <p>${escape(answer.summary)}</p>
    ${answer.findings.length ? `<h3>Findings &amp; Verified Citations</h3><ul>${answer.findings.map(f =>
      `<li>${escape(f.text)}<br><code>${escape(f.sourceIds.join(", "))}</code></li>`).join("")}</ul>` : ""}
    <h3>Recommended Checks</h3>${paragraphs(answer.recommendedChecks)}
    <h3>Evidence Gaps</h3>${paragraphs(answer.missingInformation)}
    ${answer.sources.length ? `<details><summary>Inspect Cited Sources (${answer.sources.length})</summary>
      <ul>${answer.sources.map(s => `<li><strong>${escape(s.title)}</strong> · ${name(s.type)}
        <br><code>${escape(s.id)}</code><br>${escape(s.excerpt)}</li>`).join("")}</ul></details>` : ""}
    <p class="cell-sub">Request <code>${escape(answer.requestId)}</code> · Retrieval ${escape(answer.retrievalMicros)} µs · Generation ${escape(answer.generationMicros)} µs</p>
  </div>`;
}

function auditPanel(audit) {
  if (!audit.length) return empty("No audit events recorded.");
  return `<ul class="history timeline">${audit.map(item => `<li>
    <strong>${name(item.type)}</strong>
    <small>${date(item.recordedAt)} · ${escape(item.actor)}</small>
    <p>${escape(item.detail)}</p>
    ${item.requestId ? `<small>Request <code>${escape(item.requestId)}</code></small>` : ""}
    ${item.citedSourceIds?.length ? `<small>Sources <code>${escape(item.citedSourceIds.join(", "))}</code></small>` : ""}
    ${item.eventHash ? `<small>SHA-256 <code>${escape(item.eventHash)}</code> ← <code>${escape(item.previousHash || "GENESIS")}</code></small>` : ""}
    ${item.retrievalMicros === null || item.retrievalMicros === undefined ? "" : `<small>Retrieval ${escape(item.retrievalMicros)} µs · Generation ${escape(item.generationMicros)} µs</small>`}
  </li>`).join("")}</ul>`;
}

function renderCase({ investigation: item, payment, activity, mlAssessment: ml, graphSummary }, audit, graphView, message = null) {
  const defaultAnalyst = analystSelect.value || "Senior Fraud Analyst";
  const fields = [
    ["Payment ID", `<span class="mono">${escape(payment.id)}</span>`],
    ["Amount", amount(payment.amount)],
    ["Account ID", `<span class="mono">${escape(payment.accountId)}</span>`],
    ["Device ID", `<span class="mono">${escape(payment.deviceId)}</span>`],
    ["Beneficiary ID", `<span class="mono">${escape(payment.beneficiaryId)}</span>`],
    ["Gateway Result", badge(payment.paymentStatus === "APPROVED" ? "CLOSED" : "ESCALATED").replace(/Closed|Escalated/, escape(payment.paymentStatus))],
    ["Occurred (UTC)", date(payment.occurredAt)],
    ["Alert ID", `<span class="mono">${escape(item.alert.id)}</span>`]
  ];

  const maxAttr = ml?.topAttributions?.length
    ? Math.max(0.05, ...ml.topAttributions.map(a => Math.abs(a.contribution)))
    : 1.0;

  view.innerHTML = `
    <a href="#queue" class="back">← Back to Alert Queue</a>

    <section class="panel case-hero">
      <div class="case-hero-left">
        <div class="case-hero-meta">
          <h1>${escape(item.id)}</h1>
          ${badge(item.status)}
          ${ml ? badge(ml.decisionBand) : ""}
          ${graphSummary ? badge(graphSummary.clusterRiskLevel) : ""}
        </div>
        <p class="subtle">${item.alert.triggers.map(t => name(t.rule)).join(" · ")}</p>
      </div>
      <div class="case-hero-right">
        ${ml ? `<div class="gauge-box">
          ${riskGaugeSvg(ml.riskScore, 58)}
          <div class="gauge-meta">
            <strong>${pct(ml.fraudProbability)} Fraud Probability</strong>
            <small>${escape(ml.modelVersion)} · ${escape(ml.inferenceMicros)} µs inference</small>
          </div>
        </div>` : ""}
        <button id="download-dossier" type="button" class="button secondary">↓ Export Dossier (.md)</button>
      </div>
    </section>

    <div class="case-grid">
      <div class="stack">
        ${ml ? `<section class="panel pad">
          <div class="case-hero-meta"><h2>ML Ensemble Risk &amp; Feature Attributions</h2><span class="panel-sub">SHAP-style additive decomposition</span></div>
          <div class="submodel-grid">
            <div class="submodel-card"><span>GBDT (48 Trees)</span><strong>${pct(ml.breakdown.gbdtProbability)}</strong></div>
            <div class="submodel-card"><span>L2 Logistic Reg</span><strong>${pct(ml.breakdown.logisticProbability)}</strong></div>
            <div class="submodel-card"><span>Isolation Forest</span><strong>${pct(ml.breakdown.isolationAnomalyScore)}</strong></div>
          </div>
          <div class="tag-row">${ml.riskSummaryTags.map(t => `<span class="tag-chip">${escape(t)}</span>`).join("")}</div>
          <h3 class="mt-16">Top Risk Drivers (Log-Odds Contribution)</h3>
          <div class="attrib-list">
            ${ml.topAttributions.map(a => `<div class="attrib-row">
              <div>
                <div class="attrib-label" title="${escape(a.label)}">${escape(a.label)}</div>
                <div class="attrib-val">Value: ${escape(a.rawValue)} (z=${escape(a.standardizedValue)})</div>
              </div>
              <div>${attributionBarSvg(a.contribution, maxAttr)}</div>
              <div class="attrib-num ${a.contribution >= 0 ? "pos" : "neg"}">${a.contribution >= 0 ? "+" : ""}${a.contribution.toFixed(3)}</div>
            </div>`).join("")}
          </div>
        </section>` : ""}

        <section class="panel pad">
          <h2>Triggered Signals &amp; Case Facts</h2>
          <ul class="triggers">${item.alert.triggers.map(trigger => `<li>
            <h3>${name(trigger.rule)}</h3>
            <p>${escape(trigger.fact)}</p>
            ${trigger.transactionIds.length ? `<p class="cell-sub">Related payments: <span class="mono">${escape(trigger.transactionIds.join(", "))}</span></p>` : ""}
          </li>`).join("")}</ul>
        </section>

        <section class="panel pad">
          <div class="case-hero-meta">
            <h2>Entity Link Network (30-Day Ego Graph)</h2>
            ${graphSummary ? `<span class="panel-sub">${graphSummary.sharedDeviceAccounts} shared-device accounts · ${graphSummary.beneficiaryFanInAccounts} payee fan-in</span>` : ""}
          </div>
          <div class="graph-box">${entityGraphSvg(graphView)}</div>
          <div class="graph-legend">
            <span class="legend-item"><span class="legend-swatch acc"></span>Account</span>
            <span class="legend-item"><span class="legend-swatch dev"></span>Device</span>
            <span class="legend-item"><span class="legend-swatch ben"></span>Beneficiary</span>
            <span class="legend-item"><span class="legend-swatch flag"></span>Flagged Entity / Path</span>
          </div>
          ${graphSummary?.connectedCaseIds?.length ? `<p class="cell-sub mt-12">Linked cases: ${graphSummary.connectedCaseIds.map(cid => `<a class="case-link" href="${caseHref(cid)}">${escape(cid)}</a>`).join(", ")}</p>` : ""}
        </section>

        <section class="panel pad">
          <h2>Flagged Payment &amp; 30-Day Baseline Comparison</h2>
          <dl class="payment-meta">${fields.map(([label, value]) => `<div><dt>${label}</dt><dd>${value}</dd></div>`).join("")}</dl>
          <div class="mt-16">${activityComparisonSvg(payment, activity)}</div>
          ${activity.length ? `<div class="table-scroll mt-12"><table>
            <thead><tr><th>Prior Payment</th><th>Device / Payee</th><th>Amount</th><th>Result</th></tr></thead>
            <tbody>${activity.map(p => `<tr>
              <td class="mono">${escape(p.id)}<span class="cell-sub">${date(p.occurredAt)}</span></td>
              <td class="mono">${escape(p.deviceId)}<span class="cell-sub">${escape(p.beneficiaryId)}</span></td>
              <td class="amount">${amount(p.amount)}</td>
              <td>${escape(p.paymentStatus)}</td>
            </tr>`).join("")}</tbody>
          </table></div>` : '<p class="empty mt-12">No earlier account activity in the last 30 days.</p>'}
        </section>

        <section class="panel pad">
          <h2>Analyst Investigation Notes</h2>
          ${item.notes.length ? `<ul class="history">${item.notes.map(note => `<li>
            <strong>${escape(note.author)}</strong>
            <small>${date(note.recordedAt)} · <span class="mono">${escape(note.id)}</span></small>
            <p>${escape(note.text)}</p>
          </li>`).join("")}</ul>` : empty("No analyst notes recorded yet.")}
          <form class="form-stack" id="note-form">
            <label>Analyst name<input name="author" value="${escape(defaultAnalyst)}" maxlength="60" required></label>
            <label>Investigation note (indexed exclusively for this case)<textarea name="text" required maxlength="1500" placeholder="Document verified invoices, customer outreach, or device checks…"></textarea></label>
            <p class="form-message" role="status"></p>
            <button class="button secondary">Save Case Note</button>
          </form>
        </section>
      </div>

      <div class="stack">
        <section class="panel pad">
          <h2>AI Investigation Copilot</h2>
          <p class="subtle">Grounded hybrid retrieval over rules, SOP runbooks, ML feature drivers, graph links, and scoped case notes.</p>
          <div class="examples">
            <button type="button" class="button secondary" data-question="Why was this payment flagged?">Why was this flagged?</button>
            <button type="button" class="button secondary" data-question="Explain the ML model risk score and top feature attributions.">Explain ML risk</button>
            <button type="button" class="button secondary" data-question="Is there a mule device ring or beneficiary fan-in network?">Check entity network</button>
            <button type="button" class="button secondary" data-question="What do we know about the repeat invoice?">Check repeat invoices</button>
            <button type="button" class="button secondary" data-question="What was the magnetic declination in Antarctica?">Test abstention</button>
          </div>
          <form id="question-form" class="form-stack">
            <label>Copilot question<textarea name="question" maxlength="500" required placeholder="Ask about rules, ML attributions, shared devices, or case notes…"></textarea></label>
            <p class="form-message" role="status"></p>
            <button class="button primary">Ask Investigation Copilot</button>
          </form>
          <div id="copilot-answer" aria-live="polite">${answerPanel(answers.get(item.id))}</div>
        </section>

        <section class="panel pad">
          <h2>Human-in-the-Loop Decision</h2>
          <p class="subtle">Decisions labeled <strong>Escalated</strong> (fraud) or <strong>Closed</strong> (legitimate/false positive) feed ML model retraining.</p>
          <form class="form-stack" id="review-form">
            <label>Analyst name<input name="analyst" value="${escape(defaultAnalyst)}" maxlength="60" required></label>
            <label>Disposition outcome<select name="outcome" required>${options(statuses.slice(1), "", "Choose outcome")}</select></label>
            <label>Decision rationale<textarea name="reason" maxlength="1500" required placeholder="State corroborating evidence for escalation, hold, or closure…"></textarea></label>
            <p class="form-message" role="status"></p>
            <button class="button primary">Record Decision</button>
          </form>
          ${item.reviews.length ? `<ul class="history">${item.reviews.slice().reverse().map(rev => `<li>
            <strong>${name(rev.outcome)}</strong>
            <small>${escape(rev.analyst)} · ${date(rev.recordedAt)}</small>
            <p>${escape(rev.reason)}</p>
          </li>`).join("")}</ul>` : empty("No review decisions recorded yet.")}
        </section>

        <section class="panel pad">
          <div class="audit-toolbar">
            <h2>Tamper-Evident Audit Log</h2>
            <button id="verify-audit" type="button" class="button secondary sm">Verify SHA-256 Chain</button>
          </div>
          <div id="audit-verify-status"></div>
          <div id="audit">${auditPanel(audit)}</div>
        </section>
      </div>
    </div>
  `;

  document.querySelector("#download-dossier").addEventListener("click", async () => {
    try {
      const report = await api(casePath(item.id) + "/report");
      const blob = new Blob([report.markdownSummary], { type: "text/markdown;charset=utf-8" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `${item.id}-dossier.md`;
      a.click();
      URL.revokeObjectURL(url);
      showToast(`Exported ${item.id} dossier.`);
    } catch (err) {
      showToast(err.message, true);
    }
  });

  document.querySelector("#verify-audit").addEventListener("click", async () => {
    const box = document.querySelector("#audit-verify-status");
    try {
      const res = await api(casePath(item.id) + "/audit/verify");
      box.innerHTML = `<p class="pill ${res.valid ? "sufficient" : "escalated"}">${escape(res.message)} · Head ${escape(res.headHash)}</p>`;
    } catch (err) {
      box.innerHTML = `<p class="pill escalated">${escape(err.message)}</p>`;
    }
  });

  const questionForm = document.querySelector("#question-form");
  view.querySelectorAll("[data-question]").forEach(btn => btn.addEventListener("click", () => {
    questionForm.elements.question.value = btn.dataset.question;
    questionForm.elements.question.focus();
  }));

  bindForm(questionForm, async (payload, status) => {
    const answer = await api(casePath(item.id) + "/questions", payload);
    answers.set(item.id, answer);
    if (!questionForm.isConnected) return;
    view.querySelector("#copilot-answer").innerHTML = answerPanel(answer);
    status.textContent = "Grounded answer generated.";
    const latestAudit = await api(casePath(item.id) + "/audit");
    if (questionForm.isConnected) view.querySelector("#audit").innerHTML = auditPanel(latestAudit);
  });

  for (const [selector, endpoint, notice] of [
    ["#note-form", "/notes", "Case note saved & hashed."],
    ["#review-form", "/review", "Decision recorded & hashed."]
  ]) {
    const form = document.querySelector(selector);
    bindForm(form, async payload => {
      await api(casePath(item.id) + endpoint, payload);
      if (!form.isConnected) return;
      const [detail, latestAudit, latestGraph] = await Promise.all([
        api(casePath(item.id)),
        api(casePath(item.id) + "/audit"),
        api(casePath(item.id) + "/graph")
      ]);
      if (form.isConnected) {
        renderCase(detail, latestAudit, latestGraph, { selector, notice });
        refreshSidebarTelemetry();
        showToast(notice);
      }
    });
  }

  if (message) {
    const form = document.querySelector(message.selector);
    form.querySelector(".form-message").textContent = message.notice;
  }
}

function renderAnalytics(overview, network, txs) {
  view.innerHTML = `
    <header class="page-head">
      <div>
        <h1>Fraud Intelligence &amp; Payment Ledger</h1>
        <p class="subtle">Platform-wide risk telemetry, cross-account mule ring visualization, and complete scored payment ledger.</p>
      </div>
      <div class="head-actions">
        <a href="/api/alerts/export.csv" class="button secondary">Export Alerts CSV</a>
      </div>
    </header>

    <section class="stats">
      <div class="stat"><span>Total Payments</span><strong>${overview.totalTransactions}</strong><small>${compactMoney.format(overview.totalVolumeInr)} gross volume</small></div>
      <div class="stat"><span>Flagged Rate</span><strong>${overview.totalTransactions ? ((overview.totalCases / overview.totalTransactions) * 100).toFixed(1) : "0.0"}%</strong><small>${overview.totalCases} alert cases (${overview.mlOnlyDetections} ML-only)</small></div>
      <div class="stat"><span>Shared Devices</span><strong>${overview.highRiskDevices}</strong><small>Devices used across ≥2 accounts</small></div>
      <div class="stat"><span>Fan-In Payees</span><strong>${overview.highRiskBeneficiaries}</strong><small>Beneficiaries paid by ≥2 accounts</small></div>
    </section>

    <section class="panel pad">
      <div class="case-hero-meta">
        <h2>Global Account ↔ Device ↔ Beneficiary Ring Graph</h2>
        <span class="panel-sub">${network.nodes.length} active nodes · ${network.edges.length} links</span>
      </div>
      <div class="graph-box">${entityGraphSvg(network)}</div>
      <div class="graph-legend">
        <span class="legend-item"><span class="legend-swatch acc"></span>Account</span>
        <span class="legend-item"><span class="legend-swatch dev"></span>Device</span>
        <span class="legend-item"><span class="legend-swatch ben"></span>Beneficiary</span>
        <span class="legend-item"><span class="legend-swatch flag"></span>Flagged Entity / Edge</span>
      </div>
    </section>

    <section class="panel mt-16">
      <div class="panel-head">
        <div>
          <h2>Complete Scored Payment Ledger</h2>
          <span class="panel-sub">Includes both clean baseline payments and flagged alert transactions.</span>
        </div>
        <div class="filters">
          <label><span>Band</span><select id="tx-band-filter">${options(bands, "", "All risk bands")}</select></label>
        </div>
      </div>
      <div id="tx-ledger-body"></div>
    </section>
  `;

  function drawLedger(bandFilter) {
    const q = filters.q.trim().toLowerCase();
    const list = txs.filter(item => {
      if (bandFilter && item.mlAssessment.decisionBand !== bandFilter) return false;
      if (q) {
        const tx = item.payment;
        const hay = `${tx.id} ${tx.accountId} ${tx.deviceId} ${tx.beneficiaryId} ${item.caseId || ""}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });

    document.querySelector("#tx-ledger-body").innerHTML = list.length ? `<div class="table-scroll"><table>
      <thead><tr><th>Payment ID</th><th>Account / Device</th><th>Beneficiary</th><th>Amount</th><th>Status</th><th>ML Risk</th><th>Band</th><th>Case</th></tr></thead>
      <tbody>${list.map(item => {
        const tx = item.payment;
        return `<tr>
          <td class="mono">${escape(tx.id)}<span class="cell-sub">${date(tx.occurredAt)}</span></td>
          <td class="mono">${escape(tx.accountId)}<span class="cell-sub">${escape(tx.deviceId)}</span></td>
          <td class="mono">${escape(tx.beneficiaryId)}</td>
          <td class="amount">${amount(tx.amount)}</td>
          <td>${escape(tx.paymentStatus)}</td>
          <td>${miniRiskBarSvg(item.mlAssessment.riskScore)}</td>
          <td>${badge(item.mlAssessment.decisionBand)}</td>
          <td>${item.caseId ? `<a class="case-link" href="${caseHref(item.caseId)}">${escape(item.caseId)}</a>` : '<span class="subtle">Clean</span>'}</td>
        </tr>`;
      }).join("")}</tbody>
    </table></div>` : '<div class="blank">No transactions match the selected filter.</div>';
  }

  document.querySelector("#tx-band-filter").addEventListener("change", e => drawLedger(e.target.value));
  drawLedger("");
}

function renderMlLab(ml, ruleCfg, health, alerts) {
  const em = ml.ensembleMetrics;
  const feedbackReady = alerts.filter(a => a.status === "ESCALATED" || a.status === "CLOSED").length;
  const rocSeries = ml.individualModels.map(m => ({ name: m.modelName.split(" ")[0], points: m.rocCurve }));
  const prSeries = ml.individualModels.map(m => ({ name: m.modelName.split(" ")[0], points: m.prCurve }));

  view.innerHTML = `
    <header class="page-head">
      <div>
        <h1>ML Model Governance &amp; Tuning Lab</h1>
        <p class="subtle">Inspect hold-out validation metrics, compare base learners, tune decision thresholds, and retrain live from human analyst reviews.</p>
      </div>
      <div class="head-actions">
        <button id="retrain-btn" type="button" class="button primary">↻ Retrain Ensemble (${feedbackReady} reviewed cases)</button>
      </div>
    </header>

    <section class="stats">
      <div class="stat"><span>Active Model</span><strong>${escape(ml.version)}</strong><small>${ml.trainingSamples} train / ${ml.validationSamples} val</small></div>
      <div class="stat"><span>ROC-AUC</span><strong>${em.rocAuc.toFixed(4)}</strong><small>PR-AUC ${em.prAuc.toFixed(4)}</small></div>
      <div class="stat"><span>F1 Score</span><strong>${em.f1Score.toFixed(4)}</strong><small>Prec ${pct(em.precision)} · Rec ${pct(em.recall)}</small></div>
      <div class="stat"><span>Brier Score</span><strong>${em.brierScore.toFixed(4)}</strong><small>Probability calibration loss</small></div>
      <div class="stat"><span>Feedback Samples</span><strong>${ml.analystFeedbackSamples}</strong><small>${feedbackReady} reviewed ready in queue</small></div>
    </section>

    <section class="charts-row">
      <article class="panel pad">
        <h2>ROC Curves (Hold-Out Validation)</h2>
        <div class="mt-12">${curveChartSvg("ROC Curve", rocSeries, "FPR", "TPR")}</div>
      </article>
      <article class="panel pad">
        <h2>Precision-Recall Curves</h2>
        <div class="mt-12">${curveChartSvg("Precision Recall Curve", prSeries, "Recall", "Precision")}</div>
      </article>
    </section>

    <section class="grid-2 mt-16">
      <article class="panel pad">
        <h2>Global Feature Importance (18 Engineered Features)</h2>
        <div class="mt-12">${featureImportanceSvg(ml.featureImportances)}</div>
      </article>

      <article class="panel pad">
        <h2>Validation Confusion Matrix (Threshold ${(em.threshold * 100).toFixed(0)}%)</h2>
        <div class="cm-grid">
          <div class="cm-cell cm-tp"><span>True Positive (Fraud Caught)</span><strong>${em.tp}</strong></div>
          <div class="cm-cell cm-fp"><span>False Positive (False Alarm)</span><strong>${em.fp}</strong></div>
          <div class="cm-cell cm-fn"><span>False Negative (Missed)</span><strong>${em.fn}</strong></div>
          <div class="cm-cell cm-tn"><span>True Negative (Clean Approved)</span><strong>${em.tn}</strong></div>
        </div>
        <h3 class="mt-16">Model Comparison Benchmark</h3>
        <div class="table-scroll mt-12"><table>
          <thead><tr><th>Model</th><th>ROC-AUC</th><th>PR-AUC</th><th>F1</th><th>Brier</th></tr></thead>
          <tbody>${ml.individualModels.map(m => `<tr>
            <td><strong>${escape(m.modelName)}</strong></td>
            <td class="mono">${m.rocAuc.toFixed(4)}</td>
            <td class="mono">${m.prAuc.toFixed(4)}</td>
            <td class="mono">${m.f1Score.toFixed(4)}</td>
            <td class="mono">${m.brierScore.toFixed(4)}</td>
          </tr>`).join("")}</tbody>
        </table></div>
      </article>
    </section>

    <section class="grid-2 mt-16">
      <article class="panel pad">
        <h2>ML Decision Thresholds &amp; Ensemble Weights</h2>
        <form id="ml-config-form" class="form-stack">
          <label>Manual Review Threshold
            <div class="range-row"><input type="range" name="reviewThreshold" min="0.20" max="0.90" step="0.02" value="${ml.reviewThreshold}"><span class="range-val" id="val-rev">${ml.reviewThreshold.toFixed(2)}</span></div>
          </label>
          <label>Critical Escalation Threshold
            <div class="range-row"><input type="range" name="escalationThreshold" min="0.40" max="0.98" step="0.02" value="${ml.escalationThreshold}"><span class="range-val" id="val-esc">${ml.escalationThreshold.toFixed(2)}</span></div>
          </label>
          <label>GBDT Blend Weight
            <div class="range-row"><input type="range" name="gbdtWeight" min="0" max="1" step="0.05" value="${ml.gbdtWeight}"><span class="range-val" id="val-gbdt">${ml.gbdtWeight.toFixed(2)}</span></div>
          </label>
          <label>Logistic Regression Weight
            <div class="range-row"><input type="range" name="lrWeight" min="0" max="1" step="0.05" value="${ml.lrWeight}"><span class="range-val" id="val-lr">${ml.lrWeight.toFixed(2)}</span></div>
          </label>
          <label>Isolation Forest Anomaly Weight
            <div class="range-row"><input type="range" name="iforestWeight" min="0" max="1" step="0.05" value="${ml.iforestWeight}"><span class="range-val" id="val-if">${ml.iforestWeight.toFixed(2)}</span></div>
          </label>
          <label><input type="checkbox" name="autoFlagHighRisk" ${ml.autoFlagHighRisk ? "checked" : ""}> Auto-flag transactions exceeding ML review threshold</label>
          <p class="form-message" role="status"></p>
          <button class="button primary">Apply &amp; Persist ML Policy</button>
        </form>
      </article>

      <article class="panel pad">
        <h2>Deterministic Rule Thresholds &amp; Runtime Health</h2>
        <form id="rule-config-form" class="form-stack">
          <div class="form-grid">
            <label>Velocity Attempts<input type="number" name="velocityAttempts" min="2" value="${ruleCfg.velocityAttempts}"></label>
            <label>Velocity Window (min)<input type="number" name="velocityMinutes" min="1" value="${ruleCfg.velocityMinutes}"></label>
            <label>Large Transfer Floor (INR)<input type="number" name="largeMinAmount" min="1" step="0.01" value="${ruleCfg.largeMinAmount}"></label>
            <label>Large Mean Multiplier<input type="number" name="largeMultiplier" min="1.1" step="0.1" value="${ruleCfg.largeMultiplier}"></label>
            <label>Repeat Window (hrs)<input type="number" name="repeatHours" min="1" value="${ruleCfg.repeatHours}"></label>
            <label>Baseline Lookback (days)<input type="number" name="historyDays" min="1" value="${ruleCfg.historyDays}"></label>
          </div>
          <p class="form-message" role="status"></p>
          <button class="button secondary">Save Rule Parameters</button>
        </form>
        <div class="mt-16">
          <h3>Production Runtime Health</h3>
          <p class="cell-sub mt-12">Audit Hash Integrity: <strong>${health.auditChainsValid ? "VERIFIED" : "CHECK REQUIRED"}</strong> · Heap: ${health.heapUsedMb}/${health.heapMaxMb} MB · Scored: ${health.scoredRequests} · P50 ${health.p50LatencyMs} ms / P95 ${health.p95LatencyMs} ms</p>
        </div>
      </article>
    </section>

    <section class="panel pad mt-16">
      <h2>Model Training Lineage &amp; Retraining History</h2>
      <div class="table-scroll mt-12"><table>
        <thead><tr><th>Version</th><th>Trained At (UTC)</th><th>Total Samples</th><th>Analyst Feedback</th><th>ROC-AUC</th><th>PR-AUC</th><th>F1</th><th>Brier</th></tr></thead>
        <tbody>${ml.trainingHistory.slice().reverse().map(t => `<tr>
          <td class="mono"><strong>${escape(t.version)}</strong></td>
          <td>${date(t.trainedAt)}</td>
          <td>${t.totalSamples}</td>
          <td>${t.feedbackCount}</td>
          <td class="mono">${t.rocAuc.toFixed(4)}</td>
          <td class="mono">${t.prAuc.toFixed(4)}</td>
          <td class="mono">${t.f1Score.toFixed(4)}</td>
          <td class="mono">${t.brierScore.toFixed(4)}</td>
        </tr>`).join("")}</tbody>
      </table></div>
    </section>
  `;

  const mlForm = document.querySelector("#ml-config-form");
  [["reviewThreshold", "#val-rev"], ["escalationThreshold", "#val-esc"], ["gbdtWeight", "#val-gbdt"],
    ["lrWeight", "#val-lr"], ["iforestWeight", "#val-if"]].forEach(([inputName, spanSel]) => {
    const input = mlForm.elements[inputName];
    input.addEventListener("input", () => {
      document.querySelector(spanSel).textContent = Number(input.value).toFixed(2);
    });
  });

  mlForm.addEventListener("submit", async e => {
    e.preventDefault();
    const status = mlForm.querySelector(".form-message");
    try {
      const updated = await api("/api/ml/config", {
        reviewThreshold: Number(mlForm.elements.reviewThreshold.value),
        escalationThreshold: Number(mlForm.elements.escalationThreshold.value),
        gbdtWeight: Number(mlForm.elements.gbdtWeight.value),
        lrWeight: Number(mlForm.elements.lrWeight.value),
        iforestWeight: Number(mlForm.elements.iforestWeight.value),
        autoFlagHighRisk: mlForm.elements.autoFlagHighRisk.checked
      });
      showToast(`Updated ML policy (${updated.version}).`);
      renderRoute(false);
    } catch (err) {
      status.classList.add("error");
      status.textContent = err.message;
    }
  });

  const ruleForm = document.querySelector("#rule-config-form");
  bindForm(ruleForm, async payload => {
    await api("/api/rules", {
      velocityAttempts: Number(payload.velocityAttempts),
      velocityMinutes: Number(payload.velocityMinutes),
      largeMinAmount: Number(payload.largeMinAmount),
      largeMultiplier: Number(payload.largeMultiplier),
      repeatHours: Number(payload.repeatHours),
      historyDays: Number(payload.historyDays)
    });
    showToast("Rule engine thresholds updated & persisted.");
    renderRoute(false);
  });

  const retrainBtn = document.querySelector("#retrain-btn");
  retrainBtn.addEventListener("click", async () => {
    retrainBtn.disabled = true;
    try {
      const updated = await api("/api/ml/retrain", {});
      showToast(`Retrained ${updated.version} (ROC-AUC ${updated.ensembleMetrics.rocAuc.toFixed(4)}).`);
      renderRoute(false);
    } catch (err) {
      showToast(err.message, true);
      retrainBtn.disabled = false;
    }
  });
}

function renderSimulator() {
  const scenarios = [
    { key: "card-testing", title: "Card-Testing Velocity Burst", desc: "Simulates 4 rapid declined micro-attempts followed by 1 approved breakthrough within 7 minutes. Tests Velocity + Decline-to-Approve ML features." },
    { key: "account-takeover", title: "Off-Hours Account Takeover", desc: "Builds 3 clean baseline payments, then executes a 02:15 UTC INR 24,500 transfer from an unrecognized device and rogue beneficiary." },
    { key: "mule-ring", title: "Coordinated Mule Device Ring (ML + Graph)", desc: "4 distinct accounts share 1 device paying 1 collector beneficiary. Evades simple single-account rules and gets caught by Graph + ML Ensemble!" },
    { key: "structuring", title: "Threshold Smurfing / Structuring (ML-Only)", desc: "3 rapid transfers of INR 9,750–9,920 engineered just below the INR 10,000 floor & 5-attempt limit. Caught purely by ML structuring features!" },
    { key: "legitimate-invoice", title: "Legitimate Repeat Supplier Invoice", desc: "Mature corporate account paying two separate INR 5,500 invoices on its home device. Shows deterministic repeat flag vs. calm ML risk assessment." }
  ];

  view.innerHTML = `
    <header class="page-head">
      <div>
        <h1>Live Attack Simulator &amp; API Sandbox</h1>
        <p class="subtle">Stress-test deterministic rules, ML ensemble detection, and entity graph linkage using realistic adversarial payment sequences.</p>
      </div>
    </header>

    <section class="grid-3">
      ${scenarios.map(s => `<article class="scenario-card">
        <h3>${escape(s.title)}</h3>
        <p>${escape(s.desc)}</p>
        <div class="scenario-actions">
          <button type="button" class="button secondary sm sim-btn" data-scenario="${s.key}" data-ingest="false">Dry-Run Score</button>
          <button type="button" class="button primary sm sim-btn" data-scenario="${s.key}" data-ingest="true">Ingest into Queue</button>
        </div>
      </article>`).join("")}
    </section>

    <section id="sim-output" class="panel pad mt-16 hidden"></section>

    <section class="panel pad mt-16">
      <h2>Production REST API Quick Reference</h2>
      <div class="table-scroll mt-12"><table>
        <thead><tr><th>Method &amp; Endpoint</th><th>Purpose</th></tr></thead>
        <tbody>
          <tr><td class="mono">POST /api/transactions</td><td>Idempotent payment ingestion, rule + ML evaluation, case creation</td></tr>
          <tr><td class="mono">POST /api/transactions/score</td><td>Stateless dry-run scoring returning probability, band &amp; SHAP attributions</td></tr>
          <tr><td class="mono">POST /api/transactions/batch</td><td>Atomic multi-payment batch ingestion (up to 100 transactions)</td></tr>
          <tr><td class="mono">GET /api/cases/{id}/graph</td><td>30-day tripartite Account ↔ Device ↔ Beneficiary network graph</td></tr>
          <tr><td class="mono">GET /api/cases/{id}/audit/verify</td><td>Cryptographic SHA-256 hash chain integrity verification</td></tr>
          <tr><td class="mono">GET /api/ml/status · POST /api/ml/retrain</td><td>Live ML evaluation metrics, ROC/PR curves &amp; analyst-feedback retraining</td></tr>
          <tr><td class="mono">GET /api/system/health · /actuator/health</td><td>Readiness, P50/P95 latency telemetry, heap &amp; storage diagnostics</td></tr>
        </tbody>
      </table></div>
    </section>
  `;

  view.querySelectorAll(".sim-btn").forEach(btn => btn.addEventListener("click", async () => {
    const scenario = btn.dataset.scenario;
    const ingest = btn.dataset.ingest === "true";
    btn.disabled = true;
    try {
      const res = await api("/api/transactions/simulate/" + encodeURIComponent(scenario), { ingest });
      const out = document.querySelector("#sim-output");
      out.classList.remove("hidden");
      out.innerHTML = `
        <div class="case-hero-meta">
          <h2>Simulation Result: ${escape(res.scenario)}</h2>
          ${badge(ingest ? "ESCALATED" : "MONITOR").replace(/Escalated|Monitor/, ingest ? "INGESTED" : "DRY RUN")}
          <span class="panel-sub">${res.count} transactions · ${res.flagged} flagged</span>
        </div>
        <p class="subtle mt-12">${escape(res.description)}</p>
        <div class="table-scroll mt-12"><table>
          <thead><tr><th>Transaction</th><th>Account / Device</th><th>Amount</th><th>ML Score</th><th>Band</th><th>Signals</th><th>Case</th></tr></thead>
          <tbody>${res.results.map(r => `<tr>
            <td class="mono">${escape(r.payment.id)}</td>
            <td class="mono">${escape(r.payment.accountId)}<span class="cell-sub">${escape(r.payment.deviceId)}</span></td>
            <td class="amount">${amount(r.payment.amount)}</td>
            <td>${miniRiskBarSvg(r.mlAssessment.riskScore)}</td>
            <td>${badge(r.mlAssessment.decisionBand)}</td>
            <td>${r.triggers.map(t => `<span class="rule-chip ${escape(t.rule.toLowerCase())}">${name(t.rule)}</span>`).join("") || '<span class="subtle">Clean</span>'}</td>
            <td>${r.caseId && ingest ? `<a class="case-link" href="${caseHref(r.caseId)}">${escape(r.caseId)}</a>` : (r.caseId ? `<span class="mono">${escape(r.caseId)}</span>` : "—")}</td>
          </tr>`).join("")}</tbody>
        </table></div>
      `;
      showToast(`${ingest ? "Ingested" : "Scored"} ${res.count} simulated transactions (${res.flagged} flagged).`);
      if (ingest) refreshSidebarTelemetry();
    } catch (err) {
      showToast(err.message, true);
    } finally {
      btn.disabled = false;
    }
  }));
}

function bindForm(form, submit) {
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const button = form.querySelector("button:not([type]), button[type=submit]");
    const status = form.querySelector(".form-message");
    const payload = Object.fromEntries(new FormData(form));
    status.classList.remove("error");
    status.textContent = "Working…";
    button.disabled = true;
    try {
      await submit(payload, status);
    } catch (error) {
      status.classList.add("error");
      status.textContent = error.message;
    } finally {
      button.disabled = false;
    }
  });
}

// Modal controls
document.querySelector("#new-payment").addEventListener("click", () => {
  paymentForm.querySelector(".form-message").textContent = "";
  scorePreview.classList.add("hidden");
  dialog.showModal();
});
document.querySelector("#close-payment").addEventListener("click", () => dialog.close());
document.querySelector("#quick-sim").addEventListener("click", () => { location.hash = "#simulator"; });

document.querySelector("#fill-example").addEventListener("click", () => {
  const example = {
    id: "DEMO-" + crypto.randomUUID().slice(0, 8).toUpperCase(),
    accountId: "ACC-404", deviceId: "DEV-404", beneficiaryId: "SUPPLIER-404",
    amount: "5500.00", occurredAt: "2026-10-12T14:00:00Z", paymentStatus: "APPROVED"
  };
  for (const [k, v] of Object.entries(example)) paymentForm.elements[k].value = v;
  scorePreview.classList.add("hidden");
});

document.querySelector("#fill-ml-preset").addEventListener("click", () => {
  const example = {
    id: "SMURF-" + crypto.randomUUID().slice(0, 6).toUpperCase(),
    accountId: "ACC-202", deviceId: "DEV-ROGUE-99", beneficiaryId: "PAYEE-ROGUE-99",
    amount: "9890.00", occurredAt: "2026-10-12T02:15:00Z", paymentStatus: "APPROVED"
  };
  for (const [k, v] of Object.entries(example)) paymentForm.elements[k].value = v;
  scorePreview.classList.add("hidden");
});

document.querySelector("#dry-run-score").addEventListener("click", async () => {
  const status = paymentForm.querySelector(".form-message");
  status.classList.remove("error");
  if (!paymentForm.reportValidity()) return;
  const payload = Object.fromEntries(new FormData(paymentForm));
  try {
    const res = await api("/api/transactions/score", { ...payload, amount: Number(payload.amount) });
    const ml = res.mlAssessment;
    scorePreview.classList.remove("hidden");
    scorePreview.innerHTML = `<strong>Dry-Run ML Risk: ${ml.riskScore}/100 (${pct(ml.fraudProbability)})</strong> · ${badge(ml.decisionBand)}
      <br><span class="cell-sub">Sub-models: GBDT ${pct(ml.breakdown.gbdtProbability)}, Logistic ${pct(ml.breakdown.logisticProbability)}, iForest ${pct(ml.breakdown.isolationAnomalyScore)} · Triggers: ${res.triggers.map(t => name(t.rule)).join(", ") || "None"}</span>`;
  } catch (err) {
    status.classList.add("error");
    status.textContent = err.message;
  }
});

bindForm(paymentForm, async (payload, status) => {
  const result = await api("/api/transactions", { ...payload, amount: Number(payload.amount) });
  if (result.caseId) {
    dialog.close();
    paymentForm.reset();
    showToast(`Case ${result.caseId} ready (ML Risk ${result.mlAssessment?.riskScore ?? "—"}/100).`);
    if (location.hash === caseHref(result.caseId)) renderRoute();
    else location.hash = caseHref(result.caseId);
  } else {
    status.textContent = result.duplicate
      ? "Payment already recorded (idempotent replay). No alert matched."
      : `Clean payment recorded (ML Risk ${result.mlAssessment?.riskScore ?? 0}/100 · ${name(result.mlAssessment?.decisionBand || "AUTO_APPROVE")}).`;
    refreshSidebarTelemetry();
  }
});

// Search, theme, analyst profile
let searchTimer = null;
globalSearch.addEventListener("input", () => {
  filters.q = globalSearch.value;
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => {
    const route = parseRoute();
    if (route.page === "queue" || route.page === "analytics") {
      renderRoute(false);
    }
  }, 180);
});
globalSearch.addEventListener("keydown", e => {
  if (e.key === "Enter" && parseRoute().page !== "queue" && parseRoute().page !== "analytics") {
    location.hash = "#queue";
  }
});

const savedTheme = localStorage.getItem("fraudshield_theme");
if (savedTheme === "dark") document.documentElement.dataset.theme = "dark";
document.querySelector("#theme-toggle").addEventListener("click", () => {
  const next = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  if (next === "dark") document.documentElement.dataset.theme = "dark";
  else delete document.documentElement.dataset.theme;
  localStorage.setItem("fraudshield_theme", next);
});

const savedAnalyst = localStorage.getItem("fraudshield_analyst");
if (savedAnalyst) analystSelect.value = savedAnalyst;
analystSelect.addEventListener("change", () => {
  localStorage.setItem("fraudshield_analyst", analystSelect.value);
});

window.addEventListener("hashchange", () => renderRoute());
document.querySelector(".skip").addEventListener("click", event => {
  event.preventDefault();
  document.querySelector("#main").focus();
});

renderRoute();
