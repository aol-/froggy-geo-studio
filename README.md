# Froggy Geo Studio (`froggy-geo-studio`)

Isometric geometric pattern synthesizer, exact Hungarian minimum-cost in-place drag choreographer, Stash-hazard waypoint router, daily weather-shop token planner, and offline HTML5 Touch Studio for Google's ***Froggy's World*** weather mini-game — engineered specifically to run natively inside the **Pixel 11 Pro's Android Linux Terminal** (Android Virtualization Framework Debian VM), Termux, or desktop Linux.

**Zero mandatory external dependencies** — runs directly on stock Python 3 standard library out of the box.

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

### 2. Install `froggy-geo-studio` (`v1.0.1`)
Inside the Pixel 11 Pro **Terminal** app (`droid@debian`):

```bash
curl -LO https://github.com/aol-/froggy-geo-studio/releases/latest/download/froggy-geo-studio-v1.0.1.tar.gz
tar -xzf froggy-geo-studio-v1.0.1.tar.gz
cd froggy-geo-studio
./install.sh
```

`./install.sh` automatically:
- Links both `froggy-geo-studio` and the 6-letter Gboard-friendly alias **`froggy`** into `/usr/local/bin/` (via non-interactive `sudo -n` on `droid@debian`) so both work **immediately in the same terminal tab** without running `source ~/.bashrc`.
- Persists `$HOME/.local/bin` into `~/.bashrc` / `~/.profile` idempotently and creates local `./froggy` symlinks.
- Exports the offline HTML5 Touch Studio straight to `/mnt/shared/froggy-geo-studio.html` if shared Downloads storage is enabled.

### 3. Run the Interactive Phone Menu or Web Touch Studio
Just type `froggy` (zero arguments) for the numbered 50-column phone menu, or launch the Mobile Web Touch Studio directly:

```bash
froggy          # interactive numbered phone menu [1-5]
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

### 6. Optional Local Wireless ADB Helper (Pixel 11 Pro AVF Terminal)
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
