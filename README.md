# Froggy Geo Studio (`froggy-geo-studio`)

1-Tap **Native Android App (`.apk`)** & pure Python 3 CLI/Web Studio for Google's ***Froggy's World*** weather mini-game — featuring an isometric geometric pattern synthesizer, exact Hungarian minimum-cost in-place drag choreographer, Stash-hazard waypoint router, seed-safe nursery cycle-breaking sequencer, and daily weather-shop token planner.

---

## Easiest Option: 1-Tap Native Pixel App (`v2.7.0` APK — Recommended!)

**Zero Android Terminal commands. Zero Wireless Debugging. Zero ports, IPs, Split Screen, or QR codes.**

1. On your Pixel 11 Pro (Android 11+), download and install **`froggy-geo-studio-v2.7.0.apk`** directly from [YUUP Labs](https://labs.yuup.com/froggy-geo-studio-v2.7.0.apk) or [GitHub Releases](https://github.com/aol-/froggy-geo-studio/releases/latest).
2. Open **Froggy Geo Studio**, tap **`⚡ Prevent 1-Min Auto-Disable`** (1-tap Unrestricted Battery popup), and complete the guided **3-button one-time Accessibility setup** right inside the app (leave *Shortcut* OFF so Android's dot doesn't toggle it off).
3. Pick any of the **7 geometric patterns** (`Concentric Mandala`, `Golden Fibonacci Spiral`, `Hexagonal Honeycomb`, `French Courtyard Diamond`, `Star & Polar Rose`, `Nested Heart`, or `4-Quadrant Themed Zones`) — **Full Sweep automatically harvests Weather Currency (`☀️ Sun`, `🌙 Moon`, `💧 Waterdrop`, `❄️ Snowflake`) & twinkling magic ground sparkles (plus the currency icons they spawn!), collects multiple ground items into your 12-slot inventory until filled, and re-deploys all collected & stacked items into your chosen geometric pattern**! (Pure In-Place Zero-Stash mode and Currency-Only mode are also 1 tap away in the dropdown.)
4. **v2.7.0 Benchmarks, Offline Vector Blueprints & Android Core Parity:**
   - New **`froggy benchmark [--patterns ...] [--rounds N] [--cold] [--export-svg <path>] [--export-svg-dir <dir>] [--json]`** CLI subcommand (and matching pure-Java `FroggyCore.runBenchmark(...)`) for deterministic multi-pattern cold/warm latency, zero-collision/clearance, and symmetry benchmarking.
   - Upgraded standalone offline SVG geometry blueprint exporter (**`render_layout_svg()` / `--export-svg <path>`**) rendering smooth superellipse island boundaries, clipped isometric `(u, v)` grids, Mushroom House & Stash cores + buffered clearance rings, exact $\sqrt{2}$ isometric item pads + clearance halos, directional drag/Stash-detour/nursery arrows, XML-escaped labels, and a telemetry legend written atomically.
   - Builds on the 2D spatial-hash relaxation solver, bounded LRU route/pattern caches, PNG decompression-bomb guard, and `froggy doctor [--json]` health diagnostics.
5. Tap **`▶ AUTO-OPEN FROGGY'S WORLD & ORGANIZE MY ITEMS`**. A live **Floating HUD Bar** appears at the top of *Froggy's World*, auto-calibrates your full-screen island bounds from the placement grid, keeps your screen awake while organizing, and releases stay-awake automatically when done.
6. **Instant Emergency Stop:** Tap **`■ Stop`** on the floating bar, swipe Home anytime, or tap **`STOP`** in your notification bar. 100% offline on-device with zero network permissions.

### Building the Android APK from Source
```bash
cd android-app
./build_apk.sh
```
The self-contained zero-sudo script caches portable OpenJDK 17 + Android SDK 34 (`build-tools;34.0.0`), runs the pure-JVM `OptimizerSelfTest` suite, aligns (`zipalign -p -f 4`, pure DEX with zero `.so` libs so natively 16KB-page compatible), and signs v1+v2+v3 using a local keystore outside git (`~/.config/froggy-geo-studio/release.jks`).

---

## Why an Optimizer for *Froggy's World*?

*Froggy's World* is a free-form isometric garden builder (no snap grid) with three tricky mechanics that make manual geometric layouts tedious on a phone screen:

1. **Seed Reversion Quirk:** Returning a mature planted flower, bush, or tree back into your inventory **reverts it into a seed**, destroying its growth stage. `froggy-geo-studio` plans **100% in-place island-to-island drags** (`0 seeds reverted`) and breaks swap cycles ($A \leftrightarrow B$ or $k$-cycles) automatically using a collision-free **Temporary Nursery Parking Spot** instead of your inventory.
2. **"Stash" Recycling Hazard:** Dragging a rare ornamental across or near **Stash** can accidentally recycle it for minimal tokens. Both final pattern slots and intermediate drag trajectories are automatically routed via safe tangent dogleg waypoints around Stash's buffered radius.
3. **2:1 Isometric Perspective & Open Bottom Inventory Bar:** True circles on Froggy's island are 2:1 ellipses on screen (`--plane island`), while the open bottom inventory drawer overlaps the southern edge on a Pixel 11 Pro (`1344×2992`). The solver supports both true isometric and 2D screen symmetry (`--plane screen`) and flags southern moves with `PAN-NORTH`.

---

## Pixel 11 Pro Android Terminal Setup

### 1. Enable the Native Linux Terminal on Pixel 11 Pro
1. **Settings → About phone →** tap **Build number** 7 times.
2. **Settings → System → Developer options →** enable **Linux development environment** (downloads the native AVF Debian VM).
3. Open the **Terminal** app from your app drawer.

### 2. Install & Launch the Terminal CLI / Touch Control Center (`v2.7.0`)
Inside the Pixel 11 Pro **Terminal** app (`droid@debian`):

```bash
curl -fsSL https://labs.yuup.com/froggy-geo-studio-v2.7.0.tar.gz | tar -xz && cd froggy-geo-studio && ./install.sh && froggy studio
```

1. Tap the top-right **Port Control** icon in Terminal to allow port **`8765`**.
2. Open **`http://localhost:8765`** in Chrome on your Pixel 11 Pro.
3. Everything else — 1-time phone pairing (using Chrome's clean 0–9 numeric keypad, zero QR codes), picking any of the 7 geometric patterns, previewing owned items, and tapping **▶ Auto-Open Froggy's World & Place Pattern** — works with big touch buttons right inside Chrome.

Future updates take a single short command:

```bash
froggy update
```

`./install.sh` automatically:
- Links both `froggy-geo-studio` and the 6-letter Gboard-friendly alias **`froggy`** into `/usr/local/bin/` (via non-interactive `sudo -n` on `droid@debian`) so both work **immediately in the same terminal tab** without running `source ~/.bashrc`.
- Persists `$HOME/.local/bin` into `~/.bashrc` / `~/.profile` idempotently and creates local `./froggy` symlinks.
- Exports the offline HTML5 Touch Studio straight to `/mnt/shared/froggy-geo-studio.html` if shared Downloads storage is enabled.

---

## Live Autopilot: Auto-Open *Froggy's World* & Place Owned Items on Pixel 11 Pro

Because `droid@debian` runs inside an isolated Android Virtualization Framework (AVF) VM, you pair Android's built-in **Wireless Debugging (`adb`)** back to your own Pixel **once** (no PC required). After that, `froggy autopilot` runs in the background VM while *Froggy's World* is full-screen on your phone:

### Step A — Automated 1-Time Wireless ADB Pairing (Zero IP or Port Typing!)
**Option 1 — Hands-Free Camera QR Auto-Pair (No Split Screen Needed!):**
Display a pairing QR code on any PC/tablet screen (`froggy qr --token MyToken123`), then run on your Pixel 11 Pro Terminal:
```bash
froggy autopilot --qr MyToken123 --pattern concentric
```
Switch full-screen on your Pixel to **Settings → Developer options → Wireless debugging → Pair device with QR code** and point the camera at the QR code. `droid@debian` automatically detects the pairing port via mDNS + fast `asyncio` port-diff scanning, pairs, auto-connects to Android's dynamic debugging port, and launches *Froggy's World* immediately!

**Option 2 — Single-Phone Auto-Port 6-Digit Mode (No PC Screen Needed):**
```bash
froggy adb-setup --code-mode
```
Open Split Screen with **Settings → Wireless debugging** and tap **Pair device with pairing code** — `froggy` auto-detects the IP and live pairing port in the background so you only type the **6 digits**, then auto-connects to the main Wireless Debugging port automatically!

> Future runs of `froggy autopilot` automatically rediscover Android's randomized Wireless Debugging port — you never have to run `adb connect` manually again.

### Step B — Auto-Open *Froggy's World* & Arrange Owned Items Live
```bash
# Preview first (launches Google Weather -> Froggy's World, opens grid, scans owned items, NO drags):
froggy autopilot --pattern concentric --dry-run

# Live auto-open + scan + seed-safe placement of owned island & drawer items:
froggy autopilot --pattern phyllotaxis
froggy autopilot --pattern heart --mode drawer --count 14
froggy autopilot --pattern star-rose --symmetry 6 --skip-launch
```

**Built-in Live Safety Guardrails:**
- **Instant Emergency Stop:** Before every drag, `froggy autopilot` verifies the foreground Android app is still Google Search / Chrome (*Froggy's World*). Simply **swipe Home** or switch back to **Terminal** to halt touch injection immediately.
- **0 Seeds Reverted:** Grown plants detected on the island are moved strictly island-to-island via temporary nursery parking slots — never dragged back into the bottom inventory drawer.
- **Stash Avoidance:** Every drag trajectory clears Stash's buffered recycling zone via tangent-arc waypoints.

### 3. Interactive Phone Menu or Web Touch Studio
Just type `froggy` (zero arguments) for the numbered 50-column phone menu (with Live Autopilot right at `[1]` and Wireless ADB Setup at `[2]`), or launch the Mobile Web Touch Studio directly:

```bash
froggy          # interactive numbered phone menu [1-6]
froggy studio   # starts Touch Studio on 0.0.0.0:8765
```

When `froggy studio` starts inside Android's Terminal app, tap the top-right **Port Control** icon (or allow the port `8765` prompt) and open **`http://localhost:8765`** in Chrome on your Pixel 11 Pro!

---

## 7 Geometric Pattern Generators

| Pattern | Description |
|---|---|
| `concentric` | Multi-ring $C_k / D_k$ radial mandala framing Froggy's Mushroom House, tiered by height/footprint with alternating color symmetry. |
| `phyllotaxis` | Golden-angle Fibonacci spiral ($137.508^\circ$) with area-weighted spacing around Mushroom House & Stash. |
| `hex-lattice` | $60^\circ$ hexagonal close-packed Bravais honeycomb with pathway/lantern axes and color-banded floral cells. |
| `diamond-grid` | Orthogonal isometric courtyard (*jardin à la française*) with cross Stone Path / Lamp Post avenues and 4 floral parterres. |
| `star-rose` | $N$-pointed star polygon & Rhodonea polar rose (`--symmetry 3..10`), placing focal statues/lamps on apices and flowers along petals. |
| `heart` | Arc-length-resampled parametric heart curve(s) framing Froggy's Mushroom House. |
| `themed-zones` | Community 4-quadrant meta: **NE Orchard & Park**, **SW Moon Garden**, **NW Guardian Shrine**, and **SE Lantern Walk & Seed Nursery Row**. |

---

## CLI Quick Reference

### 1. Instant Showcase in Terminal (ANSI Isometric Map + Move Checklist)
```bash
froggy demo --pattern concentric
froggy demo --pattern phyllotaxis --symmetry 8
froggy demo --pattern star-rose --symmetry 6 --plane screen
```

### 2. Optimize Your Own Ornamentals (Phone-Friendly Shorthand or JSON)
Type your items directly on your phone keyboard without editing JSON:

```bash
froggy-geo-studio plan \
  --items "Lamp Post:6, Owl Statue:4, Moonflower:12, Glowing Fern:4, Apple Tree:4, Stone Path:8" \
  --pattern hex-lattice \
  --device pixel-11-pro \
  --export-json ~/my-island-plan.json \
  --export-svg /mnt/shared/froggy-blueprint.svg \
  --export-html /mnt/shared/froggy-geo-studio.html
```

Or load an exact island snapshot exported from the Touch Studio (or `examples/sample_island.json`):

```bash
froggy-geo-studio plan --inventory examples/sample_island.json --pattern themed-zones
```

### 3. Launch the Offline Mobile HTML5 Touch Studio
```bash
# Export to /mnt/shared/froggy-geo-studio.html AND serve on 0.0.0.0:8765
froggy-geo-studio studio

# Or export standalone offline HTML without running a server:
froggy-geo-studio studio --export-only
```

Inside Chrome on your Pixel 11 Pro:
1. Tap **Load Island Screenshot** and pick a screenshot of your *Froggy's World* island.
2. Use **Tap Mushroom House** & **Tap Stash Hazard** to calibrate exact screen overlay alignment.
3. Use **Tap-to-Mark Item** to tap your current ornamentals (or adjust counts in the 64-item searchable catalog).
4. Pick any of the 7 geometric patterns and tap **Next →** to play animated step-by-step seed-safe drag arrows directly over your island screenshot.
5. Tap **Export Plan JSON** to save the solved plan back to Android Downloads (`/mnt/shared/`) for CLI or ADB use.

### 4. Weather-Token & Daily Rotating Shop Planner
*Froggy's World* rotates 12 daily shop items (3 Clear Day, 3 Clear Night, 3 Rain, 3 Snow). Calculate token budgets, expected daily refreshes, and instant symmetric substitutions from surplus items you already own:

```bash
froggy-geo-studio shop \
  --items "Moonflower:8, Glowing Lily:6, Lamp Post:6, Owl Statue:4" \
  --have "Moonflower:3, Jasmine:5, Iron Lantern:4"
```

### 5. Browse the 64-Item Catalog
```bash
froggy-geo-studio catalog --pool night
froggy-geo-studio catalog --search lantern
```

### 6. Multi-Pattern Latency, Clearance & Symmetry Benchmark + Offline SVG Blueprints
Run deterministic multi-round benchmarks across any subset of patterns, emit machine-readable JSON, or export crisp standalone SVG geometry blueprints:

```bash
# Benchmark all 7 patterns (3 rounds each: Round 1 cold + Rounds 2..3 warm cache):
froggy-geo-studio benchmark --rounds 3

# JSON output for specific patterns + export offline SVG vector blueprint(s):
froggy-geo-studio benchmark \
  --patterns concentric,hex-lattice,star-rose \
  --rounds 3 \
  --export-svg-dir /tmp/froggy-blueprints \
  --json

# Pure cold-cache benchmark (clears LRU caches before every round):
froggy-geo-studio benchmark --patterns all --rounds 2 --cold --json

# Health, catalog, and cache diagnostics:
froggy-geo-studio doctor --json
```

### 7. Optional Local Wireless ADB Helper (Pixel 11 Pro AVF Terminal)
If you enable **Developer Options → Wireless Debugging** and install `adb` inside the Debian Terminal (`sudo apt update && sudo apt install -y adb`), you can capture live screenshots or rehearse hold-dwell-then-glide (`motionevent DOWN` → 190 ms dwell → smooth interpolated `MOVE` around Stash → `UP`) drags:

```bash
# Pair & connect locally once:
adb pair 127.0.0.1:<PAIR_PORT>
adb connect 127.0.0.1:<CONNECT_PORT>

# Capture your Froggy's World screenshot straight to /mnt/shared:
froggy-geo-studio adb-capture --serial 127.0.0.1:<CONNECT_PORT>

# Dry-run preview (never touches the screen):
froggy-geo-studio adb-script --plan ~/my-island-plan.json --serial 127.0.0.1:<CONNECT_PORT> --dry-run

# Interactive step-by-step confirmation (prompts [y/N/q] before every single drag):
froggy-geo-studio adb-script --plan ~/my-island-plan.json --serial 127.0.0.1:<CONNECT_PORT> --step
```

---

## Testing

```bash
python3 -m unittest discover -s tests -v
```

---

## License

Copyright © 2026 YUUP Labs contributors.  
Licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)**. See [`LICENSE`](LICENSE).
