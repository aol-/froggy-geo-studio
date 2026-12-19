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


if __name__ == "__main__":
    unittest.main()
