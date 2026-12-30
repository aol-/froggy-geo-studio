#!/usr/bin/env python3
"""
Comprehensive unit & end-to-end verification tests for froggy-geo-studio.
Verifies:
  1. Isometric (u, v) <-> (x, y) round-trip accuracy on pixel-11-pro.
  2. All 7 geometric pattern generators: zero pairwise footprint overlap,
     zero Mushroom House overlap, zero Stash hazard overlap, 100% island containment.
  3. Hungarian min-cost assignment exact optimality against brute-force all-permutations.
  4. Stateful move sequencer physical step-by-step collision replay (including 2-swap and 3-cycle!).
  5. Stash-hazard dogleg routing clearance verification.
  6. Weather-token shop planner totals and symmetric substitutions.
  7. End-to-end CLI commands (demo, plan, shop, studio --export-only, adb-script --dry-run).
"""

from __future__ import annotations

import itertools
import json
import math
import random
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

import froggy_geo_studio as fgs  # noqa: E402


class TestIsometricGeometry(unittest.TestCase):
    def test_pixel_11_pro_roundtrip(self) -> None:
        prof = fgs.build_device_profile("pixel-11-pro")
        self.assertEqual(prof.width, 1344)
        self.assertEqual(prof.height, 2992)
        for u, v in [(0.0, 0.0), (0.45, -0.32), (-0.71, 0.58), (0.12, 0.81), (-0.4, -0.4)]:
            x, y = prof.island_to_screen(u, v)
            u2, v2 = prof.screen_to_island(x, y)
            self.assertAlmostEqual(u, u2, places=9)
            self.assertAlmostEqual(v, v2, places=9)

    def test_custom_resolution_profile(self) -> None:
        prof = fgs.build_device_profile(resolution="1080x2400")
        self.assertEqual(prof.width, 1080)
        self.assertEqual(prof.height, 2400)
        x, y = prof.island_to_screen(0.0, 0.0)
        self.assertAlmostEqual(x, 540.0, places=3)
        self.assertGreater(y, prof.top_header_y)
        self.assertLess(y, prof.bottom_drawer_y)


class TestHungarianOptimality(unittest.TestCase):
    def test_matches_bruteforce_random_and_tied_matrices(self) -> None:
        rng = random.Random(20261219)
        for trial in range(15):
            n = 7
            if trial % 3 == 0:
                # Heavy ties + floats
                mat = [[float(rng.randint(0, 4)) + rng.choice([0.0, 0.25, 0.5]) for _ in range(n)] for _ in range(n)]
            else:
                mat = [[rng.uniform(-50.0, 500.0) for _ in range(n)] for _ in range(n)]

            assign, cost = fgs.hungarian_min_cost(mat)
            self.assertEqual(sorted(assign), list(range(n)))
            recomputed = sum(mat[r][assign[r]] for r in range(n))
            self.assertAlmostEqual(cost, recomputed, places=7)

            # Exact brute force over all 7! = 5040 permutations
            best_bf = min(
                sum(mat[r][perm[r]] for r in range(n))
                for perm in itertools.permutations(range(n))
            )
            self.assertAlmostEqual(cost, best_bf, places=7)


class TestPatternsAndPhysicalConstraints(unittest.TestCase):
    def setUp(self) -> None:
        self.catalog = fgs.Catalog.load()
        self.profile = fgs.build_device_profile("pixel-11-pro")
        # 32 mixed-size ornamentals (small paths, medium statues/flowers, large trees/chessboard)
        self.spec = (
            "Lamp Post:6, Owl Statue:3, Fox Shrine:1, Chessboard:1, Painting Spot:1, "
            "Apple Tree:3, Potted Fir Tree:2, Moonflower:5, Glowing Fern:3, Sunflower:3, Stone Path:4"
        )
        self.pairs = fgs.parse_items_spec(self.spec, self.catalog)

    def _assert_layout_valid(self, plan: dict) -> None:
        placements = plan["placements"]
        self.assertEqual(len(placements), 32)
        for i, pl in enumerate(placements):
            u, v = pl["target_island"]
            r = pl["footprint_radius"]
            # 1. Inside island superellipse
            se = self.profile.superellipse_norm(u, v)
            self.assertLessEqual(
                se,
                self.profile.island_radius - r + 1e-3,
                f"Item {pl['uid']} clipped island edge ({se:.4f} > {self.profile.island_radius - r:.4f})",
            )
            # 2. Outside Mushroom House
            hc = self.profile.house_clearance(u, v, r=r)
            self.assertGreaterEqual(hc, 0.0, f"Item {pl['uid']} overlapped Mushroom House (clearance={hc:.4f})")
            # 3. Outside buffered Stash recycling hazard
            sc = self.profile.stash_clearance(u, v, r=r)
            self.assertGreaterEqual(sc, 0.0, f"Item {pl['uid']} entered Stash hazard zone (clearance={sc:.4f})")
            # 4. Zero pairwise footprint collisions
            for j in range(i + 1, len(placements)):
                u2, v2 = placements[j]["target_island"]
                r2 = placements[j]["footprint_radius"]
                d = math.hypot(u - u2, v - v2)
                self.assertGreaterEqual(
                    d + 1e-3,
                    r + r2,
                    f"Pairwise overlap between {pl['uid']} and {placements[j]['uid']}: d={d:.4f} < {r + r2:.4f}",
                )

    def test_all_seven_patterns_island_and_screen_planes(self) -> None:
        placed = fgs.expand_spec_to_placed_items(self.pairs, profile=self.profile, simulate_scattered=True, seed=99)
        for pattern in fgs.PATTERN_INFO:
            for plane in ("island", "screen"):
                plan = fgs.optimize_layout(placed, pattern=pattern, profile=self.profile, symmetry=6, plane=plane)
                self._assert_layout_valid(plan)
                self.assertEqual(plan["metrics"]["seeds_reverted"], 0)
                self._replay_and_verify_zero_step_collisions(plan)

    def test_high_density_120_items_all_patterns(self) -> None:
        dense_spec = (
            "Lamp Post:16, Owl Statue:10, Fox Shrine:4, Apple Tree:12, "
            "Moonflower:28, Glowing Fern:16, Sunflower:16, Stone Path:18"
        )
        pairs = fgs.parse_items_spec(dense_spec, self.catalog)
        placed = fgs.expand_spec_to_placed_items(pairs, profile=self.profile, simulate_scattered=True, seed=120)
        self.assertEqual(len(placed), 120)
        for pattern in fgs.PATTERN_INFO:
            plan = fgs.optimize_layout(placed, pattern=pattern, profile=self.profile, symmetry=6, plane="island")
            self.assertEqual(len(plan["placements"]), 120)
            self.assertEqual(plan["metrics"]["seeds_reverted"], 0)
            pls = plan["placements"]
            for i, pl in enumerate(pls):
                u, v = pl["target_island"]
                r = pl["footprint_radius"]
                self.assertLessEqual(self.profile.superellipse_norm(u, v), self.profile.island_radius - r + 2e-3)
                self.assertGreaterEqual(self.profile.house_clearance(u, v, r=r), -1e-3)
                self.assertGreaterEqual(self.profile.stash_clearance(u, v, r=r), -1e-3)
                for j in range(i + 1, len(pls)):
                    u2, v2 = pls[j]["target_island"]
                    r2 = pls[j]["footprint_radius"]
                    self.assertGreaterEqual(math.hypot(u - u2, v - v2) + 2e-3, r + r2)

    def _replay_and_verify_zero_step_collisions(self, plan: dict) -> None:
        """
        Replay every emitted move step-by-step on a simulated island and assert:
          - Zero footprint collisions after EVERY single drag step
          - Zero items ever returned to inventory
          - Final positions match exact targets
        """
        live: dict[str, tuple[float, float]] = {}
        radii: dict[str, float] = {}
        targets: dict[str, tuple[float, float]] = {}
        for pl in plan["placements"]:
            uid = pl["uid"]
            radii[uid] = pl["footprint_radius"]
            targets[uid] = tuple(pl["target_island"])
            if pl["placed"] and pl["start_island"] is not None:
                live[uid] = tuple(pl["start_island"])

        for mv in plan["moves"]:
            uid = mv["uid"]
            self.assertIn(mv["action"], ("DIRECT", "STAGE", "UNSTAGE", "PLACE_FROM_INVENTORY"))
            self.assertTrue(mv["seed_safe"])
            dest = tuple(mv["to_island"])
            r_u = radii[uid]
            # Verify destination collides with NO currently placed item
            for other_uid, pos in live.items():
                if other_uid == uid:
                    continue
                d = math.hypot(dest[0] - pos[0], dest[1] - pos[1])
                self.assertGreaterEqual(
                    d + 1e-3,
                    r_u + radii[other_uid],
                    f"Collision during step #{mv['step']} ({mv['action']} {uid}) with {other_uid}: d={d:.4f} < {r_u + radii[other_uid]:.4f}",
                )
            # Verify Stash clearance along every drag waypoint segment
            if mv["action"] != "PLACE_FROM_INVENTORY":
                wps = mv["waypoints_island"]
                for k in range(len(wps) - 1):
                    d_st, _ = fgs.point_to_segment_distance(
                        self.profile.stash.u,
                        self.profile.stash.v,
                        wps[k][0],
                        wps[k][1],
                        wps[k + 1][0],
                        wps[k + 1][1],
                    )
                    self.assertGreaterEqual(
                        d_st + 1e-3,
                        self.profile.stash.effective_r + r_u,
                        f"Drag segment in step #{mv['step']} clipped Stash buffer ({d_st:.4f})",
                    )
            live[uid] = dest

        # Verify every item reached its target
        for uid, tgt in targets.items():
            self.assertIn(uid, live)
            self.assertLessEqual(math.hypot(live[uid][0] - tgt[0], live[uid][1] - tgt[1]), 0.016)


class TestCycleBreakingAndStashRouting(unittest.TestCase):
    def setUp(self) -> None:
        self.catalog = fgs.Catalog.load()
        self.profile = fgs.build_device_profile("pixel-11-pro")

    def test_explicit_two_swap_and_three_cycle_zero_collisions(self) -> None:
        mf = self.catalog.resolve("Moonflower")
        # 2-swap: A <-> B, plus 3-cycle: C -> D -> E -> C
        records = [
            {"uid": "a", "item": mf, "placed": True, "start_u": -0.50, "start_v": 0.20, "target_u": -0.30, "target_v": 0.20, "slot_id": 0, "zone_label": "Swap"},
            {"uid": "b", "item": mf, "placed": True, "start_u": -0.30, "start_v": 0.20, "target_u": -0.50, "target_v": 0.20, "slot_id": 1, "zone_label": "Swap"},
            {"uid": "c", "item": mf, "placed": True, "start_u": 0.10, "start_v": 0.30, "target_u": 0.30, "target_v": 0.30, "slot_id": 2, "zone_label": "Cycle"},
            {"uid": "d", "item": mf, "placed": True, "start_u": 0.30, "start_v": 0.30, "target_u": 0.20, "target_v": 0.50, "slot_id": 3, "zone_label": "Cycle"},
            {"uid": "e", "item": mf, "placed": True, "start_u": 0.20, "start_v": 0.50, "target_u": 0.10, "target_v": 0.30, "slot_id": 4, "zone_label": "Cycle"},
        ]
        seq = fgs.sequence_moves(records, profile=self.profile)
        # 2-swap needs 3 moves (1 STAGE), 3-cycle needs 4 moves (1 STAGE) => 7 moves total, 2 cycles broken
        self.assertEqual(seq["metrics"]["cycles_broken"], 2)
        self.assertEqual(seq["metrics"]["active_moves"], 7)
        self.assertEqual(seq["metrics"]["seeds_reverted"], 0)

        # Replay live positions and prove zero collisions at every step
        live = {r["uid"]: (r["start_u"], r["start_v"]) for r in records}
        for mv in seq["moves"]:
            uid = mv["uid"]
            dest = tuple(mv["to_island"])
            for ouid, pos in live.items():
                if ouid == uid:
                    continue
                self.assertGreaterEqual(math.hypot(dest[0] - pos[0], dest[1] - pos[1]), 2.0 * mf.footprint_radius)
            live[uid] = dest
        for r in records:
            self.assertAlmostEqual(live[r["uid"]][0], r["target_u"], places=3)
            self.assertAlmostEqual(live[r["uid"]][1], r["target_v"], places=3)

    def test_route_around_stash_dogleg(self) -> None:
        # Straight path directly through Stash at (0.62, -0.32)
        start = (0.30, -0.60)
        end = (0.78, 0.05)
        r_item = 0.065
        wps, detoured = fgs.route_around_stash(start, end, r_item=r_item, profile=self.profile)
        self.assertTrue(detoured)
        self.assertGreaterEqual(len(wps), 3)
        safe_r = self.profile.stash.effective_r + r_item
        for k in range(len(wps) - 1):
            d, _ = fgs.point_to_segment_distance(
                self.profile.stash.u,
                self.profile.stash.v,
                wps[k][0],
                wps[k][1],
                wps[k + 1][0],
                wps[k + 1][1],
            )
            self.assertGreaterEqual(d, safe_r)


class TestShopPlannerAndCLI(unittest.TestCase):
    def setUp(self) -> None:
        self.catalog = fgs.Catalog.load()

    def test_shop_plan_tokens_and_substitutions(self) -> None:
        target = fgs.parse_items_spec("Moonflower:6, Lamp Post:4, Apple Tree:2", self.catalog)
        have = fgs.parse_items_spec("Moonflower:2, Jasmine:5, Lamp Post:1", self.catalog)
        plan = fgs.compute_shop_plan(target, have, self.catalog)
        # Missing: 4 Moonflowers (4*3=12 night), 3 Lamp Posts (3*5=15 night) => 27 night; 2 Apple Trees (2*7=14 day)
        self.assertEqual(plan["token_totals"]["night"], 27)
        self.assertEqual(plan["token_totals"]["day"], 14)
        self.assertTrue(any(s["substitute"] == "Jasmine" and s["for_item"] == "Moonflower" for s in plan["substitutions"]))

    def test_cli_end_to_end_subcommands(self) -> None:
        cli = [sys.executable, str(ROOT / "froggy_geo_studio.py")]
        with tempfile.TemporaryDirectory() as td:
            td_p = Path(td)
            plan_json = td_p / "plan.json"
            out_svg = td_p / "blueprint.svg"
            out_html = td_p / "studio.html"

            r1 = subprocess.run(cli + ["patterns"], capture_output=True, text=True, check=True)
            self.assertIn("phyllotaxis", r1.stdout)

            r2 = subprocess.run(cli + ["catalog", "--pool", "night"], capture_output=True, text=True, check=True)
            self.assertIn("Moonflower", r2.stdout)

            r3 = subprocess.run(
                cli + [
                    "plan",
                    "--inventory", str(ROOT / "examples" / "sample_island.json"),
                    "--pattern", "star-rose",
                    "--symmetry", "5",
                    "--no-color",
                    "--export-json", str(plan_json),
                    "--export-svg", str(out_svg),
                    "--export-html", str(out_html),
                ],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertIn("Seeds Reverted      : 0", r3.stdout)
            self.assertTrue(plan_json.exists() and json.loads(plan_json.read_text())["pattern"] == "star-rose")
            self.assertTrue(out_svg.exists() and "<svg" in out_svg.read_text())
            html_txt = out_html.read_text()
            self.assertIn("FROGGY GEO STUDIO", html_txt)
            self.assertNotIn("https://cdn", html_txt)

            r4 = subprocess.run(cli + ["demo", "--pattern", "heart", "--no-color"], capture_output=True, text=True, check=True)
            self.assertIn("HEART", r4.stdout)

            r5 = subprocess.run(
                cli + ["shop", "--items", "Moonflower:6,Apple Tree:2", "--have", "Jasmine:4"],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertIn("Jasmine", r5.stdout)

            r6 = subprocess.run(
                cli + ["studio", "--export-only", "--out", str(td_p / "standalone.html")],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertTrue((td_p / "standalone.html").exists())

            r7 = subprocess.run(
                cli + ["adb-script", "--plan", str(plan_json), "--serial", "127.0.0.1:5555", "--dry-run"],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertIn("adb -s 127.0.0.1:5555 shell input motionevent DOWN", r7.stdout)

            # Zero-arg non-TTY invocation exits cleanly and prints compact quick card
            r0 = subprocess.run(cli, capture_output=True, text=True, check=True)
            self.assertIn("FROGGY GEO STUDIO", r0.stdout)
            self.assertIn("froggy studio", r0.stdout)

    def test_narrow_50_column_mobile_rendering(self) -> None:
        profile = fgs.build_device_profile("pixel-11-pro")
        pairs = fgs.parse_items_spec("Lamp Post:6, Moonflower:8, Apple Tree:2, Stone Path:4", self.catalog)
        placed = fgs.expand_spec_to_placed_items(pairs, profile=profile, simulate_scattered=True, seed=7)
        plan = fgs.optimize_layout(placed, pattern="concentric", profile=profile)
        rendered = fgs.render_ansi_island(plan, width=46, use_color=False)
        for line in rendered.splitlines():
            self.assertLessEqual(len(line), 48, f"Line exceeded 50-col portrait budget ({len(line)} chars): {line!r}")

    def test_install_script_idempotent_in_temp_home(self) -> None:
        with tempfile.TemporaryDirectory() as fake_home:
            env = {
                "PATH": "/usr/bin:/bin",
                "HOME": fake_home,
                "FROGGY_SKIP_SYSTEM_BIN": "1",
            }
            for _ in range(2):
                res = subprocess.run(
                    ["bash", str(ROOT / "install.sh")],
                    env=env,
                    capture_output=True,
                    text=True,
                    check=True,
                )
                self.assertIn("Installed short alias", res.stdout)
            fh = Path(fake_home)
            self.assertTrue((fh / ".local" / "bin" / "froggy").is_symlink())
            self.assertTrue((fh / ".local" / "bin" / "froggy-geo-studio").is_symlink())
            bashrc = (fh / ".bashrc").read_text(encoding="utf-8")
            self.assertEqual(bashrc.count('$HOME/.local/bin'), 1)


class TestPurePngVisionAndAutopilot(unittest.TestCase):
    def setUp(self) -> None:
        import froggy_autopilot as fap

        self.fap = fap
        self.catalog = fgs.Catalog.load()

    def _build_synthetic_froggy_frame(self, w: int = 336, h: int = 748) -> tuple[bytes, fgs.IslandProfile]:
        """
        Builds a synthetic Froggy's World screenshot (aspect-matched to Pixel 11 Pro)
        containing:
          - Green island turf
          - Bright red Mushroom House cap at (-0.18, -0.18)
          - 4 vibrant already-placed ornamentals on the island
          - Open bottom inventory drawer (y >= bottom_drawer_y) with 3 occupied item cards
            (slots 0, 1, 3) and 2 empty flat cards (slots 2, 4)
        """
        prof = fgs.build_device_profile(resolution=f"{w}x{h}")
        rgba = bytearray(w * h * 4)

        def set_px(x: int, y: int, r: int, g: int, b: int) -> None:
            if 0 <= x < w and 0 <= y < h:
                off = (y * w + x) * 4
                rgba[off] = r
                rgba[off + 1] = g
                rgba[off + 2] = b
                rgba[off + 3] = 255

        # Fill sky background & green island interior
        for y in range(h):
            for x in range(w):
                if y >= int(prof.bottom_drawer_y):
                    # Uniform beige bottom inventory tray background
                    set_px(x, y, 224, 214, 195)
                else:
                    u, v = prof.screen_to_island(x, y)
                    if prof.superellipse_norm(u, v) <= prof.island_radius:
                        set_px(x, y, 76, 152, 84)
                    else:
                        set_px(x, y, 130, 196, 235)

        def draw_disc(cx: float, cy: float, rad: int, rgb: tuple[int, int, int]) -> None:
            ix, iy = int(round(cx)), int(round(cy))
            for dy in range(-rad, rad + 1):
                for dx in range(-rad, rad + 1):
                    if dx * dx + dy * dy <= rad * rad:
                        set_px(ix + dx, iy + dy, *rgb)

        # Red-capped Mushroom House at (-0.18, -0.18)
        hx, hy = prof.island_to_screen(-0.18, -0.18)
        draw_disc(hx, hy, 12, (228, 42, 46))

        # 4 distinct colorful already-placed ornamentals on the island
        placed_specs = [
            (-0.42, 0.35, (245, 210, 45)),   # gold Sunflower
            (0.22, 0.40, (190, 95, 240)),    # violet Glowing Lily
            (0.30, -0.45, (60, 225, 240)),   # cyan Crystal Prism
            (-0.15, 0.58, (245, 245, 245)),  # ivory Moonflower
        ]
        for u, v, rgb in placed_specs:
            px, py = prof.island_to_screen(u, v)
            draw_disc(px, py, 7, rgb)

        # Draw 3 occupied colorful item icons in bottom inventory drawer slots 0, 1, 3 (out of 5)
        drawer_top = int(prof.bottom_drawer_y)
        drawer_h = h - drawer_top
        tray_x1 = int(w * 0.08)
        tray_x2 = int(w * 0.92)
        cell_w = (tray_x2 - tray_x1) // 5
        card_cy = drawer_top + int(drawer_h * 0.45)
        for slot_idx, rgb in ((0, (235, 165, 35)), (1, (165, 75, 235)), (3, (220, 55, 70))):
            card_cx = tray_x1 + slot_idx * cell_w + cell_w // 2
            draw_disc(card_cx, card_cy, 11, rgb)

        png_bytes = self.fap.encode_png_rgba(w, h, bytes(rgba), filter_type=4)
        return (png_bytes, prof)

    def test_pure_png_all_five_filter_modes_roundtrip(self) -> None:
        w, h = 23, 17
        raw = bytearray()
        for y in range(h):
            for x in range(w):
                raw.extend([(x * 11 + y * 7) & 0xFF, (x * 5 + y * 13) & 0xFF, (x * 19 + y * 3) & 0xFF, 255])
        for ftype in range(5):
            encoded = self.fap.encode_png_rgba(w, h, bytes(raw), filter_type=ftype)
            decoded = self.fap.decode_png_rgba(encoded, downsample=1)
            self.assertEqual(decoded.width, w)
            self.assertEqual(decoded.height, h)
            for y in range(h):
                for x in range(w):
                    off = (y * w + x) * 4
                    self.assertEqual(decoded.get_rgb_ds(x, y), (raw[off], raw[off + 1], raw[off + 2]))

    def test_vision_scanner_house_island_blobs_and_drawer_slots(self) -> None:
        png_bytes, prof = self._build_synthetic_froggy_frame()
        img = self.fap.decode_png_rgba(png_bytes, downsample=1)

        house_uv = self.fap.FroggyVisionScanner.detect_mushroom_house(img, prof)
        self.assertIsNotNone(house_uv)
        self.assertAlmostEqual(house_uv[0], -0.18, delta=0.06)
        self.assertAlmostEqual(house_uv[1], -0.18, delta=0.06)

        blobs = self.fap.FroggyVisionScanner.detect_placed_island_blobs(img, prof)
        self.assertEqual(len(blobs), 4)

        slots = self.fap.FroggyVisionScanner.detect_drawer_slots(img, prof, num_cols=5)
        self.assertEqual([s.slot_idx for s in slots], [0, 1, 3])

    def test_weather_play_button_xml_and_visual_detection(self) -> None:
        sample_xml = (
            '<hierarchy rotation="0">'
            '<node text="Weather" content-desc="Local weather" clickable="false" bounds="[40,300][1300,900]">'
            '<node text="" content-desc="Play Froggy\'s World" clickable="true" bounds="[1120,340][1240,460]" />'
            '</node></hierarchy>'
        )
        hit = self.fap.FroggyVisionScanner.find_weather_play_button(sample_xml, None, width=1344, height=2992)
        self.assertIsNotNone(hit)
        self.assertAlmostEqual(hit[0], 1180.0)
        self.assertAlmostEqual(hit[1], 400.0)

    def test_autopilot_live_flow_and_foreground_emergency_stop(self) -> None:
        png_bytes, _prof = self._build_synthetic_froggy_frame()

        class MockAdb(self.fap.AdbController):
            def __init__(self, abort_after_glides: int = 999):
                super().__init__(serial="mock-pixel:5555")
                self.actions: list[tuple] = []
                self.glides = 0
                self.abort_after_glides = abort_after_glides

            def ensure_connected(self) -> str:
                return "mock-pixel:5555"

            def get_screen_size(self) -> tuple[int, int]:
                return (336, 748)

            def get_foreground_package(self) -> str:
                if self.glides >= self.abort_after_glides:
                    return "com.google.android.apps.nexuslauncher"
                return "com.google.android.googlequicksearchbox"

            def launch_google_weather(self) -> None:
                self.actions.append(("launch_weather",))

            def uiautomator_xml(self) -> str:
                return (
                    '<hierarchy><node content-desc="Play Froggy\'s World" '
                    'clickable="true" bounds="[260,120][310,170]" /></hierarchy>'
                )

            def screencap_png(self) -> bytes:
                return png_bytes

            def tap(self, x: float, y: float) -> None:
                self.actions.append(("tap", round(x), round(y)))

            def swipe(self, x1: float, y1: float, x2: float, y2: float, duration_ms: int = 420) -> None:
                self.actions.append(("swipe", round(x1), round(y1), round(x2), round(y2)))

            def hold_and_glide(self, waypoints_px, dwell_ms: int = 220, step_ms: int = 35, steps_per_seg: int = 6) -> None:
                self.glides += 1
                self.actions.append(("glide", len(waypoints_px)))

        # 1. Complete run: auto-opens Froggy's World, scans 4 island + 3 drawer = 7 owned items, executes all moves
        mock_ok = MockAdb()
        res = self.fap.run_autopilot(
            adb=mock_ok,
            catalog=self.catalog,
            pattern="concentric",
            mode="auto",
            countdown=0,
            settle_sec=0.0,
        )
        self.assertFalse(res["aborted"])
        self.assertEqual(res["detected_island"], 4)
        self.assertEqual(res["detected_drawer"], 3)
        self.assertGreaterEqual(res["executed_moves"], 7)
        self.assertEqual(mock_ok.actions[0], ("launch_weather",))
        self.assertEqual(mock_ok.actions[1], ("tap", 285, 145))  # Tapped Weather Play button!

        # 2. Emergency stop: user swipes Home after 2 glides -> autopilot halts immediately!
        mock_stop = MockAdb(abort_after_glides=2)
        res_stop = self.fap.run_autopilot(
            adb=mock_stop,
            catalog=self.catalog,
            pattern="concentric",
            mode="auto",
            countdown=0,
            settle_sec=0.0,
        )
        self.assertTrue(res_stop["aborted"])
        self.assertEqual(res_stop["executed_moves"], 2)
        self.assertIn("nexuslauncher", res_stop["abort_reason"])


class TestQrAndAutoPairing(unittest.TestCase):
    def setUp(self) -> None:
        import froggy_autopilot as fap
        import froggy_qr as fqr

        self.fap = fap
        self.fqr = fqr

    def test_qr_png_decodes_byte_for_byte_with_zbarimg(self) -> None:
        payload = self.fqr.build_adb_qr_payload("TestPass99", service="studio-froggy")
        self.assertEqual(payload, "WIFI:T:ADB;S:studio-froggy;P:TestPass99;;")
        ansi = self.fqr.render_qr_ansi(payload, border=2)
        self.assertIn("█", ansi)

        png_bytes = self.fqr.render_qr_png(payload, scale=8, border=4)
        self.assertTrue(png_bytes.startswith(b"\x89PNG\r\n\x1a\n"))

        if Path("/usr/bin/zbarimg").is_file():
            with tempfile.NamedTemporaryFile(suffix=".png") as tf:
                tf.write(png_bytes)
                tf.flush()
                decoded = subprocess.check_output(
                    ["/usr/bin/zbarimg", "--quiet", "--raw", tf.name],
                    text=True,
                ).strip()
                self.assertEqual(decoded, payload)

    def test_async_port_diff_detects_baseline_and_new_pairing_port(self) -> None:
        import socket

        s_conn = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        s_conn.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s_conn.bind(("127.0.0.1", 0))
        s_conn.listen(4)
        p_conn = s_conn.getsockname()[1]

        s_pair = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        s_pair.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            lo = max(1024, p_conn - 150)
            hi = min(65535, p_conn + 150)
            baseline = set(
                self.fap.scan_open_tcp_ports(
                    "127.0.0.1", port_min=lo, port_max=hi, concurrency=128, timeout_sec=0.05, extra_ports=()
                )
            )
            self.assertIn(p_conn, baseline)

            # Bind second port nearby to simulate Android opening PairingServer
            p_pair = None
            for cand in range(lo, hi + 1):
                if cand in baseline:
                    continue
                try:
                    s_pair.bind(("127.0.0.1", cand))
                    s_pair.listen(4)
                    p_pair = cand
                    break
                except OSError:
                    continue
            self.assertIsNotNone(p_pair)

            after = set(
                self.fap.scan_open_tcp_ports(
                    "127.0.0.1", port_min=lo, port_max=hi, concurrency=128, timeout_sec=0.05, extra_ports=()
                )
            )
            diff = after - baseline
            self.assertIn(p_pair, diff)
        finally:
            s_conn.close()
            s_pair.close()

    def test_robust_adb_pair_stdin_fallback_and_failed_exit0_rejection(self) -> None:
        from unittest import mock

        class DummyProc:
            def __init__(self, stdout: str, stderr: str = "", returncode: int = 0):
                self.stdout = stdout
                self.stderr = stderr
                self.returncode = returncode

        # Case 1: Positional arg fails with exit 0 ("Failed:"), stdin succeeds ("Successfully paired")
        calls = []

        def fake_run(cmd, **kwargs):
            calls.append((cmd, kwargs.get("input")))
            if cmd[:2] == ["adb", "start-server"] or cmd[:2] == ["adb", "kill-server"]:
                return DummyProc("")
            if kwargs.get("input"):
                return DummyProc("Successfully paired to 192.168.0.1:37123 [guid=abc]")
            return DummyProc("Failed: Unable to start pairing client", returncode=0)

        with mock.patch.object(self.fap.subprocess, "run", side_effect=fake_run):
            ok, out = self.fap.robust_adb_pair("192.168.0.1", 37123, "123456")
            self.assertTrue(ok)
            self.assertIn("Successfully paired", out)

        # Case 2: Both return exit 0 with "Failed:" -> MUST return False (never false-positive!)
        def fake_fail(cmd, **kwargs):
            if cmd[:2] == ["adb", "start-server"] or cmd[:2] == ["adb", "kill-server"]:
                return DummyProc("")
            return DummyProc("Failed: Wrong password", returncode=0)

        with mock.patch.object(self.fap.subprocess, "run", side_effect=fake_fail):
            ok2, out2 = self.fap.robust_adb_pair("192.168.0.1", 37123, "000000")
            self.assertFalse(ok2)
            self.assertIn("Wrong password", out2)

    def test_sanitize_terminal_text_strips_touchbar_ansi_escapes(self) -> None:
        self.assertEqual(fgs.sanitize_terminal_text("\x1b[F"), "")
        self.assertEqual(fgs.sanitize_terminal_text("^[[F"), "")
        self.assertEqual(fgs.sanitize_terminal_text("  \x1b[H192.168.1.42\x1b[A\x1b[F  "), "192.168.1.42")
        self.assertEqual(fgs.sanitize_terminal_text("^[[F654321^[[H"), "654321")


class TestStudioLiveHttpApi(unittest.TestCase):
    def test_studio_http_api_status_pair_and_dry_run_autopilot(self) -> None:
        import threading
        import urllib.request
        from unittest import mock

        import froggy_autopilot as fap

        catalog = fgs.Catalog.load()
        with tempfile.TemporaryDirectory() as td:
            html_p = Path(td) / "studio.html"
            fgs.export_studio_html(html_p, catalog=catalog)
            httpd = fgs.create_studio_server(html_p, bind="127.0.0.1", port=0)
            port = httpd.server_address[1]
            t = threading.Thread(target=httpd.serve_forever, daemon=True)
            t.start()
            base = f"http://127.0.0.1:{port}"
            try:
                # 1. GET / returns updated HTML with Live Pixel Autopilot panel
                with urllib.request.urlopen(f"{base}/", timeout=5) as r0:
                    html = r0.read().decode("utf-8")
                    self.assertIn("LIVE PIXEL AUTOPILOT", html)
                    self.assertIn("pairAndConnectNow", html)

                # 2. GET /api/adb/status
                with urllib.request.urlopen(f"{base}/api/adb/status", timeout=5) as r1:
                    st = json.loads(r1.read().decode("utf-8"))
                    self.assertTrue(st["ok"])
                    self.assertEqual(st["version"], fgs.__version__)

                # 3. POST /api/adb/pair (mocked robust_adb_pair + auto_discover_and_connect)
                with (
                    mock.patch.object(fgs.shutil, "which", return_value="/usr/bin/adb"),
                    mock.patch.object(fap, "robust_adb_pair", return_value=(True, "Successfully paired")),
                    mock.patch.object(fap, "auto_discover_and_connect", return_value="192.168.1.42:41923"),
                    mock.patch.object(fap, "save_adb_config"),
                ):
                    req = urllib.request.Request(
                        f"{base}/api/adb/pair",
                        data=json.dumps({"ip": "192.168.1.42", "pair_port": "37841", "code": "654321"}).encode("utf-8"),
                        headers={"Content-Type": "application/json"},
                        method="POST",
                    )
                    with urllib.request.urlopen(req, timeout=5) as r2:
                        pr = json.loads(r2.read().decode("utf-8"))
                        self.assertTrue(pr["ok"])
                        self.assertTrue(pr["paired"])
                        self.assertTrue(pr["connected"])
                        self.assertEqual(pr["serial"], "192.168.1.42:41923")

                # 4. POST /api/autopilot/run (dry_run=True mocked)
                fake_plan = {
                    "pattern": "heart",
                    "placements": [],
                    "moves": [],
                    "metrics": {"active_moves": 0},
                }
                fake_res = {
                    "dry_run": True,
                    "detected_island": 5,
                    "detected_drawer": 3,
                    "executed_moves": 0,
                    "plan": fake_plan,
                }
                with mock.patch.object(fap, "run_autopilot", return_value=fake_res):
                    req2 = urllib.request.Request(
                        f"{base}/api/autopilot/run",
                        data=json.dumps({"pattern": "heart", "mode": "auto", "dry_run": True}).encode("utf-8"),
                        headers={"Content-Type": "application/json"},
                        method="POST",
                    )
                    with urllib.request.urlopen(req2, timeout=5) as r3:
                        ar = json.loads(r3.read().decode("utf-8"))
                        self.assertTrue(ar["ok"])
                        self.assertEqual(ar["result"]["detected_island"], 5)
                        self.assertEqual(ar["result"]["detected_drawer"], 3)
            finally:
                httpd.shutdown()
                httpd.server_close()

    def test_saturated_220_all_placed_clumped_items_never_throws(self) -> None:
        prof = fgs.build_device_profile(resolution="1344x2992")
        cats = ("day_flora", "nocturnal_flora", "statue", "structure", "tree", "recreation")
        cols = ("ivory", "gold", "violet", "cyan", "emerald", "crimson", "amber")
        placed_items = []
        for i in range(220):
            row, col = divmod(i, 15)
            u = -0.45 + (col / 14.0) * 0.90
            v = -0.45 + (row / 14.0) * 0.90
            if not prof.is_valid_spot(u, v, r=0.02, margin=0.005):
                u, v = prof.clamp_to_island(0.28 + (i % 7) * 0.03, 0.25 + ((i // 7) % 7) * 0.03, r=0.02, edge_margin=0.005)
            spec = fgs.CatalogItem(
                id=f"sat_{i}",
                name=f"Saturated Item {i}",
                aliases=[],
                category=cats[i % len(cats)],
                weather_pool="day" if i % 2 == 0 else "night",
                token_cost=10,
                footprint_radius=0.105,
                height_tier=i % 3,
                color_family=cols[i % len(cols)],
                is_living_flora=True,
                glyph="*",
            )
            placed_items.append(fgs.PlacedItem(uid=f"sat_uid_{i}", item=spec, placed=True, u=u, v=v))

        for pattern in ("concentric", "heart"):
            plan = fgs.optimize_layout(placed_items, pattern=pattern, profile=prof, symmetry=6, plane="island")
            self.assertEqual(plan["metrics"]["seeds_reverted"], 0)
            placements = plan["placements"]
            self.assertEqual(len(placements), 220)
            for i in range(220):
                ui, vi = placements[i]["target_island"]
                ri = placements[i]["footprint_radius"]
                for j in range(i + 1, 220):
                    uj, vj = placements[j]["target_island"]
                    rj = placements[j]["footprint_radius"]
                    d = math.hypot(ui - uj, vi - vj)
                    self.assertGreaterEqual(d, ri + rj - 0.002)

    def test_currency_sparkles_spawn_and_12_slot_inventory(self) -> None:
        import froggy_autopilot as fap

        w, h = 336, 748
        prof = fgs.build_device_profile(resolution=f"{w}x{h}")
        rgba_a = bytearray(w * h * 4)

        def set_px(buf: bytearray, x: int, y: int, r: int, g: int, b: int) -> None:
            if 0 <= x < w and 0 <= y < h:
                off = (y * w + x) * 4
                buf[off], buf[off + 1], buf[off + 2], buf[off + 3] = r, g, b, 255

        for y in range(h):
            for x in range(w):
                u, v = prof.screen_to_island(x, y)
                if prof.superellipse_norm(u, v) <= prof.island_radius:
                    set_px(rgba_a, x, y, 76, 152, 84)
                else:
                    set_px(rgba_a, x, y, 110, 176, 225)

        def draw_disc(buf: bytearray, cx: float, cy: float, rad: int, rgb: tuple[int, int, int]) -> None:
            ix, iy = int(round(cx)), int(round(cy))
            for dy in range(-rad, rad + 1):
                for dx in range(-rad, rad + 1):
                    if dx * dx + dy * dy <= rad * rad:
                        set_px(buf, ix + dx, iy + dy, *rgb)

        # Static flower (identical in A & B -> ignored)
        st_x, st_y = prof.island_to_screen(-0.48, 0.30)
        draw_disc(rgba_a, st_x, st_y, 7, (205, 168, 52))
        rgba_b = bytearray(rgba_a)

        # Twinkling sparkle + Sun + Moon + Waterdrop + Snowflake bobbing between A & B
        sp_x, sp_y = prof.island_to_screen(0.18, 0.44)
        for d in range(-6, 7):
            set_px(rgba_b, int(sp_x) + d, int(sp_y), 255, 245, 160)
            set_px(rgba_b, int(sp_x), int(sp_y) + d, 255, 245, 160)
            set_px(rgba_b, int(sp_x) + d, int(sp_y) + 1, 255, 245, 160)
            set_px(rgba_b, int(sp_x) + 1, int(sp_y) + d, 255, 245, 160)

        for (u, v, rgb_a, rgb_b) in (
            (0.42, 0.14, (255, 200, 30), (255, 210, 42)),    # sun
            (-0.34, 0.18, (238, 232, 162), (244, 238, 172)),  # moon
            (0.24, -0.42, (40, 164, 255), (52, 176, 255)),    # waterdrop
            (-0.08, 0.24, (230, 246, 255), (242, 250, 255)),  # snowflake
        ):
            tx, ty = prof.island_to_screen(u, v)
            draw_disc(rgba_a, tx, ty, 6, rgb_a)
            draw_disc(rgba_b, tx, ty - 2, 6, rgb_b)

        img_a = fap.decode_png_rgba(fap.encode_png_rgba(w, h, bytes(rgba_a)), downsample=1)
        img_b = fap.decode_png_rgba(fap.encode_png_rgba(w, h, bytes(rgba_b)), downsample=1)
        targets = fap.FroggyVisionScanner.detect_currency_and_sparkles(img_a, img_b, prof)
        kinds = {t.kind for t in targets}
        for req_k in ("sparkle", "sun", "moon", "waterdrop", "snowflake"):
            self.assertIn(req_k, kinds)

        # Spawned waterdrop after sparkle vanishes to turf
        rgba_post = bytearray(rgba_b)
        draw_disc(rgba_post, sp_x, sp_y, 7, (76, 152, 84))
        draw_disc(rgba_post, sp_x + 16, sp_y - 8, 6, (40, 164, 255))
        img_post = fap.decode_png_rgba(fap.encode_png_rgba(w, h, bytes(rgba_post)), downsample=1)
        spawned = fap.FroggyVisionScanner.detect_spawned_currency(img_b, img_post, prof)
        self.assertEqual(len(spawned), 1)
        self.assertEqual(spawned[0].kind, "waterdrop")

        # 12-slot 6x2 inventory grid detection
        drawer_top = int(prof.bottom_drawer_y)
        drawer_h = h - drawer_top
        for y in range(drawer_top, h):
            for x in range(w):
                set_px(rgba_a, x, y, 240, 232, 218)
        tray_x1, tray_x2 = int(w * 0.08), int(w * 0.92)
        col_w = (tray_x2 - tray_x1) / 6.0
        band_y1 = drawer_top + drawer_h * 0.08
        band_y2 = min(h * 0.888, drawer_top + drawer_h * 0.80)
        row_h = (band_y2 - band_y1) / 2.0
        for r in range(2):
            for c in range(6):
                draw_disc(rgba_a, tray_x1 + (c + 0.5) * col_w, band_y1 + (r + 0.5) * row_h, 8, (220, 60 + r * 80, 90 + c * 20))
        img_bag = fap.decode_png_rgba(fap.encode_png_rgba(w, h, bytes(rgba_a)), downsample=1)
        bag_slots = fap.FroggyVisionScanner.detect_drawer_slots(img_bag, prof, num_cols=6, num_rows=2)
        self.assertEqual(len(bag_slots), 12)

    def test_route_and_pattern_caching_telemetry_and_doctor(self) -> None:
        import io
        from contextlib import redirect_stdout

        fgs.clear_caches()
        prof = fgs.build_device_profile("pixel-11-pro")
        catalog = fgs.Catalog.load()
        spec = fgs.parse_items_spec("Lamp Post:6, Owl Statue:4, Moonflower:10, Apple Tree:4", catalog)
        placed = fgs.expand_spec_to_placed_items(spec, prof, simulate_scattered=True, seed=42)

        # 1. Route cache hits and immutability
        r1, det1 = fgs.route_around_stash((0.28, -0.58), (0.80, -0.02), 0.065, prof)
        self.assertTrue(det1)
        stats1 = fgs.get_cache_stats()
        self.assertEqual(stats1["route_misses"], 1)
        self.assertEqual(stats1["route_hits"], 0)
        r1[1] = (999.0, 999.0)
        r2, det2 = fgs.route_around_stash((0.28, -0.58), (0.80, -0.02), 0.065, prof)
        self.assertTrue(det2)
        self.assertNotEqual(r2[1], (999.0, 999.0))
        self.assertEqual(fgs.get_cache_stats()["route_hits"], 1)

        # 2. Pattern cache hit & enriched telemetry
        plan1 = fgs.optimize_layout(placed, pattern="concentric", profile=prof, symmetry=6, plane="island")
        plan2 = fgs.optimize_layout(placed, pattern="concentric", profile=prof, symmetry=6, plane="island")
        tel1 = plan1["metrics"]["telemetry"]
        tel2 = plan2["metrics"]["telemetry"]
        self.assertFalse(tel1["pattern_cache_hit"])
        self.assertTrue(tel2["pattern_cache_hit"])
        self.assertGreaterEqual(tel1["total_solve_ms"], 0.0)
        self.assertGreaterEqual(tel1["min_pairwise_clearance"], 0.004)
        self.assertGreaterEqual(tel1["min_stash_clearance"], 0.004)
        self.assertGreaterEqual(tel1["symmetry_score"], 0.0)
        self.assertLessEqual(tel1["symmetry_score"], 100.0)

        # 3. `doctor --json` runs cleanly and reports all 7 patterns
        buf = io.StringIO()
        with redirect_stdout(buf):
            rc = fgs.main(["doctor", "--json"])
        self.assertEqual(rc, 0)
        doc = json.loads(buf.getvalue())
        self.assertEqual(doc["status"], "ok")
        self.assertEqual(doc["version"], fgs.__version__)
        self.assertEqual(len(doc["patterns"]), 7)
        self.assertTrue(all(v["ok"] for v in doc["patterns"].values()))

    def test_autopilot_sweep_mode_and_png_bomb_guard(self) -> None:
        import struct
        import zlib
        import froggy_autopilot as fap

        # Oversized PNG header must be rejected before zlib decompression
        ihdr_data = struct.pack(">IIBBBBB", 20000, 20000, 8, 6, 0, 0, 0)
        crc = zlib.crc32(b"IHDR" + ihdr_data) & 0xFFFFFFFF
        fake_png = b"\x89PNG\r\n\x1a\n" + struct.pack(">I", len(ihdr_data)) + b"IHDR" + ihdr_data + struct.pack(">I", crc)
        with self.assertRaises(ValueError):
            fap.decode_png_rgba(fake_png)

        # Small 16x16 IHDR paired with a multi-MB compressed-zero IDAT zlib bomb must be rejected cleanly
        def _chunk(ctype: bytes, data: bytes) -> bytes:
            return struct.pack(">I", len(data)) + ctype + data + struct.pack(">I", zlib.crc32(ctype + data) & 0xFFFFFFFF)

        small_ihdr = struct.pack(">IIBBBBB", 16, 16, 8, 6, 0, 0, 0)
        bomb_idat = zlib.compress(b"\x00" * (2 * 1024 * 1024), level=9)
        bomb_png = b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", small_ihdr) + _chunk(b"IDAT", bomb_idat) + _chunk(b"IEND", b"")
        with self.assertRaises(ValueError):
            fap.decode_png_rgba(bomb_png)

        # Superellipse diagonal boundary at exponent == 2.0 must never fast-accept outside limit
        p_circ = fgs.build_device_profile(resolution="1344x2992")
        p_circ.island_exponent = 2.0
        lim = p_circ.island_radius - 0.004
        diag_outside = (lim / math.sqrt(2.0)) + 1e-12
        self.assertFalse(p_circ.is_inside_island(diag_outside, diag_outside, 0.0, 0.004))

        # Changing island_exponent must separate route & pattern cache keys (no stale hits)
        fgs.clear_caches()
        prof_a = fgs.build_device_profile(resolution="1344x2992")
        prof_b = fgs.build_device_profile(resolution="1344x2992")
        prof_b.island_exponent = 2.0
        fgs.route_around_stash((0.28, -0.58), (0.80, -0.02), 0.065, prof_a)
        fgs.route_around_stash((0.28, -0.58), (0.80, -0.02), 0.065, prof_b)
        st_cache = fgs.get_cache_stats()
        self.assertEqual(st_cache["route_misses"], 2)
        self.assertEqual(st_cache["route_hits"], 0)

        # Verify mode="sweep" actually populates items and returns telemetry in dry_run
        w, h = 336, 748
        prof = fgs.build_device_profile(resolution=f"{w}x{h}")
        rgba = bytearray(w * h * 4)
        for y in range(h):
            for x in range(w):
                off = (y * w + x) * 4
                if y >= int(prof.bottom_drawer_y):
                    rgba[off : off + 4] = bytes((235, 230, 220, 255))
                else:
                    rgba[off : off + 4] = bytes((95, 166, 88, 255))
        # Paint 2 island items + 1 drawer card
        for cx, cy, col in (
            (*prof.island_to_screen(0.30, 0.25), (255, 210, 70)),
            (*prof.island_to_screen(-0.42, 0.32), (170, 70, 190)),
            (w * 0.16, prof.bottom_drawer_y + (h - prof.bottom_drawer_y) * 0.45, (216, 27, 96)),
        ):
            ix, iy = int(round(cx)), int(round(cy))
            for dy in range(-12, 13):
                for dx in range(-12, 13):
                    if dx * dx + dy * dy <= 144 and 0 <= ix + dx < w and 0 <= iy + dy < h:
                        off = ((iy + dy) * w + (ix + dx)) * 4
                        rgba[off : off + 4] = bytes((*col, 255))
        sample_png = fap.encode_png_rgba(w, h, bytes(rgba))

        class FakeAdb:
            def ensure_connected(self) -> str:
                return "127.0.0.1:5555"

            def get_screen_size(self) -> tuple[int, int]:
                return (w, h)

            def assert_froggy_foreground(self) -> str:
                return "com.google.android.googlequicksearchbox"

            def uiautomator_xml(self) -> str:
                return ""

            def tap(self, _x: float, _y: float) -> None:
                pass

            def screencap_png(self) -> bytes:
                return sample_png

        res = fap.run_autopilot(
            adb=FakeAdb(),
            catalog=fgs.Catalog.load(),
            pattern="concentric",
            mode="sweep",
            skip_launch=True,
            countdown=0,
            settle_sec=0.0,
            dry_run=True,
        )
        self.assertTrue(res["dry_run"])
        self.assertGreaterEqual(res["detected_island"], 2)
        self.assertGreaterEqual(res["detected_drawer"], 1)
        self.assertIn("telemetry", res)
        self.assertGreaterEqual(res["telemetry"]["solve_ms"], 0.0)


class TestBenchmarkAndSvgExporter(unittest.TestCase):
    def setUp(self) -> None:
        self.catalog = fgs.Catalog.load()
        self.profile = fgs.build_device_profile("pixel-11-pro")

    def test_benchmark_cli_json_determinism_and_cold_mode(self) -> None:
        import io
        from contextlib import redirect_stdout

        buf1 = io.StringIO()
        with redirect_stdout(buf1):
            rc1 = fgs.main(["benchmark", "--patterns", "concentric,hex-lattice,star-rose", "--rounds", "2", "--seed", "42", "--json"])
        self.assertEqual(rc1, 0)
        rep1 = json.loads(buf1.getvalue())

        self.assertEqual(rep1["version"], fgs.__version__)
        self.assertEqual(rep1["status"], "ok")
        self.assertTrue(rep1["ok"])
        self.assertEqual(rep1["mode"], "cold+warm")
        self.assertEqual(list(rep1["patterns"].keys()), ["concentric", "hex-lattice", "star-rose"])
        self.assertTrue(rep1["summary"]["deterministic_all"])
        self.assertEqual(rep1["summary"]["total_collisions"], 0)
        self.assertEqual(rep1["summary"]["total_seeds_reverted"], 0)
        self.assertEqual(rep1["summary"]["patterns_passed"], 3)

        for pat, row in rep1["patterns"].items():
            self.assertTrue(row["ok"], f"Pattern {pat} failed benchmark")
            self.assertTrue(row["deterministic"])
            self.assertEqual(len(row["round_ms"]), 2)
            self.assertGreaterEqual(row["cold_ms"], 0.0)
            self.assertIsNotNone(row["warm_mean_ms"])
            self.assertGreaterEqual(row["warm_mean_ms"], 0.0)
            self.assertGreaterEqual(row["pattern_cache_hits"], 1)
            self.assertEqual(row["collisions"], 0)
            self.assertEqual(row["house_violations"], 0)
            self.assertEqual(row["stash_violations"], 0)
            self.assertEqual(row["island_escapes"], 0)
            self.assertGreaterEqual(row["symmetry_score"], 0.0)
            self.assertLessEqual(row["symmetry_score"], 100.0)

        # Second invocation with identical seed must reproduce identical deterministic metrics
        buf2 = io.StringIO()
        with redirect_stdout(buf2):
            rc2 = fgs.main(["benchmark", "--patterns", "concentric,hex-lattice,star-rose", "--rounds", "2", "--seed", "42", "--json"])
        self.assertEqual(rc2, 0)
        rep2 = json.loads(buf2.getvalue())
        for pat in ("concentric", "hex-lattice", "star-rose"):
            for key in (
                "active_moves",
                "cycles_broken",
                "stash_detours",
                "symmetry_score",
                "min_pairwise_clearance",
                "min_house_clearance",
                "min_stash_clearance",
                "collisions",
            ):
                self.assertEqual(rep1["patterns"][pat][key], rep2["patterns"][pat][key], f"Drift in {pat}.{key}")

        # --cold mode clears cache every round so warm_mean_ms is None & pattern_cache_hits == 0
        buf_cold = io.StringIO()
        with redirect_stdout(buf_cold):
            rc_cold = fgs.main(["benchmark", "--patterns", "heart", "--rounds", "2", "--cold", "--json"])
        self.assertEqual(rc_cold, 0)
        rep_cold = json.loads(buf_cold.getvalue())
        self.assertEqual(rep_cold["mode"], "cold")
        self.assertIsNone(rep_cold["patterns"]["heart"]["warm_mean_ms"])
        self.assertEqual(rep_cold["patterns"]["heart"]["pattern_cache_hits"], 0)

        # Human-readable table output works cleanly (including case-insensitive --patterns)
        buf_txt = io.StringIO()
        with redirect_stdout(buf_txt):
            rc_txt = fgs.main(["benchmark", "--patterns", "Diamond-Grid,CONCENTRIC", "--rounds", "1"])
        self.assertEqual(rc_txt, 0)
        self.assertIn("diamond-grid", buf_txt.getvalue())
        self.assertIn("concentric", buf_txt.getvalue())
        self.assertIn("Summary:", buf_txt.getvalue())

    def test_benchmark_rejects_invalid_arguments(self) -> None:
        import io
        from contextlib import redirect_stderr

        with tempfile.TemporaryDirectory() as td:
            td_p = Path(td)
            existing_dir = td_p / "adir"
            existing_dir.mkdir()
            existing_file = td_p / "afile.txt"
            existing_file.write_text("hi", encoding="utf-8")

            bad_invocations = [
                ["benchmark", "--rounds", "0"],
                ["benchmark", "--rounds", "-3"],
                ["benchmark", "--rounds", "51"],
                ["benchmark", "--patterns", "not-a-pattern"],
                ["benchmark", "--patterns", "concentric,"],
                ["benchmark", "--patterns", ""],
                ["benchmark", "--symmetry", "0"],
                ["benchmark", "--symmetry", "25"],
                ["benchmark", "--export-svg", str(existing_dir)],
                ["benchmark", "--export-svg-dir", str(existing_file)],
                ["benchmark", "--export-svg", str(td_p / "one.svg"), "--export-svg-dir", str(td_p / "many")],
                ["demo", "--symmetry", "0"],
                ["demo", "--export-svg", str(existing_dir)],
                ["plan", "--items", "Lamp Post:2", "--symmetry", "0"],
                ["plan", "--items", "Lamp Post:2", "--export-svg", str(existing_dir)],
            ]
            for argv in bad_invocations:
                err = io.StringIO()
                with redirect_stderr(err):
                    rc = fgs.main(argv)
                self.assertEqual(rc, 2, f"Expected exit 2 for {argv}, got {rc}")
                self.assertIn("error:", err.getvalue())

    def test_render_layout_svg_xml_validity_escaping_and_atomic_export(self) -> None:
        import copy
        import io
        import xml.etree.ElementTree as ET
        from contextlib import redirect_stdout

        pairs = fgs.parse_items_spec(
            "Lamp Post:4, Owl Statue:2, Apple Tree:2, Moonflower:6, Stone Path:4",
            self.catalog,
        )
        placed = fgs.expand_spec_to_placed_items(pairs, profile=self.profile, simulate_scattered=True, seed=19)
        plan = fgs.optimize_layout(placed, pattern="concentric", profile=self.profile, symmetry=6, plane="island")

        # Inject a synthetic Stash detour move, XML-special & XML-1.0 illegal control characters
        plan_copy = copy.deepcopy(plan)
        plan_copy["placements"][0]["name"] = 'Moon & <Star>\x00\x0b\x1b[31m "Special" \'Pad\''
        plan_copy["placements"][0]["glyph"] = "<\x07&>"
        p0 = list(self.profile.island_to_screen(0.28, -0.58))
        p1 = list(self.profile.island_to_screen(0.55, -0.62))
        p2 = list(self.profile.island_to_screen(0.80, -0.02))
        plan_copy["moves"].append(
            {
                "step": 999,
                "action": "STAGE",
                "uid": "synth_detour",
                "item_name": "Detour & Stage <Test>",
                "stash_detour": True,
                "waypoints_screen": [p0, p1, p2],
                "waypoints_island": [[0.28, -0.58], [0.55, -0.62], [0.80, -0.02]],
            }
        )
        snapshot_before = copy.deepcopy(plan_copy)

        svg_str = fgs.render_layout_svg(
            plan_copy,
            width=960,
            height=2136,
            title='Layout\x00\x0b\x1b[32m <Test> & "Preview"\x1f',
        )
        # Input plan_result must never be mutated
        self.assertEqual(plan_copy, snapshot_before)
        # Illegal XML 1.0 control bytes must be stripped cleanly
        self.assertNotIn("\x00", svg_str)
        self.assertNotIn("\x0b", svg_str)
        self.assertNotIn("\x1b", svg_str)

        # Must parse as strictly valid XML SVG with expected vector geometry layers
        root = ET.fromstring(svg_str)
        self.assertTrue(root.tag.endswith("}svg"))
        self.assertEqual(root.attrib["width"], "960")
        self.assertEqual(root.attrib["height"], "2136")
        self.assertIn("viewBox", root.attrib)
        self.assertNotIn("https://", svg_str)
        self.assertNotIn("http://fonts", svg_str)

        ids = {el.attrib.get("id") for el in root.iter() if "id" in el.attrib}
        for req_id in (
            "island-boundary",
            "isometric-grid",
            "house-core",
            "house-clearance-ring",
            "stash-core",
            "stash-clearance-ring",
            "layer-routes",
            "layer-placements",
            "legend",
        ):
            self.assertIn(req_id, ids, f"Missing expected SVG element id={req_id}")

        classes = {el.attrib.get("class") for el in root.iter() if "class" in el.attrib}
        for req_cls in ("item-pad", "item-clearance", "route-detour", "detour-waypoint", "nursery-spot"):
            self.assertIn(req_cls, classes, f"Missing expected SVG class={req_cls}")

        # Non-finite / bool profile fields and non-finite target_screen placements must NEVER emit NaN/Inf or misplot
        self.assertEqual(fgs._finite_float(True, 9.0), 9.0)
        self.assertEqual(fgs._finite_float(False, 9.0), 9.0)
        bad_plan = copy.deepcopy(plan)
        bad_plan["profile"]["sx"] = float("inf")
        bad_plan["profile"]["sy"] = -10.0
        bad_plan["profile"]["width"] = True
        bad_plan["profile"]["island_exponent"] = 99999.0
        bad_plan["profile"]["house"] = {"u": float("nan"), "v": float("inf"), "r": -2.0, "buffer": float("nan")}
        bad_plan["profile"]["stash"] = {"u": 0.6, "v": -0.3, "r": float("nan"), "buffer": float("inf")}
        bad_plan["placements"].append(
            {
                "uid": "nan_pad",
                "name": "Bad NaN Pad",
                "glyph": "X",
                "color_family": "gold",
                "footprint_radius": 0.05,
                "target_screen": [float("nan"), 100.0],
            }
        )
        bad_plan["placements"].append(
            {
                "uid": "bool_pad",
                "name": "Bad Bool Pad",
                "glyph": "B",
                "color_family": "gold",
                "footprint_radius": 0.05,
                "target_screen": [True, 100.0],
            }
        )
        bad_svg = fgs.render_layout_svg(bad_plan)
        bad_root = ET.fromstring(bad_svg)
        self.assertNotIn("nan", bad_svg.lower())
        self.assertNotIn("inf", bad_svg.lower())
        pad_count = sum(1 for el in bad_root.iter() if el.attrib.get("class") == "item-pad")
        self.assertEqual(pad_count, len(plan["placements"]))

        # Empty placements & empty moves still produce valid XML SVG
        empty_plan = {
            "version": fgs.__version__,
            "pattern": "concentric",
            "plane": "island",
            "symmetry": 6,
            "profile": self.profile.to_dict(),
            "placements": [],
            "moves": [],
            "metrics": {"active_moves": 0, "stash_detours": 0, "cycles_broken": 0, "seeds_reverted": 0},
        }
        empty_root = ET.fromstring(fgs.render_layout_svg(empty_plan))
        self.assertTrue(empty_root.tag.endswith("}svg"))

        # Invalid width/height rejected cleanly
        with self.assertRaises(ValueError):
            fgs.render_layout_svg(plan, width=0)
        with self.assertRaises(ValueError):
            fgs.render_layout_svg(plan, height=-100)

        # Atomic export via export_svg & benchmark --export-svg / --export-svg-dir (separately) in /tmp
        with tempfile.TemporaryDirectory() as td:
            td_p = Path(td)
            single_svg = td_p / "nested" / "preview.svg"
            fgs.export_svg(plan, single_svg)
            self.assertTrue(single_svg.exists())
            ET.fromstring(single_svg.read_text(encoding="utf-8"))
            self.assertEqual([p.name for p in single_svg.parent.iterdir()], ["preview.svg"])

            bench_single = td_p / "first.svg"
            buf_single = io.StringIO()
            with redirect_stdout(buf_single):
                rc_s = fgs.main([
                    "benchmark",
                    "--patterns", "concentric,phyllotaxis",
                    "--rounds", "1",
                    "--export-svg", str(bench_single),
                    "--json",
                ])
            self.assertEqual(rc_s, 0)
            rep_s = json.loads(buf_single.getvalue())
            self.assertTrue(bench_single.exists())
            ET.fromstring(bench_single.read_text(encoding="utf-8"))
            self.assertEqual(rep_s["exported_svgs"], {"concentric": str(bench_single)})

            svg_dir = td_p / "bench_svgs"
            buf_dir = io.StringIO()
            with redirect_stdout(buf_dir):
                rc_d = fgs.main([
                    "benchmark",
                    "--patterns", "concentric,phyllotaxis",
                    "--rounds", "1",
                    "--export-svg-dir", str(svg_dir),
                    "--json",
                ])
            self.assertEqual(rc_d, 0)
            rep_d = json.loads(buf_dir.getvalue())
            self.assertTrue((svg_dir / "concentric.svg").exists())
            self.assertTrue((svg_dir / "phyllotaxis.svg").exists())
            ET.fromstring((svg_dir / "phyllotaxis.svg").read_text(encoding="utf-8"))
            self.assertEqual(
                rep_d["exported_svgs"],
                {
                    "concentric": str(svg_dir / "concentric.svg"),
                    "phyllotaxis": str(svg_dir / "phyllotaxis.svg"),
                },
            )


if __name__ == "__main__":
    unittest.main()
