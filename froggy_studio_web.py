#!/usr/bin/env python3
"""
Offline standalone HTML5 Mobile Touch Studio generator for froggy-geo-studio.
Zero external CDN dependencies — works 100% offline inside Chrome on Pixel 11 Pro
via /mnt/shared/froggy-geo-studio.html (Android Downloads) or localhost port forwarding.

License: GPL-3.0-or-later
"""

from __future__ import annotations

import json
from typing import Any, Dict


def build_studio_html(initial_state: Dict[str, Any]) -> str:
    # Escape closing script tags defensively inside embedded JSON
    safe_json = json.dumps(initial_state, ensure_ascii=True).replace("</", "<\\/")
    return _HTML_TEMPLATE.replace("__INITIAL_STATE_JSON__", safe_json)


_HTML_TEMPLATE = r"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
<title>Froggy Geo Studio // Geometric Ornamental Optimizer</title>
<style>
  :root {
    --bg: #050b08;
    --panel: #0a1510;
    --panel2: #0f1f18;
    --border: #1a3829;
    --green: #2ceaa3;
    --cyan: #38f2ff;
    --amber: #ffd166;
    --crimson: #ff5964;
    --violet: #c77dff;
    --text: #e3f9ee;
    --muted: #7ba690;
  }
  * { box-sizing: border-box; margin: 0; padding: 0; }
  body {
    background: var(--bg);
    color: var(--text);
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 13px;
    line-height: 1.4;
    min-height: 100vh;
    padding-bottom: 36px;
  }
  header {
    background: var(--panel);
    border-bottom: 1px solid var(--border);
    padding: 10px 14px;
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    position: sticky;
    top: 0;
    z-index: 20;
  }
  .brand {
    font-weight: 800;
    color: var(--green);
    letter-spacing: 0.04em;
    font-size: 14px;
  }
  .brand span { color: var(--muted); font-weight: 400; font-size: 11px; }
  .shell {
    max-width: 1180px;
    margin: 0 auto;
    padding: 12px;
    display: grid;
    grid-template-columns: minmax(0, 1.25fr) minmax(300px, 0.95fr);
    gap: 12px;
  }
  @media (max-width: 860px) {
    .shell { grid-template-columns: 1fr; padding: 8px; }
  }
  .card {
    background: var(--panel);
    border: 1px solid var(--border);
    border-radius: 8px;
    overflow: hidden;
  }
  .card-h {
    background: var(--panel2);
    border-bottom: 1px solid var(--border);
    padding: 8px 12px;
    font-weight: 700;
    font-size: 12px;
    color: var(--cyan);
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }
  .card-b { padding: 10px 12px; }
  .canvas-wrap {
    position: relative;
    width: 100%;
    background: #040907;
    border-radius: 6px;
    overflow: hidden;
    border: 1px solid var(--border);
    touch-action: none;
  }
  canvas {
    display: block;
    width: 100%;
    height: auto;
    cursor: crosshair;
  }
  .row { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin-bottom: 8px; }
  .row:last-child { margin-bottom: 0; }
  button, select, input[type="text"], input[type="number"] {
    background: var(--panel2);
    color: var(--text);
    border: 1px solid var(--border);
    border-radius: 5px;
    padding: 6px 9px;
    font-family: inherit;
    font-size: 12px;
  }
  button { cursor: pointer; font-weight: 700; transition: border-color 0.15s, background 0.15s; }
  button:hover { border-color: var(--green); }
  button.primary { background: rgba(44, 234, 163, 0.16); border-color: var(--green); color: var(--green); }
  button.active { background: rgba(56, 242, 255, 0.16); border-color: var(--cyan); color: var(--cyan); }
  button.warn { border-color: var(--amber); color: var(--amber); }
  button.danger { border-color: var(--crimson); color: var(--crimson); }
  label.pill {
    display: inline-flex; align-items: center; gap: 5px;
    font-size: 11px; color: var(--muted);
    background: var(--panel2); border: 1px solid var(--border);
    padding: 4px 8px; border-radius: 5px;
  }
  input[type="range"] { accent-color: var(--green); width: 92px; }
  .metrics {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 6px;
    margin-bottom: 10px;
  }
  .kpi {
    background: var(--panel2);
    border: 1px solid var(--border);
    border-radius: 6px;
    padding: 7px 8px;
  }
  .kpi .k { font-size: 10px; color: var(--muted); text-transform: uppercase; }
  .kpi .v { font-size: 15px; font-weight: 800; color: var(--green); margin-top: 2px; }
  .kpi .v.amber { color: var(--amber); }
  .kpi .v.cyan { color: var(--cyan); }
  .step-box {
    background: #07120d;
    border: 1px solid var(--cyan);
    border-radius: 6px;
    padding: 9px 10px;
    margin-bottom: 10px;
  }
  .step-head { font-weight: 800; color: var(--cyan); margin-bottom: 4px; font-size: 13px; }
  .step-meta { color: var(--text); font-size: 12px; }
  .badges { display: flex; flex-wrap: wrap; gap: 5px; margin-top: 6px; }
  .badge {
    font-size: 10px; font-weight: 700; padding: 2px 6px; border-radius: 3px;
    border: 1px solid var(--green); color: var(--green); background: rgba(44,234,163,0.1);
  }
  .badge.amber { border-color: var(--amber); color: var(--amber); background: rgba(255,209,102,0.1); }
  .badge.violet { border-color: var(--violet); color: var(--violet); background: rgba(199,125,255,0.12); }
  .badge.crimson { border-color: var(--crimson); color: var(--crimson); background: rgba(255,89,100,0.12); }
  .cat-list {
    max-height: 230px;
    overflow-y: auto;
    border: 1px solid var(--border);
    border-radius: 6px;
    background: #060e0a;
  }
  .cat-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 6px 8px;
    border-bottom: 1px solid rgba(26,56,41,0.55);
    gap: 6px;
  }
  .cat-row:last-child { border-bottom: none; }
  .cat-name { font-weight: 700; color: var(--text); font-size: 12px; }
  .cat-sub { font-size: 10px; color: var(--muted); }
  .qty-ctrl { display: inline-flex; align-items: center; gap: 4px; }
  .qty-ctrl button { padding: 2px 8px; font-size: 12px; }
  .qty-val { min-width: 22px; text-align: center; font-weight: 800; color: var(--green); }
  .move-log {
    max-height: 190px;
    overflow-y: auto;
    border: 1px solid var(--border);
    border-radius: 6px;
    background: #060e0a;
  }
  .move-item {
    padding: 6px 8px;
    border-bottom: 1px solid rgba(26,56,41,0.5);
    cursor: pointer;
    font-size: 11px;
  }
  .move-item.cur { background: rgba(56, 242, 255, 0.14); border-left: 3px solid var(--cyan); }
  .hint { font-size: 11px; color: var(--muted); margin-top: 5px; }
  input[type="file"] { display: none; }
  .live-card { grid-column: 1 / -1; border-color: var(--green); }
  .live-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 8px; margin-bottom: 8px; }
  .field label { display: block; font-size: 11px; color: var(--muted); margin-bottom: 3px; }
  .field input { width: 100%; font-size: 16px; padding: 9px 10px; }
  .big-btn { font-size: 14px; padding: 11px 14px; border-radius: 6px; }
  .status-msg { font-size: 12px; padding: 7px 10px; border-radius: 5px; background: #07120d; border: 1px solid var(--border); margin-top: 6px; color: var(--text); }
  .dot-on { color: var(--green); font-weight: 800; }
  .dot-off { color: var(--amber); font-weight: 800; }
</style>
</head>
<body>
<header>
  <div class="brand">FROGGY GEO STUDIO <span>// Pixel 11 Pro Offline Touch Optimizer</span></div>
  <div class="row" style="margin:0;">
    <button onclick="document.getElementById('bgFile').click()">Load Island Screenshot</button>
    <input id="bgFile" type="file" accept="image/*">
    <button onclick="document.getElementById('planFile').click()">Import JSON</button>
    <input id="planFile" type="file" accept="application/json,.json">
    <button class="primary" onclick="exportPlanJson()">Export Plan JSON</button>
  </div>
</header>

<main class="shell">
  <!-- TOP FULL-WIDTH: LIVE PIXEL 11 PRO 1-TAP AUTOPILOT CONTROL CENTER -->
  <section class="card live-card" id="liveAutopilotCard">
    <div class="card-h">
      <span>LIVE PIXEL AUTOPILOT // AUTO-OPEN FROGGY'S WORLD &amp; PLACE OWNED ITEMS</span>
      <span id="adbPill" class="dot-off">&#9679; Checking connection...</span>
    </div>
    <div class="card-b" id="liveOfflineMsg" style="display:none;color:var(--muted);">
      Opened as an offline file. To enable 1-tap auto-open &amp; placement, run <code>froggy studio</code> in Terminal and open <strong>http://localhost:8765</strong> in Chrome.
    </div>
    <div class="card-b" id="liveControls">
      <div class="row">
        <button id="btnInstallAdb" class="warn big-btn" style="display:none;" onclick="installAdbNow()">1-Tap Install ADB</button>
        <button class="big-btn" onclick="autoConnectAdb()">Auto-Connect Phone</button>
        <button id="btnTogglePair" class="active big-btn" onclick="togglePairBox()">1-Time Pair Setup</button>
      </div>

      <div id="pairBox" style="background:#07120d;border:1px solid var(--border);border-radius:6px;padding:10px;margin:8px 0;">
        <div style="font-size:12px;color:var(--cyan);font-weight:700;margin-bottom:6px;">
          Simple 1-Time Pair (No QR Codes Needed!):
        </div>
        <div style="font-size:11px;color:var(--muted);margin-bottom:8px;line-height:1.5;">
          1. Put <strong>Settings &rarr; Developer options &rarr; Wireless debugging</strong> on top &amp; <strong>Chrome</strong> on bottom in Split Screen.<br>
          2. Tap <strong>Pair device with pairing code</strong> on top.<br>
          3. Enter the numbers from that popup below &amp; tap <strong>Pair &amp; Connect Now</strong>.
        </div>
        <div class="live-grid">
          <div class="field">
            <label for="pairIp">Wi-Fi IP (from popup)</label>
            <input id="pairIp" type="text" inputmode="decimal" placeholder="192.168.1.42">
          </div>
          <div class="field">
            <label for="pairPort">Popup Port (5 digits)</label>
            <input id="pairPort" type="tel" inputmode="numeric" pattern="[0-9]*" placeholder="e.g. 37841">
          </div>
          <div class="field">
            <label for="pairCode">6-Digit Pairing Code</label>
            <input id="pairCode" type="tel" inputmode="numeric" pattern="[0-9]*" placeholder="e.g. 654321">
          </div>
        </div>
        <button class="primary big-btn" style="width:100%;" onclick="pairAndConnectNow()">Pair &amp; Connect Now</button>
      </div>

      <div class="row" style="margin-top:8px;">
        <select id="autoModeSel" style="font-size:14px;padding:9px;">
          <option value="auto">Mode: Island + Owned Bag</option>
          <option value="drawer">Mode: Owned Bag Only</option>
          <option value="island">Mode: Rearrange Island Only</option>
        </select>
        <input id="autoCount" type="tel" inputmode="numeric" pattern="[0-9]*" placeholder="Items: Auto" style="width:110px;font-size:14px;padding:9px;">
        <label class="pill"><input id="autoSkipLaunch" type="checkbox"> Game already open</label>
      </div>
      <div class="row" style="margin-top:6px;">
        <button class="big-btn" style="flex:1;" onclick="runLiveAutopilot(true)">Scan Owned Items (Preview)</button>
        <button class="primary big-btn" style="flex:1.4;" onclick="runLiveAutopilot(false)">&#9654; Auto-Open Froggy's World &amp; Place Pattern</button>
      </div>
      <div class="status-msg" id="liveStatusMsg">Ready. Connect once above, choose a geometric pattern below, then tap Auto-Open &amp; Place. (Swipe Home anytime to stop immediately.)</div>
    </div>
  </section>

  <!-- LEFT: INTERACTIVE ISOMETRIC CANVAS + STEP PLAYER -->
  <section class="card">
    <div class="card-h">
      <span>ISOMETRIC BLUEPRINT &amp; SCREENSHOT OVERLAY</span>
      <span id="calibInfo" style="color:var(--muted);font-weight:400;">Pixel 11 Pro (1344x2992)</span>
    </div>
    <div class="card-b">
      <div class="row">
        <button id="modeInspect" class="active" onclick="setTouchMode('inspect')">Inspect</button>
        <button id="modeMark" onclick="setTouchMode('mark')">Tap-to-Mark Item</button>
        <button id="modeHouse" onclick="setTouchMode('house')">Tap Mushroom House</button>
        <button id="modeStash" class="warn" onclick="setTouchMode('stash')">Tap Stash Hazard</button>
        <button id="modeOrigin" onclick="setTouchMode('origin')">Tap Island Center</button>
      </div>
      <div class="row">
        <label class="pill">BG Opacity <input id="bgAlpha" type="range" min="0" max="100" value="72" oninput="draw()"></label>
        <label class="pill">Scale <input id="isoScale" type="range" min="60" max="140" value="100" oninput="updateScale(this.value)"></label>
        <label class="pill"><input id="showArrows" type="checkbox" checked onchange="draw()"> All Paths</label>
        <label class="pill"><input id="showStart" type="checkbox" checked onchange="draw()"> Current Spots</label>
      </div>
      <div class="canvas-wrap">
        <canvas id="islandCanvas" width="900" height="1060"></canvas>
      </div>
      <div class="hint" id="touchHint">Tip: Load a Froggy's World screenshot, tap Mushroom House &amp; Stash to align, then step through seed-safe drag arrows.</div>
    </div>
  </section>

  <!-- RIGHT: PATTERN CONTROLS, STEP PLAYER, CATALOG -->
  <section style="display:flex;flex-direction:column;gap:12px;">
    <div class="card">
      <div class="card-h">
        <span>PATTERN OPTIMIZER</span>
        <span id="seedSafeBadge" class="badge">0 SEEDS REVERTED</span>
      </div>
      <div class="card-b">
        <div class="row">
          <select id="patternSel" onchange="recompute()">
            <option value="concentric">Concentric Rings / Mandala</option>
            <option value="phyllotaxis">Golden-Angle Phyllotaxis Spiral</option>
            <option value="hex-lattice">60-deg Hexagonal Bravais Lattice</option>
            <option value="diamond-grid">Isometric Courtyard Grid</option>
            <option value="star-rose">N-Pointed Star / Rhodonea Rose</option>
            <option value="heart">Parametric Heart Curve</option>
            <option value="themed-zones">Themed 4-Zone Island Meta</option>
          </select>
          <select id="planeSel" onchange="recompute()">
            <option value="island">True Isometric Plane</option>
            <option value="screen">2D Screen Symmetry</option>
          </select>
          <label class="pill">Sym <input id="symRange" type="range" min="3" max="10" value="6" oninput="document.getElementById('symVal').textContent=this.value;recompute()"><strong id="symVal">6</strong></label>
        </div>
        <div class="row">
          <button class="primary" onclick="recompute()">Re-Optimize</button>
          <button onclick="loadPreset('demo')">Demo 24</button>
          <button onclick="loadPreset('moon')">Moon Mandala</button>
          <button onclick="loadPreset('orchard')">Orchard Star</button>
          <button class="danger" onclick="clearItems()">Clear</button>
        </div>
        <div class="metrics">
          <div class="kpi"><div class="k">Safe Drags</div><div class="v cyan" id="kpiMoves">0</div></div>
          <div class="kpi"><div class="k">Drag Saved</div><div class="v" id="kpiSaved">0%</div></div>
          <div class="kpi"><div class="k">Cycles / Stash</div><div class="v amber" id="kpiSafety">0 / 0</div></div>
        </div>

        <div class="step-box">
          <div class="step-head" id="stepTitle">Step 0 / 0 — Overview</div>
          <div class="step-meta" id="stepDesc">Select a pattern or tap items on your screenshot to generate a collision-free drag sequence.</div>
          <div class="badges" id="stepBadges"></div>
          <div class="row" style="margin-top:8px;margin-bottom:0;">
            <button onclick="stepTo(0)">Overview</button>
            <button onclick="stepDelta(-1)">&larr; Prev</button>
            <button class="primary" onclick="stepDelta(1)">Next &rarr;</button>
            <button id="playBtn" onclick="toggleAutoPlay()">Auto Play</button>
          </div>
        </div>

        <div class="move-log" id="moveLog"></div>
      </div>
    </div>

    <div class="card">
      <div class="card-h">
        <span>ORNAMENTALS &amp; FLORA (<span id="itemCountLbl">0</span>)</span>
        <span style="color:var(--muted);font-weight:400;">Tap-mark active: <strong id="activeMarkName" style="color:var(--green);">Moonflower</strong></span>
      </div>
      <div class="card-b">
        <div class="row">
          <input id="catSearch" type="text" placeholder="Search 64 Froggy's World items..." style="flex:1;" oninput="renderCatalog()">
          <select id="poolFilter" onchange="renderCatalog()">
            <option value="">All Pools</option>
            <option value="day">Day (Sun)</option>
            <option value="night">Night (Moon)</option>
            <option value="rain">Rain</option>
            <option value="snow">Snow</option>
            <option value="sparkle">Sparkle</option>
          </select>
        </div>
        <div class="cat-list" id="catList"></div>
      </div>
    </div>
  </section>
</main>

<script>
const INITIAL = __INITIAL_STATE_JSON__;
const GOLDEN_ANGLE = 2 * Math.PI / (((1 + Math.sqrt(5)) / 2) ** 2);
const COLOR_HEX = {
  ivory: '#f3f6f4', gold: '#ffd166', amber: '#ff9f1c', crimson: '#ff5964',
  violet: '#c77dff', cyan: '#38f2ff', emerald: '#2ceaa3', wood: '#d49a6a', stone: '#9db4ab'
};

const catalogById = {};
(INITIAL.catalog || []).forEach(it => { catalogById[it.id] = it; });

const state = {
  profile: {
    name: 'pixel-11-pro', width: 1344, height: 2992,
    cx: 672, cy: 1360, sx: 450, sy: 225,
    top_header_y: 260, bottom_drawer_y: 2240,
    island_radius: 0.94, island_exponent: 2.4,
    house: { u: -0.18, v: -0.18, r: 0.23 },
    stash: { u: 0.62, v: -0.32, r: 0.14, buffer: 0.06 }
  },
  baseSx: 450, baseSy: 225,
  items: [], // {uid, item_id, placed, u, v}
  plan: null,
  touchMode: 'inspect',
  activeItemId: 'moonflower',
  stepIdx: 0, // 0 = overview, 1..M = move index
  bgImage: null,
  autoTimer: null,
  animPhase: 0
};

function isoToScreen(u, v) {
  const p = state.profile;
  return [p.cx + (u - v) * p.sx, p.cy + (u + v) * p.sy];
}
function screenToIso(x, y) {
  const p = state.profile;
  const dx = (x - p.cx) / p.sx;
  const dy = (y - p.cy) / p.sy;
  return [0.5 * (dx + dy), 0.5 * (dy - dx)];
}
function superNorm(u, v) {
  const e = state.profile.island_exponent || 2.4;
  return Math.pow(Math.pow(Math.abs(u), e) + Math.pow(Math.abs(v), e), 1 / e);
}
function clampIsland(u, v, r = 0, pad = 0.008) {
  const lim = Math.max(0.05, state.profile.island_radius - r - pad);
  const n = superNorm(u, v);
  return n > lim && n > 1e-9 ? [u * lim / n, v * lim / n] : [u, v];
}
function isValidSpot(u, v, r = 0, margin = 0.008) {
  const p = state.profile;
  if (superNorm(u, v) > p.island_radius - r - margin) return false;
  if (Math.hypot(u - p.house.u, v - p.house.v) < p.house.r + r + margin) return false;
  if (Math.hypot(u - p.stash.u, v - p.stash.v) < p.stash.r + p.stash.buffer + r + margin) return false;
  return true;
}
function inDrawer(u, v) {
  return isoToScreen(u, v)[1] >= state.profile.bottom_drawer_y;
}
function ptSegDist(px, py, ax, ay, bx, by) {
  const vx = bx - ax, vy = by - ay;
  const l2 = vx * vx + vy * vy;
  if (l2 < 1e-12) return Math.hypot(px - ax, py - ay);
  const t = Math.max(0, Math.min(1, ((px - ax) * vx + (py - ay) * vy) / l2));
  return Math.hypot(px - (ax + t * vx), py - (ay + t * vy));
}
function routeStash(a, b, r) {
  const st = state.profile.stash;
  const safeR = st.r + st.buffer + r + 0.015;
  if (ptSegDist(st.u, st.v, a[0], a[1], b[0], b[1]) >= safeR) return { pts: [a, b], detour: false };
  const dx = b[0] - a[0], dy = b[1] - a[1], len = Math.hypot(dx, dy);
  if (len < 1e-6) return { pts: [a, b], detour: false };
  const nx = -dy / len, ny = dx / len;
  for (const off of [safeR + 0.06, safeR + 0.12, safeR + 0.2]) {
    let best = null, bestL = 1e9;
    for (const sgn of [1, -1]) {
      const w = clampIsland(st.u + sgn * nx * off, st.v + sgn * ny * off, r, 0.01);
      const d1 = ptSegDist(st.u, st.v, a[0], a[1], w[0], w[1]);
      const d2 = ptSegDist(st.u, st.v, w[0], w[1], b[0], b[1]);
      if (Math.min(d1, d2) >= safeR) {
        const L = Math.hypot(w[0] - a[0], w[1] - a[1]) + Math.hypot(b[0] - w[0], b[1] - w[1]);
        if (L < bestL) { bestL = L; best = [a, w, b]; }
      }
    }
    if (best) return { pts: best, detour: true };
  }
  const angA = Math.atan2(a[1] - st.v, a[0] - st.u);
  const angB = Math.atan2(b[1] - st.v, b[0] - st.u);
  const arcR = (safeR + 0.014) / Math.cos(14 * Math.PI / 180);
  const dA = Math.hypot(a[0] - st.u, a[1] - st.v), dB = Math.hypot(b[0] - st.u, b[1] - st.v);
  let bestArc = null, bestScore = 1e9;
  for (const dir of [1, -1]) {
    let diff = ((angB - angA) % (2 * Math.PI) + 2 * Math.PI) % (2 * Math.PI);
    if (dir < 0) diff -= 2 * Math.PI;
    const steps = Math.max(2, Math.ceil(Math.abs(diff) / (28 * Math.PI / 180)));
    const pts = [a];
    if (dA < arcR + 0.01) pts.push([st.u + arcR * Math.cos(angA), st.v + arcR * Math.sin(angA)]);
    for (let s = 1; s < steps; s++) {
      const th = angA + diff * (s / steps);
      pts.push([st.u + arcR * Math.cos(th), st.v + arcR * Math.sin(th)]);
    }
    if (dB < arcR + 0.01) pts.push([st.u + arcR * Math.cos(angB), st.v + arcR * Math.sin(angB)]);
    pts.push(b);
    let score = 0;
    for (let k = 0; k < pts.length - 1; k++) score += Math.hypot(pts[k + 1][0] - pts[k][0], pts[k + 1][1] - pts[k][1]);
    for (let k = 1; k < pts.length - 1; k++) score += Math.hypot(pts[k][0], pts[k][1]) * 0.25;
    if (score < bestScore) { bestScore = score; bestArc = pts; }
  }
  return { pts: bestArc, detour: true };
}

function planeToIso(a, b, plane) {
  if (plane !== 'screen') return [a, b];
  const p = state.profile;
  const radPx = Math.min(p.sx, p.sy * 1.55) * 0.86;
  return screenToIso(p.cx + a * radPx, p.cy + b * radPx);
}

function relaxCoords(coords, anchors, radii, margin = 0.012, maxIters = 360) {
  const n = coords.length;
  const pts = coords.map(c => [c[0], c[1]]);
  const p = state.profile;
  for (let it = 0; it < maxIters; it++) {
    const spring = it < maxIters * 0.55 ? 0.14 * (1 - it / (maxIters * 0.55)) : 0;
    let maxV = 0;
    if (spring > 0) {
      for (let i = 0; i < n; i++) {
        pts[i][0] += (anchors[i][0] - pts[i][0]) * spring;
        pts[i][1] += (anchors[i][1] - pts[i][1]) * spring;
      }
    }
    for (let i = 0; i < n; i++) {
      for (let j = i + 1; j < n; j++) {
        const dx = pts[j][0] - pts[i][0], dy = pts[j][1] - pts[i][1];
        const d = Math.hypot(dx, dy);
        const minD = radii[i] + radii[j] + margin;
        if (d < minD) {
          const ov = minD - d;
          if (ov > maxV) maxV = ov;
          const ang = ((i * 37 + j * 17 + it) % 360) * Math.PI / 180;
          const ux = d < 1e-9 ? Math.cos(ang) : dx / d;
          const uy = d < 1e-9 ? Math.sin(ang) : dy / d;
          const push = ov * 0.54;
          pts[i][0] -= ux * push; pts[i][1] -= uy * push;
          pts[j][0] += ux * push; pts[j][1] += uy * push;
        }
      }
    }
    const obsList = [
      { u: p.house.u, v: p.house.v, r: p.house.r },
      { u: p.stash.u, v: p.stash.v, r: p.stash.r + p.stash.buffer }
    ];
    for (let i = 0; i < n; i++) {
      const ri = radii[i];
      for (const ob of obsList) {
        const dx = pts[i][0] - ob.u, dy = pts[i][1] - ob.v;
        const d = Math.hypot(dx, dy), minD = ob.r + ri + margin;
        if (d < minD) {
          maxV = Math.max(maxV, minD - d);
          const ang = (i * GOLDEN_ANGLE) % (2 * Math.PI);
          const ux = d < 1e-9 ? Math.cos(ang) : dx / d;
          const uy = d < 1e-9 ? Math.sin(ang) : dy / d;
          pts[i][0] = ob.u + ux * (minD + 0.001);
          pts[i][1] = ob.v + uy * (minD + 0.001);
        }
      }
      const c = clampIsland(pts[i][0], pts[i][1], ri, Math.max(0.008, margin * 0.75));
      pts[i][0] = c[0]; pts[i][1] = c[1];
    }
    if (maxV < 1e-4 && spring === 0) break;
  }
  return pts;
}

function hungarianMinCost(mat) {
  const n = mat.length;
  if (!n) return [];
  let minVal = Infinity;
  for (let i = 0; i < n; i++) for (let j = 0; j < n; j++) if (mat[i][j] < minVal) minVal = mat[i][j];
  const shift = minVal < 0 ? -minVal : 0;
  const u = new Array(n + 1).fill(0), v = new Array(n + 1).fill(0);
  const p = new Array(n + 1).fill(0), way = new Array(n + 1).fill(0);
  const eps = 1e-9;
  for (let i = 1; i <= n; i++) {
    p[0] = i;
    let j0 = 0;
    const minv = new Array(n + 1).fill(Infinity);
    const used = new Array(n + 1).fill(false);
    while (true) {
      used[j0] = true;
      const i0 = p[j0];
      let delta = Infinity, j1 = 0;
      for (let j = 1; j <= n; j++) {
        if (!used[j]) {
          const cur = (mat[i0 - 1][j - 1] + shift) - u[i0] - v[j];
          if (cur + eps < minv[j]) { minv[j] = cur; way[j] = j0; }
          if (minv[j] + eps < delta) { delta = minv[j]; j1 = j; }
        }
      }
      if (Math.abs(delta) > eps) {
        for (let j = 0; j <= n; j++) {
          if (used[j]) { u[p[j]] += delta; v[j] -= delta; }
          else { minv[j] -= delta; }
        }
      }
      j0 = j1;
      if (p[j0] === 0) break;
    }
    while (true) {
      const j1 = way[j0];
      p[j0] = p[j1];
      j0 = j1;
      if (j0 === 0) break;
    }
  }
  const ans = new Array(n).fill(0);
  for (let j = 1; j <= n; j++) if (p[j] > 0) ans[p[j] - 1] = j - 1;
  return ans;
}

function generatePatternSlotsJS(catItems, pattern, sym, plane) {
  const n = catItems.length;
  const slots = [];
  if (!n) return slots;
  const sorted = [...catItems].sort((a, b) => a.height_tier - b.height_tier || a.footprint_radius - b.footprint_radius);

  if (pattern === 'phyllotaxis') {
    let sc = 0.145, k = 1;
    while (slots.length < n && k < 1000) {
      const it = sorted[slots.length];
      const r = sc * Math.sqrt(k);
      if (r > 0.87) { sc *= 0.9; k = 1; slots.length = 0; continue; }
      const th = k * GOLDEN_ANGLE + sym * 0.21;
      k++;
      const [u, v] = planeToIso(r * Math.cos(th), r * Math.sin(th), plane);
      if (!isValidSpot(u, v, it.footprint_radius, 0.008)) continue;
      if (slots.some(s => Math.hypot(u - s.u, v - s.v) < (it.footprint_radius + s.r_hint) * 0.86)) continue;
      slots.push({ slot_id: slots.length, u, v, au: u, av: v, tier: it.height_tier, cat: it.category, col: it.color_family, zone: 'Spiral Arm ' + ((slots.length % sym) + 1), r_hint: it.footprint_radius });
    }
  } else if (pattern === 'hex-lattice' || pattern === 'diamond-grid') {
    const avgR = catItems.reduce((s, x) => s + x.footprint_radius, 0) / n;
    let pitch = Math.max(0.32, avgR * 3.3), nodes = [];
    const rot = pattern === 'hex-lattice' ? (sym % 6) * Math.PI / 18 : 0;
    while (pitch >= Math.max(0.115, avgR * 1.9)) {
      nodes = [];
      const span = Math.ceil(1.2 / pitch) + 1;
      for (let q = -span; q <= span; q++) {
        for (let s = -span; s <= span; s++) {
          const ax = pattern === 'hex-lattice' ? pitch * (q + 0.5 * s) : q * pitch;
          const ay = pattern === 'hex-lattice' ? pitch * (Math.sqrt(3) * 0.5 * s) : s * pitch;
          const rx = ax * Math.cos(rot) - ay * Math.sin(rot);
          const ry = ax * Math.sin(rot) + ay * Math.cos(rot);
          const [u, v] = planeToIso(rx, ry, plane);
          if (isValidSpot(u, v, avgR * 0.9, 0.008)) nodes.push([u, v, q, s]);
        }
      }
      if (nodes.length >= n) break;
      pitch *= 0.92;
    }
    nodes.sort((a, b) => (Math.hypot(a[0], a[1]) - Math.hypot(b[0], b[1])));
    for (let i = 0; i < n; i++) {
      const it = sorted[i];
      const nd = nodes[i] || [0.4 * Math.cos(i * GOLDEN_ANGLE), 0.4 * Math.sin(i * GOLDEN_ANGLE), 1, 1];
      slots.push({ slot_id: i, u: nd[0], v: nd[1], au: nd[0], av: nd[1], tier: it.height_tier, cat: it.category, col: it.color_family, zone: (nd[2] === 0 || nd[3] === 0) ? 'Main Axis' : 'Lattice Cell', r_hint: it.footprint_radius });
    }
  } else if (pattern === 'star-rose') {
    const k = Math.max(3, Math.min(10, sym));
    const pts = [];
    for (let p = 0; p < k; p++) {
      const th = 2 * Math.PI * p / k - Math.PI / 2;
      const [u, v] = planeToIso(0.74 * Math.cos(th), 0.74 * Math.sin(th), plane);
      if (isValidSpot(u, v, 0.06, 0.008)) pts.push([u, v, 'Star Apex ' + (p + 1)]);
    }
    const dense = 200, rose = [];
    for (let s = 0; s < dense; s++) {
      const th = 2 * Math.PI * s / dense - Math.PI / 2;
      const r = 0.24 + 0.52 * Math.abs(Math.cos(0.5 * k * th));
      const [u, v] = planeToIso(r * Math.cos(th), r * Math.sin(th), plane);
      if (isValidSpot(u, v, 0.055, 0.008)) rose.push([u, v, 'Rose Petal']);
    }
    const need = Math.max(0, n - pts.length);
    for (let j = 0; j < need; j++) {
      const idx = rose.length ? Math.round(j * (rose.length - 1) / Math.max(1, need - 1)) : 0;
      if (rose[idx]) pts.push(rose[idx]);
    }
    for (let i = 0; i < n; i++) {
      const it = sorted[i];
      const pt = pts[i] || [0.45 * Math.cos(i * GOLDEN_ANGLE), 0.45 * Math.sin(i * GOLDEN_ANGLE), 'Star Accent'];
      slots.push({ slot_id: i, u: pt[0], v: pt[1], au: pt[0], av: pt[1], tier: it.height_tier, cat: it.category, col: it.color_family, zone: pt[2], r_hint: it.footprint_radius });
    }
  } else if (pattern === 'heart') {
    const shells = n > 14 ? [0.85, 0.56] : [0.80];
    const pts = [];
    shells.forEach((sc, si) => {
      const cnt = si === shells.length - 1 ? n - pts.length : Math.round(n * 0.62);
      const valid = [];
      for (let i = 0; i < 240; i++) {
        const t = 2 * Math.PI * i / 240;
        const hx = 16 * Math.pow(Math.sin(t), 3) / 17.5 * sc;
        const hy = (-(13 * Math.cos(t) - 5 * Math.cos(2 * t) - 2 * Math.cos(3 * t) - Math.cos(4 * t)) + 2.2) / 17.5 * sc;
        const uv = plane === 'island'
          ? [hx * Math.SQRT1_2 + hy * Math.SQRT1_2 + 0.04, -hx * Math.SQRT1_2 + hy * Math.SQRT1_2 + 0.04]
          : planeToIso(hx, hy, 'screen');
        if (isValidSpot(uv[0], uv[1], 0.055, 0.008)) valid.push(uv);
      }
      for (let j = 0; j < cnt; j++) {
        const idx = valid.length ? Math.floor((j + 0.5) * valid.length / cnt) : 0;
        const p = valid[Math.min(idx, valid.length - 1)] || [0.3, 0.3];
        pts.push([p[0], p[1], 'Heart Shell ' + (si + 1)]);
      }
    });
    for (let i = 0; i < n; i++) {
      const it = sorted[i];
      slots.push({ slot_id: i, u: pts[i][0], v: pts[i][1], au: pts[i][0], av: pts[i][1], tier: it.height_tier, cat: it.category, col: it.color_family, zone: pts[i][2], r_hint: it.footprint_radius });
    }
  } else if (pattern === 'themed-zones') {
    const zAnchors = {
      'NE Orchard & Park': [0.22, -0.52],
      'SW Moon Garden': [-0.46, 0.44],
      'NW Guardian Shrine': [-0.52, -0.34],
      'SE Lantern Walk': [0.42, 0.42]
    };
    const zCounters = { 'NE Orchard & Park': 0, 'SW Moon Garden': 0, 'NW Guardian Shrine': 0, 'SE Lantern Walk': 0 };
    for (let i = 0; i < n; i++) {
      const it = sorted[i];
      let z = 'SE Lantern Walk';
      if (it.category === 'tree' || it.category === 'recreation') z = 'NE Orchard & Park';
      else if (it.category === 'nocturnal_flora') z = 'SW Moon Garden';
      else if (it.category === 'statue' || it.category === 'day_flora' || it.category === 'snow_flora') z = 'NW Guardian Shrine';
      const k = zCounters[z]++;
      const [cu, cv] = zAnchors[z];
      const r = 0.11 * Math.sqrt(k + 1), th = k * GOLDEN_ANGLE;
      const [u, v] = clampIsland(cu + r * Math.cos(th), cv + r * Math.sin(th), it.footprint_radius, 0.01);
      slots.push({ slot_id: i, u, v, au: u, av: v, tier: it.height_tier, cat: it.category, col: it.color_family, zone: z, r_hint: it.footprint_radius });
    }
  } else {
    // Concentric rings
    const radii = [0.25, 0.44, 0.63, 0.80];
    let idx = 0, rIdx = 0;
    while (idx < n) {
      const r = radii[Math.min(rIdx, radii.length - 1)];
      const cap = rIdx === 3 ? n - idx : Math.max(sym, Math.min(n - idx, Math.round(2 * Math.PI * r / 0.17)));
      const chunk = sorted.slice(idx, idx + cap);
      const valid = [];
      for (let s = 0; s < 96; s++) {
        const th = (Math.PI / sym) * (rIdx % 2) + 2 * Math.PI * s / 96;
        const [u, v] = planeToIso(0.04 + r * Math.cos(th), 0.06 + r * Math.sin(th), plane);
        if (isValidSpot(u, v, 0.055, 0.008)) valid.push([u, v]);
      }
      chunk.forEach((it, j) => {
        const pick = valid.length ? Math.round(j * (valid.length - 1) / Math.max(1, chunk.length - 1)) : 0;
        const pt = valid[Math.min(pick, valid.length - 1)] || [0.3, 0.3];
        slots.push({ slot_id: slots.length, u: pt[0], v: pt[1], au: pt[0], av: pt[1], tier: it.height_tier, cat: it.category, col: it.color_family, zone: 'Ring ' + (rIdx + 1), r_hint: it.footprint_radius });
      });
      idx += chunk.length; rIdx++;
    }
  }

  const rel = relaxCoords(slots.map(s => [s.u, s.v]), slots.map(s => [s.au, s.av]), slots.map(s => s.r_hint));
  slots.forEach((s, i) => { s.u = rel[i][0]; s.v = rel[i][1]; });
  return slots;
}

function solveInBrowser() {
  const n = state.items.length;
  if (!n) { state.plan = null; updateUI(); draw(); return; }
  const pattern = document.getElementById('patternSel').value;
  const plane = document.getElementById('planeSel').value;
  const sym = parseInt(document.getElementById('symRange').value, 10) || 6;

  const catItems = state.items.map(x => catalogById[x.item_id] || INITIAL.catalog[0]);
  const slots = generatePatternSlotsJS(catItems, pattern, sym, plane);

  let naivePx = 0;
  const mat = [];
  for (let i = 0; i < n; i++) {
    const it = catItems[i], pi = state.items[i];
    const st = pi.placed ? isoToScreen(pi.u, pi.v) : [state.profile.cx, state.profile.bottom_drawer_y];
    const row = [];
    for (let j = 0; j < n; j++) {
      const sl = slots[j], en = isoToScreen(sl.u, sl.v);
      const d = Math.hypot(en[0] - st[0], en[1] - st[1]);
      if (i === j && pi.placed) naivePx += d;
      const pen = Math.abs(it.height_tier - sl.tier) * 260 + (it.category === sl.cat ? 0 : 190) + (it.color_family === sl.col ? 0 : 55) + Math.abs(it.footprint_radius - sl.r_hint) * 2200 + (inDrawer(sl.u, sl.v) ? 75 : 0);
      row.push(d * (pi.placed ? 1 : 0.15) + pen);
    }
    mat.push(row);
  }
  const assign = hungarianMinCost(mat);
  const polished = relaxCoords(
    assign.map(j => [slots[j].u, slots[j].v]),
    assign.map(j => [slots[j].au, slots[j].av]),
    catItems.map(x => x.footprint_radius)
  );

  // Stateful collision-free move sequencing with nursery cycle breaking
  const radii = catItems.map(x => x.footprint_radius);
  const live = state.items.map(pi => pi.placed ? [pi.u, pi.v] : null);
  const staged = new Array(n).fill(false);
  const done = new Array(n).fill(false);
  const moves = [];
  let cyclesBroken = 0, stashDetours = 0, panWarns = 0, totalPx = 0, optDirectPx = 0;

  for (let i = 0; i < n; i++) {
    if (live[i]) {
      const s0 = isoToScreen(live[i][0], live[i][1]), s1 = isoToScreen(polished[i][0], polished[i][1]);
      optDirectPx += Math.hypot(s1[0] - s0[0], s1[1] - s0[1]);
      if (Math.hypot(live[i][0] - polished[i][0], live[i][1] - polished[i][1]) <= 0.015) {
        done[i] = true; live[i] = [...polished[i]];
      }
    }
  }

  const targetClear = (i) => {
    for (let j = 0; j < n; j++) {
      if (j === i || !live[j]) continue;
      if (Math.hypot(polished[i][0] - live[j][0], polished[i][1] - live[j][1]) < radii[i] + radii[j] + 0.004) return false;
    }
    return true;
  };

  for (let iter = 0; iter < n * 6 + 20; iter++) {
    const unfinished = [];
    for (let i = 0; i < n; i++) if (!done[i]) unfinished.push(i);
    if (!unfinished.length) break;
    const ready = unfinished.filter(targetClear);
    if (ready.length) {
      ready.sort((a, b) => (staged[a] ? 0 : 1) - (staged[b] ? 0 : 1));
      const idx = ready[0], it = catItems[idx], sl = slots[assign[idx]];
      const dest = polished[idx];
      if (!live[idx]) {
        const sc = isoToScreen(dest[0], dest[1]);
        const pw = inDrawer(dest[0], dest[1]); if (pw) panWarns++;
        moves.push({ step: moves.length + 1, action: 'PLACE_FROM_INVENTORY', uid: state.items[idx].uid, item_name: it.name, zone_label: sl.zone, waypoints_island: [dest], waypoints_screen: [sc], drag_px: 0, stash_detour: false, pan_camera_north_first: pw, seed_safe: true, note: 'Place from open inventory drawer into geometric slot.' });
      } else {
        const rt = routeStash(live[idx], dest, radii[idx]);
        const wps = rt.pts.map(p => isoToScreen(p[0], p[1]));
        let dpx = 0; for (let k = 0; k < wps.length - 1; k++) dpx += Math.hypot(wps[k + 1][0] - wps[k][0], wps[k + 1][1] - wps[k][1]);
        totalPx += dpx; if (rt.detour) stashDetours++;
        const pw = rt.pts.some(p => inDrawer(p[0], p[1])); if (pw) panWarns++;
        const act = staged[idx] ? 'UNSTAGE' : 'DIRECT';
        moves.push({ step: moves.length + 1, action: act, uid: state.items[idx].uid, item_name: it.name, zone_label: sl.zone, waypoints_island: rt.pts, waypoints_screen: wps, drag_px: Math.round(dpx), stash_detour: rt.detour, pan_camera_north_first: pw, seed_safe: true, note: act === 'UNSTAGE' ? 'Finish swap from nursery spot (zero seed reversion).' : (rt.detour ? 'Routed safely around Stash recycling zone.' : 'Direct in-place drag across island.') });
      }
      live[idx] = [...dest]; staged[idx] = false; done[idx] = true;
    } else {
      const mover = unfinished.find(i => live[i] && !staged[i]) ?? unfinished.find(i => live[i]);
      if (mover === undefined) break;
      let bestSpot = null, bestScore = 1e9;
      for (let gi = -10; gi <= 10; gi++) {
        for (let gj = -10; gj <= 10; gj++) {
          const u = gi * 0.08, v = gj * 0.08;
          if (!isValidSpot(u, v, radii[mover], 0.008)) continue;
          let ok = true;
          for (let j = 0; j < n; j++) {
            if (j === mover || !live[j]) continue;
            if (Math.hypot(u - live[j][0], v - live[j][1]) < radii[mover] + radii[j] + 0.008) { ok = false; break; }
          }
          if (!ok) continue;
          const sc = Math.hypot(u - live[mover][0], v - live[mover][1]) + (inDrawer(u, v) ? 0.5 : 0);
          if (sc < bestScore) { bestScore = sc; bestSpot = [u, v]; }
        }
      }
      if (!bestSpot) break;
      const rt = routeStash(live[mover], bestSpot, radii[mover]);
      const wps = rt.pts.map(p => isoToScreen(p[0], p[1]));
      let dpx = 0; for (let k = 0; k < wps.length - 1; k++) dpx += Math.hypot(wps[k + 1][0] - wps[k][0], wps[k + 1][1] - wps[k][1]);
      totalPx += dpx; cyclesBroken++; if (rt.detour) stashDetours++;
      const pw = rt.pts.some(p => inDrawer(p[0], p[1])); if (pw) panWarns++;
      moves.push({ step: moves.length + 1, action: 'STAGE', uid: state.items[mover].uid, item_name: catItems[mover].name, zone_label: 'Temporary Nursery Spot', waypoints_island: rt.pts, waypoints_screen: wps, drag_px: Math.round(dpx), stash_detour: rt.detour, pan_camera_north_first: pw, seed_safe: true, note: 'Park temporarily in open nursery spot to break swap cycle without returning to inventory.' });
      live[mover] = bestSpot; staged[mover] = true;
    }
  }

  const placements = state.items.map((pi, i) => {
    const it = catItems[i], sl = slots[assign[i]];
    return {
      uid: pi.uid, item_id: it.id, name: it.name, glyph: it.glyph,
      category: it.category, color_family: it.color_family,
      footprint_radius: it.footprint_radius, height_tier: it.height_tier,
      is_living_flora: it.is_living_flora, placed: pi.placed,
      start_island: pi.placed ? [pi.u, pi.v] : null,
      start_screen: pi.placed ? isoToScreen(pi.u, pi.v) : null,
      target_island: polished[i],
      target_screen: isoToScreen(polished[i][0], polished[i][1]),
      zone_label: sl.zone
    };
  });

  const savedPct = naivePx > 1 ? Math.round((naivePx - optDirectPx) / naivePx * 1000) / 10 : 0;
  state.plan = {
    version: INITIAL.version, pattern, plane, symmetry: sym,
    profile: JSON.parse(JSON.stringify(state.profile)),
    placements, moves,
    metrics: { total_items: n, active_moves: moves.length, cycles_broken: cyclesBroken, stash_detours: stashDetours, drawer_pan_warnings: panWarns, total_drag_px: Math.round(totalPx), drag_distance_saved_pct: savedPct, seeds_reverted: 0 }
  };
  if (state.stepIdx > moves.length) state.stepIdx = 0;
  updateUI();
  draw();
}

function recompute() { solveInBrowser(); }

function setTouchMode(m) {
  state.touchMode = m;
  ['Inspect', 'Mark', 'House', 'Stash', 'Origin'].forEach(k => {
    document.getElementById('mode' + k).classList.toggle('active', k.toLowerCase() === m);
  });
  const hints = {
    inspect: 'Inspect mode: click any move in the list or use Prev/Next to animate each seed-safe drag.',
    mark: `Tap-to-Mark mode: tap on your screenshot to add a currently placed "${catalogById[state.activeItemId]?.name || state.activeItemId}".`,
    house: 'Tap Mushroom House mode: tap the center of Froggy\'s red mushroom house on your screenshot.',
    stash: 'Tap Stash Hazard mode: tap Stash on your screenshot so all paths route cleanly around him.',
    origin: 'Tap Island Center mode: tap the visual center of your island to align isometric axes.'
  };
  document.getElementById('touchHint').textContent = hints[m] || '';
}

function updateScale(pct) {
  const f = parseFloat(pct) / 100;
  state.profile.sx = state.baseSx * f;
  state.profile.sy = state.baseSy * f;
  recompute();
}

function getCanvasViewport() {
  const c = document.getElementById('islandCanvas');
  const p = state.profile;
  if (state.bgImage) {
    return { x0: 0, y0: 0, w: p.width, h: p.height, cw: c.width, ch: c.height };
  }
  const padX = p.sx * 1.48, padY = p.sy * 2.15;
  return { x0: p.cx - padX, y0: p.cy - padY * 0.9, w: padX * 2, h: padY * 2.15, cw: c.width, ch: c.height };
}

function screenToCanvas(sx, sy) {
  const vp = getCanvasViewport();
  return [(sx - vp.x0) / vp.w * vp.cw, (sy - vp.y0) / vp.h * vp.ch];
}
function canvasToScreen(cx, cy) {
  const vp = getCanvasViewport();
  return [vp.x0 + (cx / vp.cw) * vp.w, vp.y0 + (cy / vp.ch) * vp.h];
}

function draw() {
  const c = document.getElementById('islandCanvas');
  const ctx = c.getContext('2d');
  const p = state.profile;
  ctx.clearRect(0, 0, c.width, c.height);
  ctx.fillStyle = '#050d09';
  ctx.fillRect(0, 0, c.width, c.height);

  if (state.bgImage) {
    ctx.save();
    ctx.globalAlpha = parseFloat(document.getElementById('bgAlpha').value) / 100;
    ctx.drawImage(state.bgImage, 0, 0, c.width, c.height);
    ctx.restore();
  }

  // Island superellipse perimeter
  ctx.beginPath();
  for (let k = 0; k <= 120; k++) {
    const th = 2 * Math.PI * k / 120;
    const cu = Math.cos(th), cv = Math.sin(th);
    const sn = superNorm(cu, cv);
    const [sx, sy] = isoToScreen(cu * p.island_radius / sn, cv * p.island_radius / sn);
    const [x, y] = screenToCanvas(sx, sy);
    if (k === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
  }
  ctx.closePath();
  ctx.fillStyle = state.bgImage ? 'rgba(16, 42, 30, 0.22)' : 'rgba(16, 46, 33, 0.72)';
  ctx.fill();
  ctx.strokeStyle = '#2ceaa3';
  ctx.lineWidth = 2.5;
  ctx.stroke();

  // Isometric faint grid lines
  ctx.strokeStyle = 'rgba(44, 234, 163, 0.12)';
  ctx.lineWidth = 1;
  for (let g = -0.8; g <= 0.81; g += 0.2) {
    const a1 = screenToCanvas(...isoToScreen(g, -0.88)), b1 = screenToCanvas(...isoToScreen(g, 0.88));
    const a2 = screenToCanvas(...isoToScreen(-0.88, g)), b2 = screenToCanvas(...isoToScreen(0.88, g));
    ctx.beginPath(); ctx.moveTo(...a1); ctx.lineTo(...b1); ctx.moveTo(...a2); ctx.lineTo(...b2); ctx.stroke();
  }

  // Bottom inventory drawer deadzone line
  const [, dy] = screenToCanvas(p.cx, p.bottom_drawer_y);
  if (dy > 0 && dy < c.height) {
    ctx.fillStyle = 'rgba(255, 159, 28, 0.10)';
    ctx.fillRect(0, dy, c.width, c.height - dy);
    ctx.setLineDash([8, 6]);
    ctx.strokeStyle = '#ff9f1c';
    ctx.lineWidth = 1.6;
    ctx.beginPath(); ctx.moveTo(0, dy); ctx.lineTo(c.width, dy); ctx.stroke();
    ctx.setLineDash([]);
    ctx.fillStyle = '#ff9f1c';
    ctx.font = 'bold 12px monospace';
    ctx.fillText('OPEN INVENTORY BAR ZONE (PAN NORTH BEFORE DRAGGING)', 12, Math.min(c.height - 8, dy + 16));
  }

  const vp = getCanvasViewport();
  const scaleX = vp.cw / vp.w, scaleY = vp.ch / vp.h;

  // Mushroom House & Stash obstacles
  function drawObs(u, v, rad, fill, stroke, label, dash = []) {
    const [x, y] = screenToCanvas(...isoToScreen(u, v));
    ctx.save();
    ctx.setLineDash(dash);
    ctx.beginPath();
    ctx.ellipse(x, y, rad * p.sx * 1.35 * scaleX, rad * p.sy * 1.35 * scaleY, 0, 0, 2 * Math.PI);
    ctx.fillStyle = fill; ctx.fill();
    ctx.strokeStyle = stroke; ctx.lineWidth = 2; ctx.stroke();
    ctx.restore();
    ctx.fillStyle = stroke; ctx.font = 'bold 11px monospace'; ctx.textAlign = 'center';
    ctx.fillText(label, x, y + 4);
  }
  drawObs(p.house.u, p.house.v, p.house.r, 'rgba(255,89,100,0.22)', '#ff5964', 'MUSHROOM HOUSE');
  drawObs(p.stash.u, p.stash.v, p.stash.r + p.stash.buffer, 'rgba(255,209,102,0.16)', '#ffd166', 'STASH HAZARD', [6, 5]);

  if (!state.plan) return;

  // Current starting markers
  if (document.getElementById('showStart').checked) {
    state.plan.placements.forEach(pl => {
      if (!pl.start_screen) return;
      const [x, y] = screenToCanvas(...pl.start_screen);
      ctx.beginPath(); ctx.arc(x, y, 4.5, 0, 2 * Math.PI);
      ctx.fillStyle = 'rgba(227,249,238,0.45)'; ctx.fill();
    });
  }

  // Target footprints
  state.plan.placements.forEach((pl, idx) => {
    const [x, y] = screenToCanvas(...pl.target_screen);
    const col = COLOR_HEX[pl.color_family] || '#2ceaa3';
    ctx.beginPath();
    ctx.ellipse(x, y, pl.footprint_radius * p.sx * 1.28 * scaleX, pl.footprint_radius * p.sy * 1.28 * scaleY, 0, 0, 2 * Math.PI);
    ctx.fillStyle = col + '38'; ctx.fill();
    ctx.strokeStyle = col; ctx.lineWidth = 2; ctx.stroke();
    ctx.fillStyle = '#ffffff'; ctx.font = 'bold 11px monospace'; ctx.textAlign = 'center';
    ctx.fillText(`${idx + 1}:${pl.glyph}`, x, y + 4);
  });

  // Drag trajectories
  const showAll = document.getElementById('showArrows').checked;
  const moves = state.plan.moves || [];
  moves.forEach((mv, mIdx) => {
    const isCur = state.stepIdx === mIdx + 1;
    if (!showAll && !isCur) return;
    const wps = mv.waypoints_screen || [];
    if (wps.length < 2) {
      if (isCur && wps.length === 1) {
        const [x, y] = screenToCanvas(...wps[0]);
        ctx.beginPath(); ctx.arc(x, y, 16 + 4 * Math.sin(state.animPhase * 4), 0, 2 * Math.PI);
        ctx.strokeStyle = '#38f2ff'; ctx.lineWidth = 3; ctx.stroke();
      }
      return;
    }
    const pts = wps.map(pt => screenToCanvas(pt[0], pt[1]));
    ctx.save();
    ctx.beginPath();
    pts.forEach((pt, i) => i === 0 ? ctx.moveTo(...pt) : ctx.lineTo(...pt));
    ctx.strokeStyle = isCur ? '#38f2ff' : (mv.stash_detour ? 'rgba(255,209,102,0.55)' : (mv.action === 'STAGE' ? 'rgba(199,125,255,0.6)' : 'rgba(56,242,255,0.28)'));
    ctx.lineWidth = isCur ? 4 : 1.7;
    if (!isCur) ctx.setLineDash([6, 5]);
    ctx.stroke();
    ctx.restore();

    if (isCur) {
      // Animated marker sliding along active drag path
      const segs = pts.length - 1;
      const prog = (state.animPhase % 1) * segs;
      const si = Math.min(segs - 1, Math.floor(prog));
      const t = prog - si;
      const ax = pts[si][0] + (pts[si + 1][0] - pts[si][0]) * t;
      const ay = pts[si][1] + (pts[si + 1][1] - pts[si][1]) * t;
      ctx.beginPath(); ctx.arc(ax, ay, 8, 0, 2 * Math.PI);
      ctx.fillStyle = '#38f2ff'; ctx.fill();
      ctx.strokeStyle = '#050b08'; ctx.lineWidth = 2; ctx.stroke();
      // Start & End halos
      ctx.beginPath(); ctx.arc(...pts[0], 11, 0, 2 * Math.PI);
      ctx.strokeStyle = '#ffd166'; ctx.lineWidth = 3; ctx.stroke();
      ctx.beginPath(); ctx.arc(...pts[pts.length - 1], 13, 0, 2 * Math.PI);
      ctx.strokeStyle = '#2ceaa3'; ctx.lineWidth = 3; ctx.stroke();
    }
  });
}

function updateUI() {
  document.getElementById('itemCountLbl').textContent = state.items.length;
  document.getElementById('activeMarkName').textContent = catalogById[state.activeItemId]?.name || state.activeItemId;
  document.getElementById('calibInfo').textContent = `${state.profile.name} (${state.profile.width}x${state.profile.height})`;
  const m = state.plan?.metrics || { active_moves: 0, drag_distance_saved_pct: 0, cycles_broken: 0, stash_detours: 0 };
  document.getElementById('kpiMoves').textContent = m.active_moves;
  document.getElementById('kpiSaved').textContent = `${m.drag_distance_saved_pct}%`;
  document.getElementById('kpiSafety').textContent = `${m.cycles_broken} / ${m.stash_detours}`;

  const moves = state.plan?.moves || [];
  const logEl = document.getElementById('moveLog');
  logEl.innerHTML = moves.map((mv, idx) => `
    <div class="move-item ${state.stepIdx === idx + 1 ? 'cur' : ''}" onclick="stepTo(${idx + 1})">
      <strong>#${mv.step} [${mv.action}]</strong> ${mv.item_name} &rarr; ${mv.zone_label}
      ${mv.stash_detour ? '<span style="color:var(--amber);">[STASH-DETOUR]</span>' : ''}
      ${mv.pan_camera_north_first ? '<span style="color:var(--crimson);">[PAN-NORTH]</span>' : ''}
    </div>
  `).join('') || '<div class="move-item" style="color:var(--muted);">No drags required.</div>';

  const badges = document.getElementById('stepBadges');
  if (state.stepIdx === 0 || !moves[state.stepIdx - 1]) {
    document.getElementById('stepTitle').textContent = `Overview — ${moves.length} Seed-Safe Drags Ready`;
    document.getElementById('stepDesc').textContent = state.plan
      ? `Pattern: ${state.plan.pattern} (${state.plan.plane} plane). Keep Froggy's inventory bar open and press Next to step through each drag.`
      : 'Add ornamentals below or click a preset to generate your geometric layout.';
    badges.innerHTML = '<span class="badge">0 SEEDS REVERTED</span>';
  } else {
    const mv = moves[state.stepIdx - 1];
    document.getElementById('stepTitle').textContent = `Move #${mv.step} / ${moves.length} — ${mv.item_name}`;
    document.getElementById('stepDesc').textContent = `${mv.action} -> ${mv.zone_label}. ${mv.note}`;
    const b = ['<span class="badge">SEED-SAFE</span>'];
    if (mv.action === 'STAGE' || mv.action === 'UNSTAGE') b.push('<span class="badge violet">NURSERY CYCLE BREAK</span>');
    if (mv.stash_detour) b.push('<span class="badge amber">STASH DETOUR</span>');
    if (mv.pan_camera_north_first) b.push('<span class="badge crimson">PAN CAMERA NORTH FIRST</span>');
    badges.innerHTML = b.join('');
  }
  renderCatalog();
}

function stepTo(idx) {
  const maxS = state.plan?.moves?.length || 0;
  state.stepIdx = Math.max(0, Math.min(maxS, idx));
  updateUI(); draw();
}
function stepDelta(d) {
  const maxS = state.plan?.moves?.length || 0;
  if (!maxS) return;
  stepTo((state.stepIdx + d + maxS + 1) % (maxS + 1));
}
function toggleAutoPlay() {
  if (state.autoTimer) {
    clearInterval(state.autoTimer); state.autoTimer = null;
    document.getElementById('playBtn').textContent = 'Auto Play';
  } else {
    if (state.stepIdx === 0) stepTo(1);
    document.getElementById('playBtn').textContent = 'Stop';
    state.autoTimer = setInterval(() => stepDelta(1), 2400);
  }
}

function countById() {
  const map = {};
  state.items.forEach(x => { map[x.item_id] = (map[x.item_id] || 0) + 1; });
  return map;
}

function adjustItem(id, delta) {
  state.activeItemId = id;
  if (delta > 0) {
    const r = catalogById[id]?.footprint_radius || 0.06;
    let u = 0, v = 0;
    for (let k = 0; k < 200; k++) {
      const a = (state.items.length + k + 1) * GOLDEN_ANGLE;
      const rad = 0.25 + ((k * 17) % 55) / 100;
      const cu = rad * Math.cos(a), cv = rad * Math.sin(a);
      if (isValidSpot(cu, cv, r, 0.01)) { u = cu; v = cv; break; }
    }
    state.items.push({ uid: `${id}_${Date.now()}_${state.items.length}`, item_id: id, placed: true, u, v });
  } else {
    const idx = state.items.map(x => x.item_id).lastIndexOf(id);
    if (idx >= 0) state.items.splice(idx, 1);
  }
  recompute();
}

function renderCatalog() {
  const q = document.getElementById('catSearch').value.trim().toLowerCase();
  const pool = document.getElementById('poolFilter').value;
  const counts = countById();
  const rows = (INITIAL.catalog || []).filter(it => {
    if (pool && it.weather_pool !== pool) return false;
    if (q && !(`${it.name} ${it.id} ${it.category} ${it.color_family}`).toLowerCase().includes(q)) return false;
    return true;
  });
  document.getElementById('catList').innerHTML = rows.map(it => `
    <div class="cat-row" onclick="state.activeItemId='${it.id}';document.getElementById('activeMarkName').textContent='${it.name.replace(/'/g, "\\'")}';">
      <div>
        <div class="cat-name">${it.name} <span style="color:${COLOR_HEX[it.color_family] || '#2ceaa3'};">[${it.glyph}]</span></div>
        <div class="cat-sub">${it.weather_pool} (${it.token_cost}t) &bull; r=${it.footprint_radius} &bull; ${it.is_living_flora ? 'Living Flora' : 'Decor'}</div>
      </div>
      <div class="qty-ctrl" onclick="event.stopPropagation()">
        <button onclick="adjustItem('${it.id}', -1)">-</button>
        <span class="qty-val">${counts[it.id] || 0}</span>
        <button onclick="adjustItem('${it.id}', 1)">+</button>
      </div>
    </div>
  `).join('');
}

function loadPreset(kind) {
  state.items = [];
  const defs = {
    demo: [['lamp_post',6],['owl_statue',2],['fox_shrine',1],['chessboard',1],['apple_tree',2],['potted_fir_tree',2],['moonflower',4],['glowing_fern',2],['sunflower',4],['stone_path',4]],
    moon: [['moonflower',8],['glowing_lily',6],['glowing_fern',4],['lamp_post',6],['owl_statue',2],['crystal_prism',2]],
    orchard: [['apple_tree',4],['cherry_blossom_tree',2],['chessboard',1],['painting_spot',1],['stone_path',6],['sunflower',6],['lamp_post',4]]
  }[kind] || [];
  let seq = 1;
  defs.forEach(([id, qty]) => {
    for (let k = 0; k < qty; k++) {
      const r = catalogById[id]?.footprint_radius || 0.06;
      let u = 0, v = 0;
      for (let t = 0; t < 180; t++) {
        const th = (seq * 13 + t) * GOLDEN_ANGLE;
        const rad = 0.22 + ((seq * 29 + t * 11) % 62) / 100;
        if (isValidSpot(rad * Math.cos(th), rad * Math.sin(th), r, 0.01)) { u = rad * Math.cos(th); v = rad * Math.sin(th); break; }
      }
      state.items.push({ uid: `${id}_${seq++}`, item_id: id, placed: true, u, v });
    }
  });
  if (kind === 'moon') document.getElementById('patternSel').value = 'concentric';
  if (kind === 'orchard') document.getElementById('patternSel').value = 'star-rose';
  recompute();
}

function clearItems() { state.items = []; recompute(); }

function exportPlanJson() {
  if (!state.plan) return;
  const blob = new Blob([JSON.stringify(state.plan, null, 2)], { type: 'application/json' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = `froggy-${state.plan.pattern}-plan.json`;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

// Canvas touch/click handler
document.getElementById('islandCanvas').addEventListener('pointerdown', (ev) => {
  const c = ev.target;
  const rect = c.getBoundingClientRect();
  const cx = (ev.clientX - rect.left) * (c.width / rect.width);
  const cy = (ev.clientY - rect.top) * (c.height / rect.height);
  const [sx, sy] = canvasToScreen(cx, cy);
  const [u, v] = screenToIso(sx, sy);

  if (state.touchMode === 'house') {
    state.profile.house.u = Math.round(u * 1000) / 1000;
    state.profile.house.v = Math.round(v * 1000) / 1000;
    recompute();
  } else if (state.touchMode === 'stash') {
    state.profile.stash.u = Math.round(u * 1000) / 1000;
    state.profile.stash.v = Math.round(v * 1000) / 1000;
    recompute();
  } else if (state.touchMode === 'origin') {
    state.profile.cx = Math.round(sx);
    state.profile.cy = Math.round(sy);
    recompute();
  } else if (state.touchMode === 'mark') {
    state.items.push({ uid: `${state.activeItemId}_${Date.now()}`, item_id: state.activeItemId, placed: true, u, v });
    recompute();
  }
});

// Screenshot upload handler
document.getElementById('bgFile').addEventListener('change', (ev) => {
  const f = ev.target.files?.[0];
  if (!f) return;
  const img = new Image();
  img.onload = () => {
    state.bgImage = img;
    state.profile.width = img.naturalWidth;
    state.profile.height = img.naturalHeight;
    state.profile.cx = img.naturalWidth * 0.5;
    state.profile.cy = img.naturalHeight * 0.455;
    state.baseSx = img.naturalWidth * 0.335;
    state.baseSy = state.baseSx * 0.5;
    state.profile.sx = state.baseSx;
    state.profile.sy = state.baseSy;
    state.profile.bottom_drawer_y = img.naturalHeight * 0.748;
    const c = document.getElementById('islandCanvas');
    c.width = 900;
    c.height = Math.round(900 * (img.naturalHeight / img.naturalWidth));
    recompute();
  };
  img.src = URL.createObjectURL(f);
});

// JSON import handler (supports both CLI plan.json and sample_island.json)
document.getElementById('planFile').addEventListener('change', (ev) => {
  const f = ev.target.files?.[0];
  if (!f) return;
  f.text().then(txt => {
    const obj = JSON.parse(txt);
    if (obj.profile) {
      Object.assign(state.profile, obj.profile);
      state.baseSx = state.profile.sx; state.baseSy = state.profile.sy;
    } else if (obj.calibration) {
      Object.assign(state.profile, obj.calibration);
      state.baseSx = state.profile.sx; state.baseSy = state.profile.sy;
    }
    if (Array.isArray(obj.placements)) {
      state.items = obj.placements.map(pl => ({
        uid: pl.uid, item_id: pl.item_id, placed: pl.placed,
        u: pl.start_island ? pl.start_island[0] : pl.target_island[0],
        v: pl.start_island ? pl.start_island[1] : pl.target_island[1]
      }));
      if (obj.pattern) document.getElementById('patternSel').value = obj.pattern;
      if (obj.plane) document.getElementById('planeSel').value = obj.plane;
      if (obj.symmetry) { document.getElementById('symRange').value = obj.symmetry; document.getElementById('symVal').textContent = obj.symmetry; }
      state.plan = obj;
      state.stepIdx = 0;
      updateUI(); draw();
    } else if (Array.isArray(obj.items)) {
      state.items = obj.items.map((it, idx) => ({
        uid: it.uid || `${it.item_id}_${idx}`, item_id: it.item_id, placed: !!it.placed, u: it.u ?? 0, v: it.v ?? 0
      }));
      recompute();
    }
  });
});

// Animation tick for active step highlight
function animLoop() {
  state.animPhase = (state.animPhase + 0.014) % 1000;
  if (state.stepIdx > 0) draw();
  requestAnimationFrame(animLoop);
}

// Bootstrap initial state
if (INITIAL.plan && Array.isArray(INITIAL.plan.placements) && INITIAL.plan.placements.length) {
  Object.assign(state.profile, INITIAL.plan.profile || {});
  state.baseSx = state.profile.sx; state.baseSy = state.profile.sy;
  state.items = INITIAL.plan.placements.map(pl => ({
    uid: pl.uid, item_id: pl.item_id, placed: pl.placed,
    u: pl.start_island ? pl.start_island[0] : pl.target_island[0],
    v: pl.start_island ? pl.start_island[1] : pl.target_island[1]
  }));
  document.getElementById('patternSel').value = INITIAL.plan.pattern || 'concentric';
  document.getElementById('planeSel').value = INITIAL.plan.plane || 'island';
  document.getElementById('symRange').value = INITIAL.plan.symmetry || 6;
  document.getElementById('symVal').textContent = INITIAL.plan.symmetry || 6;
  state.plan = INITIAL.plan;
  updateUI(); draw();
} else {
  loadPreset('demo');
}
requestAnimationFrame(animLoop);

// ---------------------------------------------------------------------------
// Live Pixel 11 Pro Full-Stack Autopilot Bridge (when served on http://)
// ---------------------------------------------------------------------------
const IS_LIVE_HTTP = location.protocol === 'http:' || location.protocol === 'https:';
let livePollTimer = null;

function setLiveMsg(txt, isErr = false) {
  const el = document.getElementById('liveStatusMsg');
  if (!el) return;
  el.textContent = txt;
  el.style.borderColor = isErr ? 'var(--crimson)' : 'var(--border)';
  el.style.color = isErr ? 'var(--crimson)' : 'var(--text)';
}

function togglePairBox() {
  const box = document.getElementById('pairBox');
  box.style.display = box.style.display === 'none' ? 'block' : 'none';
}

async function pollAdbStatus() {
  if (!IS_LIVE_HTTP) return;
  try {
    const res = await fetch('/api/adb/status', { cache: 'no-store' });
    if (!res.ok) return;
    const d = await res.json();
    const pill = document.getElementById('adbPill');
    const installBtn = document.getElementById('btnInstallAdb');
    installBtn.style.display = d.adb_installed ? 'none' : 'inline-block';
    if (d.connected) {
      pill.className = 'dot-on';
      pill.innerHTML = `&#9679; Connected (${d.serial})`;
      document.getElementById('pairBox').style.display = 'none';
    } else {
      pill.className = 'dot-off';
      pill.innerHTML = d.adb_installed ? '&#9679; Not Paired Yet' : '&#9679; ADB Not Installed Yet';
    }
    const ipIn = document.getElementById('pairIp');
    if (ipIn && !ipIn.value && d.saved_ip) ipIn.value = d.saved_ip;
    if (d.last_error) setLiveMsg(d.last_error, true);
    else if (d.logs && d.logs.length) setLiveMsg(d.logs[d.logs.length - 1], false);
  } catch (_e) {}
}

async function installAdbNow() {
  setLiveMsg('Installing adb inside Debian Terminal... (takes ~15s)');
  try {
    const res = await fetch('/api/adb/install', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
    const d = await res.json();
    setLiveMsg(d.ok ? 'ADB installed! Now tap Pair & Connect below.' : (d.error || 'Install failed.'), !d.ok);
    pollAdbStatus();
  } catch (e) { setLiveMsg('Error: ' + e, true); }
}

async function autoConnectAdb() {
  setLiveMsg('Scanning for your Pixel Wireless Debugging port...');
  const host = document.getElementById('pairIp').value.trim();
  try {
    const res = await fetch('/api/adb/autoconnect', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ host })
    });
    const d = await res.json();
    setLiveMsg(d.message || d.error || 'Done.', !d.ok);
    pollAdbStatus();
  } catch (e) { setLiveMsg('Error: ' + e, true); }
}

async function pairAndConnectNow() {
  const ip = document.getElementById('pairIp').value.trim();
  const pair_port = document.getElementById('pairPort').value.trim();
  const code = document.getElementById('pairCode').value.trim();
  if (!code) { setLiveMsg('Enter the 6-digit pairing code shown in the popup first.', true); return; }
  setLiveMsg('Pairing & auto-connecting to your Pixel...');
  try {
    const res = await fetch('/api/adb/pair', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ip, pair_port, code })
    });
    const d = await res.json();
    setLiveMsg(d.message || d.error || 'Done.', !d.ok);
    if (d.connected) {
      document.getElementById('pairCode').value = '';
      document.getElementById('pairPort').value = '';
    }
    pollAdbStatus();
  } catch (e) { setLiveMsg('Error: ' + e, true); }
}

async function runLiveAutopilot(dryRun) {
  const pattern = document.getElementById('patternSel').value;
  const plane = document.getElementById('planeSel').value;
  const symmetry = parseInt(document.getElementById('symRange').value, 10) || 6;
  const mode = document.getElementById('autoModeSel').value;
  const cntRaw = document.getElementById('autoCount').value.trim();
  const count = cntRaw ? parseInt(cntRaw, 10) : null;
  const skip_launch = document.getElementById('autoSkipLaunch').checked;
  const host = document.getElementById('pairIp').value.trim();
  setLiveMsg(dryRun ? 'Launching & scanning your owned Froggy items...' : `Starting live ${pattern} autopilot — switching to Froggy's World!`);
  try {
    const res = await fetch('/api/autopilot/run', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pattern, plane, symmetry, mode, count, skip_launch, dry_run: dryRun, host })
    });
    const d = await res.json();
    if (!d.ok) {
      setLiveMsg(d.error || d.message || 'Autopilot failed.', true);
      return;
    }
    if (dryRun && d.result && d.result.plan) {
      const pl = d.result.plan;
      state.plan = pl;
      state.items = (pl.placements || []).map(p => ({
        uid: p.uid, item_id: p.item_id, placed: p.placed,
        u: p.start_island ? p.start_island[0] : p.target_island[0],
        v: p.start_island ? p.start_island[1] : p.target_island[1]
      }));
      state.stepIdx = 0;
      updateUI(); draw();
      setLiveMsg(`Scan complete: found ${d.result.detected_island} island item(s) & ${d.result.detected_drawer} bag item(s). Preview loaded below!`);
    } else {
      setLiveMsg(d.message || 'Running live in Froggy\'s World! Swipe Home anytime to stop.');
    }
  } catch (e) { setLiveMsg('Error: ' + e, true); }
}

if (!IS_LIVE_HTTP) {
  document.getElementById('liveControls').style.display = 'none';
  document.getElementById('liveOfflineMsg').style.display = 'block';
  document.getElementById('adbPill').textContent = 'Offline Blueprint Mode';
} else {
  pollAdbStatus();
  livePollTimer = setInterval(pollAdbStatus, 4000);
}
</script>
</body>
</html>
"""
