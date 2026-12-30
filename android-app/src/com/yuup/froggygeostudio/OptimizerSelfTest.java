package com.yuup.froggygeostudio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Pure-JVM verification suite for FroggyCore (runs automatically inside build_apk.sh
 * before compiling DEX / packaging APK).
 */
public final class OptimizerSelfTest {

    private static int passed = 0;

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERTION FAILED: " + msg);
    }

    private static void testHungarianBruteForce() {
        Random rng = new Random(1337L);
        for (int trial = 0; trial < 20; trial++) {
            int n = 6;
            double[][] mat = new double[n][n];
            for (int r = 0; r < n; r++) {
                for (int c = 0; c < n; c++) {
                    mat[r][c] = rng.nextDouble() * 200.0 - 40.0; // includes negative costs
                }
            }
            FroggyCore.HungarianResult res = FroggyCore.hungarianMinCost(mat);
            double brute = bruteForceMin(mat, 0, new boolean[n]);
            assertTrue(Math.abs(res.totalCost - brute) < 1e-6,
                    "Hungarian cost " + res.totalCost + " != brute-force " + brute);
            boolean[] seen = new boolean[n];
            for (int c : res.assignment) {
                assertTrue(c >= 0 && c < n && !seen[c], "Invalid Hungarian permutation");
                seen[c] = true;
            }
        }
        // Rectangular matrix (3x5)
        double[][] rect = new double[][] {
                { 10, 2, 8, 9, 4 },
                { 7, 15, 3, 12, 6 },
                { 9, 5, 11, 1, 8 }
        };
        FroggyCore.HungarianResult rRes = FroggyCore.hungarianMinCost(rect);
        assertTrue(Math.abs(rRes.totalCost - 6.0) < 1e-6, "Rectangular Hungarian failed: " + rRes.totalCost);
        passed++;
        System.out.println("[PASS] testHungarianBruteForce (20 random 6x6 + rectangular)");
    }

    private static double bruteForceMin(double[][] mat, int row, boolean[] used) {
        if (row == mat.length) return 0.0;
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < mat[row].length; c++) {
            if (!used[c]) {
                used[c] = true;
                double val = mat[row][c] + bruteForceMin(mat, row + 1, used);
                if (val < best) best = val;
                used[c] = false;
            }
        }
        return best;
    }

    private static void testAllSevenPatternsBothPlanes() {
        FroggyCore.IslandProfile profile = FroggyCore.buildDeviceProfile(1344, 2992);
        List<FroggyCore.PlacedItem> items = new ArrayList<>();
        String[] cats = new String[] { "day_flora", "nocturnal_flora", "statue", "structure", "tree", "recreation" };
        String[] cols = new String[] { "ivory", "gold", "violet", "cyan", "emerald", "crimson" };
        Random rng = new Random(42L);
        for (int i = 0; i < 18; i++) {
            double r = (i % 5 == 0) ? 0.085 : 0.060;
            FroggyCore.ItemSpec spec = new FroggyCore.ItemSpec(
                    "it_" + i, "Item " + i, cats[i % cats.length],
                    (i % 2 == 0) ? "day" : "night", r, (i % 3), cols[i % cols.length], true
            );
            boolean placed = i < 12;
            double su = 0.0, sv = 0.0;
            if (placed) {
                for (int tries = 0; tries < 200; tries++) {
                    double u = -0.80 + rng.nextDouble() * 1.60;
                    double v = -0.80 + rng.nextDouble() * 1.60;
                    if (profile.isValidSpot(u, v, r, 0.015)) {
                        boolean ok = true;
                        for (FroggyCore.PlacedItem ex : items) {
                            if (ex.placed && Math.hypot(u - ex.startU, v - ex.startV) < r + ex.item.footprintRadius + 0.015) {
                                ok = false;
                                break;
                            }
                        }
                        if (ok) {
                            su = u;
                            sv = v;
                            break;
                        }
                    }
                }
            }
            items.add(new FroggyCore.PlacedItem("uid_" + i, spec, placed, su, sv));
        }

        for (String pattern : FroggyCore.PATTERNS) {
            for (String plane : new String[] { "island", "screen" }) {
                FroggyCore.OptimizationPlan plan = FroggyCore.optimizeLayout(items, pattern, profile, 6, plane);
                assertTrue(plan.seedsReverted == 0, pattern + "/" + plane + " reverted seeds!");
                assertTrue(plan.finalTargetsIsland.size() == items.size(), "Target count mismatch");

                // Verify zero overlaps, zero house/stash collisions, and island containment
                for (int i = 0; i < items.size(); i++) {
                    double u = plan.finalTargetsIsland.get(i)[0];
                    double v = plan.finalTargetsIsland.get(i)[1];
                    double ri = plan.finalRadii.get(i);
                    assertTrue(profile.isInsideIsland(u, v, ri, 0.005),
                            pattern + "/" + plane + " escaped island at " + u + "," + v);
                    assertTrue(profile.houseClearance(u, v, ri) >= 0.005,
                            pattern + "/" + plane + " overlapped Mushroom House");
                    assertTrue(profile.stashClearance(u, v, ri) >= 0.005,
                            pattern + "/" + plane + " overlapped Stash hazard");
                    for (int j = i + 1; j < items.size(); j++) {
                        double u2 = plan.finalTargetsIsland.get(j)[0];
                        double v2 = plan.finalTargetsIsland.get(j)[1];
                        double rj = plan.finalRadii.get(j);
                        double d = Math.hypot(u - u2, v - v2);
                        assertTrue(d >= ri + rj + 0.008,
                                pattern + "/" + plane + " pairwise overlap d=" + d + " < " + (ri + rj + 0.008));
                    }
                }
            }
        }
        passed++;
        System.out.println("[PASS] testAllSevenPatternsBothPlanes (14 pattern/plane combos verified collision-free)");
    }

    private static void testNurseryCycleBreaking() {
        FroggyCore.IslandProfile profile = FroggyCore.buildDeviceProfile(1344, 2992);
        FroggyCore.ItemSpec a = new FroggyCore.ItemSpec("a", "Moonflower A", "nocturnal_flora", "night", 0.065, 1, "ivory", true);
        FroggyCore.ItemSpec b = new FroggyCore.ItemSpec("b", "Glowing Lily B", "nocturnal_flora", "night", 0.065, 1, "cyan", true);
        FroggyCore.ItemSpec c = new FroggyCore.ItemSpec("c", "Lotus C", "nocturnal_flora", "night", 0.065, 1, "violet", true);

        double[] p1 = new double[] { -0.45, 0.35 };
        double[] p2 = new double[] { 0.15, 0.45 };
        double[] p3 = new double[] { -0.10, 0.60 };

        List<FroggyCore.PlacedItem> items = Arrays.asList(
                new FroggyCore.PlacedItem("a_1", a, true, p1[0], p1[1]),
                new FroggyCore.PlacedItem("b_1", b, true, p2[0], p2[1]),
                new FroggyCore.PlacedItem("c_1", c, true, p3[0], p3[1])
        );
        // Force a 3-cycle: A->p2, B->p3, C->p1
        List<double[]> targets = Arrays.asList(p2, p3, p1);
        FroggyCore.OptimizationPlan plan = FroggyCore.sequenceMovesDirect(items, targets, profile);

        assertTrue(plan.cyclesBroken >= 1, "Expected nursery cycle break on 3-cycle swap");
        assertTrue(plan.seedsReverted == 0, "Expected 0 seeds reverted");
        boolean sawStage = false, sawUnstage = false;
        for (FroggyCore.MoveStep mv : plan.moves) {
            if ("STAGE".equals(mv.action)) sawStage = true;
            if ("UNSTAGE".equals(mv.action)) sawUnstage = true;
            assertTrue(mv.seedSafe, "Move not seed-safe");
        }
        assertTrue(sawStage && sawUnstage, "Expected both STAGE and UNSTAGE moves");
        passed++;
        System.out.println("[PASS] testNurseryCycleBreaking (3-cycle broken cleanly via nursery spot)");
    }

    private static void testStashHazardDetour() {
        FroggyCore.IslandProfile profile = FroggyCore.buildDeviceProfile(1344, 2992);
        // Drag straight across Stash at (0.62, -0.32)
        double[] start = new double[] { 0.28, -0.58 };
        double[] end = new double[] { 0.80, -0.02 };
        double rItem = 0.065;
        FroggyCore.StashRoute route = FroggyCore.routeAroundStash(start, end, rItem, profile);

        assertTrue(route.detoured, "Expected Stash detour to trigger");
        assertTrue(route.waypointsIsland.size() >= 3, "Expected intermediate detour waypoint(s)");
        double minAllowed = profile.stash.effectiveR() + rItem;
        for (int k = 0; k < route.waypointsIsland.size() - 1; k++) {
            double[] a = route.waypointsIsland.get(k);
            double[] b = route.waypointsIsland.get(k + 1);
            double segDist = FroggyCore.pointToSegmentDistance(profile.stash.u, profile.stash.v, a[0], a[1], b[0], b[1]);
            assertTrue(segDist >= minAllowed, "Detour segment clipped Stash: " + segDist + " < " + minAllowed);
        }
        passed++;
        System.out.println("[PASS] testStashHazardDetour (all segments clear Stash >= " + String.format("%.3f", minAllowed) + ")");
    }

    private static void drawDisc(int[] buf, int w, int h, double cx, double cy, double rad, int argb) {
        int x1 = Math.max(0, (int) Math.floor(cx - rad));
        int x2 = Math.min(w - 1, (int) Math.ceil(cx + rad));
        int y1 = Math.max(0, (int) Math.floor(cy - rad));
        int y2 = Math.min(h - 1, (int) Math.ceil(cy + rad));
        for (int y = y1; y <= y2; y++) {
            for (int x = x1; x <= x2; x++) {
                if (Math.hypot(x - cx, y - cy) <= rad) {
                    buf[y * w + x] = argb;
                }
            }
        }
    }

    private static void drawRect(int[] buf, int w, int h, int x1, int y1, int x2, int y2, int argb) {
        for (int y = Math.max(0, y1); y < Math.min(h, y2); y++) {
            for (int x = Math.max(0, x1); x < Math.min(w, x2); x++) {
                buf[y * w + x] = argb;
            }
        }
    }

    private static void testSyntheticArgbVision() {
        int w = 672, h = 1496; // half-res Pixel 11 Pro aspect for fast synthetic test
        FroggyCore.IslandProfile profile = FroggyCore.buildDeviceProfile(w, h);
        int[] frame = new int[w * h];
        // Fill emerald island turf
        Arrays.fill(frame, 0xFF5FA658);
        // Draw flat bottom inventory drawer background
        drawRect(frame, w, h, 0, (int) profile.bottomDrawerY, w, h, 0xFFECE6D8);

        // Draw Mushroom House bright red cap slightly offset from default (-0.12, -0.22)
        double[] houseScreen = profile.islandToScreen(-0.12, -0.22);
        drawDisc(frame, w, h, houseScreen[0], houseScreen[1], 24.0, 0xFFE53935);

        // Draw 4 distinct colored ornamentals placed on island
        double[][] blobUvs = new double[][] {
                { 0.30, 0.25 },
                { -0.45, 0.35 },
                { 0.10, -0.55 },
                { -0.10, 0.55 }
        };
        int[] blobCols = new int[] { 0xFFFFD54F, 0xFFAB47BC, 0xFF29B6F6, 0xFFFFF8E1 };
        for (int i = 0; i < blobUvs.length; i++) {
            double[] xy = profile.islandToScreen(blobUvs[i][0], blobUvs[i][1]);
            drawDisc(frame, w, h, xy[0], xy[1], 14.0, blobCols[i]);
        }

        // Draw 3 occupied drawer item icons in columns 0, 1, 3 (leaving 2 and 4 empty)
        int drawerTop = (int) profile.bottomDrawerY;
        int drawerH = h - drawerTop;
        int trayX1 = (int) (w * 0.08);
        int trayX2 = (int) (w * 0.92);
        int cellW = (trayX2 - trayX1) / 5;
        int cy = (int) (drawerTop + drawerH * 0.45);
        int[] occupiedCols = new int[] { 0, 1, 3 };
        int[] cardColors = new int[] { 0xFFD81B60, 0xFF00ACC1, 0xFFFFB300 };
        for (int i = 0; i < occupiedCols.length; i++) {
            int cx = trayX1 + occupiedCols[i] * cellW + cellW / 2;
            drawDisc(frame, w, h, cx, cy, 22.0, cardColors[i]);
        }

        FroggyCore.VisionScanResult scan = FroggyCore.scanArgbFrame(frame, w, h, 2, profile, true, true);
        assertTrue(scan.houseCalibrated, "Expected Mushroom House auto-calibration to succeed");
        assertTrue(Math.hypot(scan.calibratedProfile.house.u - (-0.12), scan.calibratedProfile.house.v - (-0.22)) < 0.06,
                "Calibrated house position drifted too far");
        assertTrue(scan.islandItems.size() == 4, "Expected 4 placed island blobs, got " + scan.islandItems.size());
        assertTrue(scan.drawerSlots.size() == 3, "Expected 3 occupied drawer cards, got " + scan.drawerSlots.size());

        // Test Google Weather green Play badge detection
        int[] weatherFrame = new int[w * h];
        Arrays.fill(weatherFrame, 0xFF1F242D);
        int badgeX = (int) (w * 0.82);
        int badgeY = (int) (h * 0.32);
        drawDisc(weatherFrame, w, h, badgeX, badgeY, 20.0, 0xFF34A853);
        FroggyCore.GreenBadgeHit hit = FroggyCore.findGreenPlayBadge(weatherFrame, w, h, 2);
        assertTrue(hit != null, "Expected green Play badge detection");
        assertTrue(Math.hypot(hit.screenX - badgeX, hit.screenY - badgeY) < 10.0,
                "Green Play badge centroid inaccurate: " + hit.screenX + "," + hit.screenY);

        passed++;
        System.out.println("[PASS] testSyntheticArgbVision (house + 4 blobs + 3 drawer cards + Play badge)");
    }

    private static void drawLine(int[] buf, int w, int h, double x1, double y1, double x2, double y2, int thickness, int argb) {
        int steps = Math.max(1, (int) Math.ceil(Math.hypot(x2 - x1, y2 - y1)));
        int half = Math.max(0, thickness / 2);
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int px = (int) Math.round(x1 + (x2 - x1) * t);
            int py = (int) Math.round(y1 + (y2 - y1) * t);
            for (int dy = -half; dy <= half; dy++) {
                for (int dx = -half; dx <= half; dx++) {
                    int nx = px + dx, ny = py + dy;
                    if (nx >= 0 && nx < w && ny >= 0 && ny < h) {
                        buf[ny * w + nx] = argb;
                    }
                }
            }
        }
    }

    private static void drawIslandClippedLine(
            int[] buf, int w, int h, FroggyCore.IslandProfile prof,
            double x1, double y1, double x2, double y2, int thickness, int argb) {
        int steps = Math.max(1, (int) Math.ceil(Math.hypot(x2 - x1, y2 - y1)));
        int half = Math.max(0, thickness / 2);
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int px = (int) Math.round(x1 + (x2 - x1) * t);
            int py = (int) Math.round(y1 + (y2 - y1) * t);
            for (int dy = -half; dy <= half; dy++) {
                for (int dx = -half; dx <= half; dx++) {
                    int nx = px + dx, ny = py + dy;
                    if (nx >= 0 && nx < w && ny >= 0 && ny < h) {
                        double[] uv = prof.screenToIsland(nx, ny);
                        if (prof.superellipseNorm(uv[0], uv[1]) <= prof.islandRadius) {
                            buf[ny * w + nx] = argb;
                        }
                    }
                }
            }
        }
    }

    private static void testYellowGridDoesNotMergeIslandItems() {
        int w = 672, h = 1496;
        FroggyCore.IslandProfile profile = FroggyCore.buildDeviceProfile(w, h);
        int[] frame = new int[w * h];
        // Ocean backdrop
        Arrays.fill(frame, 0xFF3E7FA5);
        // Fill island turf superellipse
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double[] uv = profile.screenToIsland(x, y);
                if (profile.superellipseNorm(uv[0], uv[1]) <= profile.islandRadius) {
                    frame[y * w + x] = 0xFF5FA658;
                }
            }
        }
        // Draw bright 2px yellow isometric placement grid lines clipped to the island superellipse!
        for (double u = -0.8; u <= 0.85; u += 0.16) {
            double[] a = profile.islandToScreen(u, -0.85);
            double[] b = profile.islandToScreen(u, 0.85);
            drawIslandClippedLine(frame, w, h, profile, a[0], a[1], b[0], b[1], 2, 0xFFF4D03F);
            double[] c = profile.islandToScreen(-0.85, u);
            double[] d = profile.islandToScreen(0.85, u);
            drawIslandClippedLine(frame, w, h, profile, c[0], c[1], d[0], d[1], 2, 0xFFF4D03F);
        }
        // Draw Mushroom House
        double[] houseScreen = profile.islandToScreen(-0.18, -0.18);
        drawDisc(frame, w, h, houseScreen[0], houseScreen[1], 24.0, 0xFFE53935);

        // Draw 6 distinct ornamentals (including pastel, gold, and dark telescope) directly ON the grid lines
        double[][] uvs = new double[][] {
                { 0.24, 0.24 },  // telescope (dark steel)
                { -0.48, 0.32 }, // gold flower
                { 0.16, -0.48 }, // pastel pink flower
                { -0.16, 0.56 }, // cyan lily
                { 0.42, 0.08 },  // violet bush
                { -0.48, -0.48 } // ivory statue
        };
        int[] cols = new int[] { 0xFF37474F, 0xFFFFD54F, 0xFFF48FB1, 0xFF29B6F6, 0xFF8E24AA, 0xFFFFF8E1 };
        for (int i = 0; i < uvs.length; i++) {
            double[] xy = profile.islandToScreen(uvs[i][0], uvs[i][1]);
            drawDisc(frame, w, h, xy[0], xy[1], 13.0, cols[i]);
        }

        // Draw open bottom inventory drawer with 4 compact realistic sprites (~34x34px -> only 3% of column height!)
        int drawerTop = (int) profile.bottomDrawerY;
        drawRect(frame, w, h, 0, drawerTop, w, h, 0xFFECE6D8);
        int drawerY = (int) (drawerTop + (h - drawerTop) * 0.42);
        int[] spriteXs = new int[] { 105, 240, 395, 540 };
        int[] spriteCols = new int[] { 0xFF546E7A, 0xFFE91E63, 0xFF00ACC1, 0xFF8BC34A };
        for (int i = 0; i < spriteXs.length; i++) {
            drawDisc(frame, w, h, spriteXs[i], drawerY, 16.0, spriteCols[i]);
        }

        FroggyCore.VisionScanResult scan = FroggyCore.scanArgbFrame(frame, w, h, 2, profile, true, true);
        assertTrue(scan.islandItems.size() == 6,
                "Expected all 6 island items separated under yellow grid, got " + scan.islandItems.size());
        assertTrue(scan.drawerSlots.size() == 4,
                "Expected all 4 compact drawer sprites detected, got " + scan.drawerSlots.size());
        passed++;
        System.out.println("[PASS] testYellowGridDoesNotMergeIslandItems (6 grid-overlaid items + 4 compact drawer icons)");
    }

    private static void testDrawerOpenAndRegionDiff() {
        int w = 672, h = 1496;
        int ds = 2;
        int dsW = w / ds, dsH = h / ds;
        FroggyCore.IslandProfile profile = FroggyCore.buildDeviceProfile(w, h);

        int[] closedFrame = new int[w * h];
        Arrays.fill(closedFrame, 0xFF3E7FA5); // ocean/water everywhere outside island
        int[] closedDs = FroggyCore.downsampleArgb(closedFrame, w, h, ds);
        assertTrue(!FroggyCore.isInventoryDrawerOpenDownsampled(closedDs, dsW, dsH, ds, profile),
                "Expected drawer detected as CLOSED on open water frame");

        int[] openFrame = Arrays.copyOf(closedFrame, closedFrame.length);
        drawRect(openFrame, w, h, 0, (int) profile.bottomDrawerY, w, h, 0xFFF2ECE0);
        int[] openDs = FroggyCore.downsampleArgb(openFrame, w, h, ds);
        assertTrue(FroggyCore.isInventoryDrawerOpenDownsampled(openDs, dsW, dsH, ds, profile),
                "Expected drawer detected as OPEN when tray panel is present");

        double diff = FroggyCore.meanRegionDiffDownsampled(closedDs, openDs, dsW, dsH, 0.12, 0.74, 0.88, 0.92);
        assertTrue(diff > 80.0, "Expected large bottom region diff after drawer opens, got " + diff);
        passed++;
        System.out.println("[PASS] testDrawerOpenAndRegionDiff (closed=false, open=true, diff=" + String.format("%.1f", diff) + ")");
    }

    private static void testHighDensity140ItemsAllPatternsAndVision() {
        FroggyCore.IslandProfile profile = FroggyCore.buildDeviceProfile(1344, 2992);
        List<FroggyCore.PlacedItem> items = new ArrayList<>();
        String[] cats = new String[] { "day_flora", "nocturnal_flora", "statue", "structure", "tree", "recreation" };
        String[] cols = new String[] { "ivory", "gold", "violet", "cyan", "emerald", "crimson", "amber" };
        // Place 110 scattered non-overlapping items + 30 drawer items = 140 total items!
        List<double[]> placedPts = new ArrayList<>();
        double rStart = 0.032;
        for (int gi = -10; gi <= 10 && placedPts.size() < 110; gi++) {
            for (int gj = -10; gj <= 10 && placedPts.size() < 110; gj++) {
                double u = gi * 0.082;
                double v = gj * 0.082;
                if (profile.isValidSpot(u, v, rStart, 0.01)) {
                    placedPts.add(new double[] { u, v });
                }
            }
        }
        assertTrue(placedPts.size() >= 110, "Could not seed 110 starting spots");

        for (int i = 0; i < 140; i++) {
            double r = (i % 6 == 0) ? 0.075 : 0.060;
            FroggyCore.ItemSpec spec = new FroggyCore.ItemSpec(
                    "dense_" + i, "Dense Item " + i, cats[i % cats.length],
                    (i % 2 == 0) ? "day" : "night", r, (i % 3), cols[i % cols.length], true
            );
            boolean placed = i < 110;
            double su = placed ? placedPts.get(i)[0] : 0.0;
            double sv = placed ? placedPts.get(i)[1] : 0.0;
            items.add(new FroggyCore.PlacedItem("dense_uid_" + i, spec, placed, su, sv));
        }

        for (String pattern : FroggyCore.PATTERNS) {
            long t0 = System.nanoTime();
            FroggyCore.OptimizationPlan plan = FroggyCore.optimizeLayout(items, pattern, profile, 6, "island");
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(plan.seedsReverted == 0, pattern + " reverted seeds at N=140!");
            assertTrue(plan.finalTargetsIsland.size() == 140, pattern + " target count != 140");
            for (int i = 0; i < 140; i++) {
                double u = plan.finalTargetsIsland.get(i)[0];
                double v = plan.finalTargetsIsland.get(i)[1];
                double ri = plan.finalRadii.get(i);
                assertTrue(profile.isInsideIsland(u, v, ri, 0.002), pattern + " N=140 escaped island");
                assertTrue(profile.houseClearance(u, v, ri) >= -0.001, pattern + " N=140 clipped House");
                assertTrue(profile.stashClearance(u, v, ri) >= -0.001, pattern + " N=140 clipped Stash");
                for (int j = i + 1; j < 140; j++) {
                    double d = Math.hypot(u - plan.finalTargetsIsland.get(j)[0], v - plan.finalTargetsIsland.get(j)[1]);
                    double minD = ri + plan.finalRadii.get(j) - 0.0015;
                    assertTrue(d >= minD, pattern + " N=140 pairwise overlap d=" + d + " < " + minD);
                }
            }
            assertTrue(elapsedMs < 2500L, pattern + " N=140 too slow: " + elapsedMs + "ms");
        }

        // Test continuation wave slots on top of 140 placed items
        FroggyCore.OptimizationPlan basePlan = FroggyCore.optimizeLayout(items, "concentric", profile, 6, "island");
        List<double[]> wave = FroggyCore.planContinuationWaveSlots(
                basePlan.finalTargetsIsland, basePlan.finalRadii, 10, "concentric", profile, 6, "island");
        assertTrue(wave.size() == 10, "Expected 10 continuation wave slots");
        for (double[] slot : wave) {
            assertTrue(slot[1] <= profile.bottomDrawerY - 37.0, "Wave drop entered bottom drawer zone");
            assertTrue(profile.houseClearance(slot[2], slot[3], slot[4]) >= -0.002, "Wave clipped House");
            assertTrue(profile.stashClearance(slot[2], slot[3], slot[4]) >= -0.002, "Wave clipped Stash");
        }

        // Test full-screen portrait yellow-grid auto-calibration & 112-item vision detection!
        int w = 672, h = 1496;
        FroggyCore.IslandProfile baseProf = FroggyCore.buildDeviceProfile(w, h);
        // True zoomed portrait island spans x=20..652, y=210..1070 (sx=224, sy=305 -> 2.71x taller than default sy=112.5!)
        FroggyCore.IslandProfile wideProf = baseProf.withBounds(w * 0.5, 640.0, 224.0, 305.0);
        int[] frame = new int[w * h];
        Arrays.fill(frame, 0xFF3E7FA5);
        for (int y = 0; y < (int) baseProf.bottomDrawerY; y++) {
            for (int x = 0; x < w; x++) {
                double[] uv = wideProf.screenToIsland(x, y);
                if (wideProf.superellipseNorm(uv[0], uv[1]) <= wideProf.islandRadius) {
                    frame[y * w + x] = 0xFF5FA658;
                }
            }
        }
        // Paint yellow placement grid clipped to the wide portrait island
        for (double u = -0.84; u <= 0.85; u += 0.14) {
            double[] a = wideProf.islandToScreen(u, -0.84);
            double[] b = wideProf.islandToScreen(u, 0.84);
            drawIslandClippedLine(frame, w, h, wideProf, a[0], a[1], b[0], b[1], 2, 0xFFF4D03F);
            double[] c = wideProf.islandToScreen(-0.84, u);
            double[] d = wideProf.islandToScreen(0.84, u);
            drawIslandClippedLine(frame, w, h, wideProf, c[0], c[1], d[0], d[1], 2, 0xFFF4D03F);
        }
        double[] hSc = wideProf.islandToScreen(-0.18, -0.18);
        drawDisc(frame, w, h, hSc[0], hSc[1], 24.0, 0xFFE53935);

        // Paint 112 distinct colored ornamentals across the wide full-screen island
        int[] palette = new int[] { 0xFF37474F, 0xFFFFD54F, 0xFFF48FB1, 0xFF29B6F6, 0xFF8E24AA, 0xFFFFF8E1, 0xFFFF7043 };
        int painted = 0;
        for (int gi = -7; gi <= 7 && painted < 112; gi++) {
            for (int gj = -7; gj <= 7 && painted < 112; gj++) {
                double u = gi * 0.115;
                double v = gj * 0.115;
                if (!wideProf.isValidSpot(u, v, 0.045, 0.015)) continue;
                double[] xy = wideProf.islandToScreen(u, v);
                if (xy[1] < baseProf.topHeaderY + 12 || xy[1] > baseProf.bottomDrawerY - 22) continue;
                drawDisc(frame, w, h, xy[0], xy[1], 9.0, palette[(gi * 7 + gj + 100) % palette.length]);
                painted++;
            }
        }
        drawRect(frame, w, h, 0, (int) baseProf.bottomDrawerY, w, h, 0xFFECE6D8);

        FroggyCore.VisionScanResult denseScan = FroggyCore.scanArgbFrame(frame, w, h, 2, baseProf, true, false);
        assertTrue(denseScan.calibratedProfile.sy > baseProf.sy * 2.0,
                "Expected full-screen portrait sy auto-calibration (>2x base), got " + denseScan.calibratedProfile.sy);
        assertTrue(denseScan.islandItems.size() >= Math.min(100, painted - 8),
                "Expected >= 100 detected items on loaded island (painted=" + painted + "), got " + denseScan.islandItems.size());
        passed++;
        System.out.println("[PASS] testHighDensity140ItemsAllPatternsAndVision (140 items x 7 patterns + "
                + denseScan.islandItems.size() + "/" + painted + " full-screen vision items detected!)");
    }

    private static void testLoadedIslandClosedDrawerBaseGrabAndEmptyTurf() {
        int w = 672, h = 1496;
        int ds = 2;
        int dsW = w / ds, dsH = h / ds;
        FroggyCore.IslandProfile base = FroggyCore.buildDeviceProfile(w, h);
        // Full-screen loaded island extending down into y = 0.88 * H with NO drawer open!
        FroggyCore.IslandProfile tallClosedIsland = base.withBounds(w * 0.5, 760.0, 224.0, 395.0);

        int[] closedLoadedFrame = new int[w * h];
        Arrays.fill(closedLoadedFrame, 0xFF3E7FA5); // Ocean background
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double[] uv = tallClosedIsland.screenToIsland(x, y);
                if (tallClosedIsland.superellipseNorm(uv[0], uv[1]) <= tallClosedIsland.islandRadius) {
                    closedLoadedFrame[y * w + x] = 0xFF5FA658; // Green turf
                }
            }
        }
        int[] pal = new int[] { 0xFFFFD54F, 0xFFF48FB1, 0xFF29B6F6, 0xFF8E24AA, 0xFFFFF8E1 };
        int itemsPainted = 0;
        for (int gi = -6; gi <= 6 && itemsPainted < 80; gi++) {
            for (int gj = -6; gj <= 6 && itemsPainted < 80; gj++) {
                double u = gi * 0.13, v = gj * 0.13;
                if (!tallClosedIsland.isValidSpot(u, v, 0.04, 0.01)) continue;
                double[] xy = tallClosedIsland.islandToScreen(u, v);
                if (xy[1] < h * 0.16 || xy[1] > h * 0.88) continue;
                drawDisc(closedLoadedFrame, w, h, xy[0], xy[1], 10.0, pal[(gi * 5 + gj + 99) % pal.length]);
                itemsPainted++;
            }
        }
        // Draw bottom-left edit/inventory box button sitting over bottom-left ocean corner
        double btnX = w * 0.105, btnY = h * 0.895;
        drawDisc(closedLoadedFrame, w, h, btnX, btnY, 22.0, 0xFFF5EFE6);

        int[] closedDs = FroggyCore.downsampleArgb(closedLoadedFrame, w, h, ds);
        assertTrue(!FroggyCore.isInventoryDrawerOpenDownsampled(closedDs, dsW, dsH, ds, base),
                "Loaded green island extending to y=0.88*H with drawer CLOSED must NOT false-positive as open drawer!");

        double[] btnHit = FroggyCore.findBottomLeftEditButtonDownsampled(closedDs, dsW, dsH, ds, base);
        assertTrue(btnHit != null, "Expected visual bottom-left edit button detection");
        assertTrue(Math.hypot(btnHit[0] - btnX, btnHit[1] - btnY) < 10.0,
                "Bottom-left edit button centroid drifted: (" + btnHit[0] + "," + btnHit[1] + ")");

        // Now paint full-width open inventory drawer + fake bottom-edge nav pill at y=0.94*H -> must return TRUE and ignore nav pill
        int[] openDrawerFrame = Arrays.copyOf(closedLoadedFrame, closedLoadedFrame.length);
        drawRect(openDrawerFrame, w, h, 0, (int) base.bottomDrawerY, w, h, 0xFFF2ECE0);
        drawDisc(openDrawerFrame, w, h, w * 0.5, h * 0.94, 24.0, 0xFF37474F);
        int[] openDs = FroggyCore.downsampleArgb(openDrawerFrame, w, h, ds);
        assertTrue(FroggyCore.isInventoryDrawerOpenDownsampled(openDs, dsW, dsH, ds, base),
                "Expected full-width open drawer to be detected as OPEN");
        assertTrue(FroggyCore.detectDrawerSlotsDownsampled(openDs, dsW, dsH, ds, base, 5).isEmpty(),
                "Bottom navigation zone icon at y=0.94*H must never be detected as a draggable drawer slot!");

        // Now paint floating rounded Dark-Mode inventory drawer (inset from edges, luma ~41 << 115) -> must return TRUE!
        int[] darkDrawerFrame = Arrays.copyOf(closedLoadedFrame, closedLoadedFrame.length);
        drawRect(darkDrawerFrame, w, h, (int) (w * 0.12), (int) base.bottomDrawerY, (int) (w * 0.88), h - 40, 0xFF252A34);
        int[] darkDs = FroggyCore.downsampleArgb(darkDrawerFrame, w, h, ds);
        assertTrue(FroggyCore.isInventoryDrawerOpenDownsampled(darkDs, dsW, dsH, ds, base),
                "Expected floating rounded Dark-Mode drawer to be detected as OPEN");

        // Test gridless full-screen green island silhouette auto-calibration (zero yellow grid lines!)
        int[] silFrame = new int[w * h];
        Arrays.fill(silFrame, 0xFF3E7FA5);
        FroggyCore.IslandProfile wideSil = base.withBounds(w * 0.5, 640.0, 224.0, 305.0);
        for (int y = 0; y < (int) base.bottomDrawerY; y++) {
            for (int x = 0; x < w; x++) {
                double[] uv = wideSil.screenToIsland(x, y);
                if (wideSil.superellipseNorm(uv[0], uv[1]) <= wideSil.islandRadius) {
                    silFrame[y * w + x] = 0xFF5FA658;
                }
            }
        }
        int[] silDs = FroggyCore.downsampleArgb(silFrame, w, h, ds);
        FroggyCore.IslandProfile calSil = FroggyCore.autoCalibrateIslandBoundsDownsampled(silDs, dsW, dsH, ds, base);
        assertTrue(calSil.sy > base.sy * 2.0,
                "Expected gridless island landmass silhouette calibration (>2x base sy), got " + calSil.sy);

        // Test tall 2.5D sprite base-foot grab + visibly-empty turf target snapping
        int[] tallFrame = new int[w * h];
        Arrays.fill(tallFrame, 0xFF3E7FA5);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double[] uv = base.screenToIsland(x, y);
                if (base.superellipseNorm(uv[0], uv[1]) <= base.islandRadius) {
                    tallFrame[y * w + x] = 0xFF5FA658;
                }
            }
        }
        // Tall 24x84px purple tree/statue clear of House & Stash standing on base around (435, 749) -> canopy rises to y=665!
        int treeX = 435, treeTopY = 665, treeBotY = 749;
        drawRect(tallFrame, w, h, treeX - 12, treeTopY, treeX + 12, treeBotY, 0xFF8E24AA);
        int[] tallDs = FroggyCore.downsampleArgb(tallFrame, w, h, ds);
        List<FroggyCore.DetectedIslandItem> tallBlobs =
                FroggyCore.detectPlacedIslandBlobsDownsampled(tallDs, dsW, dsH, ds, base, 50);
        assertTrue(tallBlobs.size() == 1, "Expected tall 24x84 sprite kept as 1 whole item, got " + tallBlobs.size());
        FroggyCore.DetectedIslandItem tall = tallBlobs.get(0);
        assertTrue(tall.grabY > tall.screenY + 8.0,
                "Expected tall sprite grabY (" + tall.grabY + ") below mid-canopy screenY (" + tall.screenY + ")");

        // Test visibly-empty turf snapper: aiming directly on the occupied purple sprite must snap onto nearby empty turf!
        int[] turfRgb = FroggyCore.estimateIslandTurfRgbDownsampled(tallDs, dsW, dsH, ds, base);
        assertTrue(turfRgb != null, "Expected valid modal turf RGB estimate");
        double[] snapped = FroggyCore.findNearestEmptyTurfSpotDownsampled(
                tallDs, dsW, dsH, ds, base, turfRgb,
                treeX, (treeTopY + treeBotY) * 0.5, java.util.Collections.emptyList(), 30.0,
                60.0, w - 60.0, base.topHeaderY + 20.0, base.bottomDrawerY - 30.0);
        double snapDist = Math.hypot(snapped[0] - treeX, snapped[1] - (treeTopY + treeBotY) * 0.5);
        assertTrue(snapDist >= 20.0, "Expected empty-turf snapper to move drop off occupied sprite, dist=" + snapDist);
        int snappedC = tallFrame[(int) Math.round(snapped[1]) * w + (int) Math.round(snapped[0])];
        assertTrue(snappedC == 0xFF5FA658,
                "Expected snapped drop pixel to land on empty green turf, got 0x" + Integer.toHexString(snappedC));

        passed++;
        System.out.println("[PASS] testLoadedIslandClosedDrawerBaseGrabAndEmptyTurf (closed-island=false, edit-btn hit, tall grabY="
                + String.format("%.0f>%.0f", tall.grabY, tall.screenY) + ", empty-turf snap=" + String.format("%.0fpx", snapDist) + ")");
    }

    private static void testSaturated220AllPlacedItemsNeverThrows() {
        int fullW = 1344, fullH = 2992, ds = 2;
        int dsW = fullW / ds, dsH = fullH / ds;
        FroggyCore.IslandProfile baseQhd = FroggyCore.buildDeviceProfile(fullW, fullH);
        FroggyCore.IslandProfile qhdProf = baseQhd.withBounds(672.0, 1280.0, 448.0, 610.0);

        // 1. Verify 64x64px QHD+ island item blob gets resolution-normalized estRad <= 0.072 (not 0.105!)
        int[] dsFrame = new int[dsW * dsH];
        Arrays.fill(dsFrame, 0xFF3E7FA5);
        for (int dy = 0; dy < dsH; dy++) {
            double sy = dy * ds;
            if (sy >= qhdProf.bottomDrawerY) continue;
            int row = dy * dsW;
            for (int dx = 0; dx < dsW; dx++) {
                double[] uv = qhdProf.screenToIsland(dx * ds, sy);
                if (qhdProf.superellipseNorm(uv[0], uv[1]) <= qhdProf.islandRadius) {
                    dsFrame[row + dx] = 0xFF5FA658;
                }
            }
        }
        double[] itemSc = qhdProf.islandToScreen(0.30, 0.25);
        drawDisc(dsFrame, dsW, dsH, itemSc[0] / ds, itemSc[1] / ds, 16.0, 0xFFFFD54F);
        List<FroggyCore.DetectedIslandItem> qhdBlobs =
                FroggyCore.detectPlacedIslandBlobsDownsampled(dsFrame, dsW, dsH, ds, qhdProf, 250);
        assertTrue(qhdBlobs.size() == 1, "Expected 1 QHD+ blob, got " + qhdBlobs.size());
        assertTrue(qhdBlobs.get(0).footprintRadius <= 0.072,
                "Expected resolution-normalized QHD+ estRad <= 0.072, got " + qhdBlobs.get(0).footprintRadius);

        // 2. Construct 220 simultaneously placed items with extreme pre-fix r=0.105 clumped tightly with overlaps
        List<FroggyCore.PlacedItem> items = new ArrayList<>(220);
        String[] cats = new String[] { "day_flora", "nocturnal_flora", "statue", "structure", "tree", "recreation" };
        String[] cols = new String[] { "ivory", "gold", "violet", "cyan", "emerald", "crimson", "amber" };
        for (int i = 0; i < 220; i++) {
            int row = i / 15;
            int col = i % 15;
            double u = -0.45 + (col / 14.0) * 0.90;
            double v = -0.45 + (row / 14.0) * 0.90;
            if (!qhdProf.isValidSpot(u, v, 0.02, 0.005)) {
                double[] cl = qhdProf.clampToIsland(0.28 + (i % 7) * 0.03, 0.25 + ((i / 7) % 7) * 0.03, 0.02, 0.005);
                u = cl[0];
                v = cl[1];
            }
            FroggyCore.ItemSpec spec = new FroggyCore.ItemSpec(
                    "sat_" + i, "Saturated Item " + i, cats[i % cats.length],
                    (i % 2 == 0) ? "day" : "night", 0.105, (i % 3), cols[i % cols.length], true
            );
            items.add(new FroggyCore.PlacedItem("sat_uid_" + i, spec, true, u, v));
        }

        for (String pattern : FroggyCore.PATTERNS) {
            long t0 = System.nanoTime();
            FroggyCore.OptimizationPlan plan = FroggyCore.optimizeLayout(items, pattern, qhdProf, 6, "island");
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(plan.seedsReverted == 0, pattern + " reverted seeds at N=220!");
            assertTrue(plan.finalTargetsIsland.size() == 220, pattern + " target count != 220");
            for (int i = 0; i < 220; i++) {
                double u = plan.finalTargetsIsland.get(i)[0];
                double v = plan.finalTargetsIsland.get(i)[1];
                double ri = plan.finalRadii.get(i);
                assertTrue(qhdProf.isInsideIsland(u, v, ri, 0.002), pattern + " N=220 escaped island");
                assertTrue(qhdProf.houseClearance(u, v, ri) >= -0.001, pattern + " N=220 clipped House");
                assertTrue(qhdProf.stashClearance(u, v, ri) >= -0.001, pattern + " N=220 clipped Stash");
                for (int j = i + 1; j < 220; j++) {
                    double d = Math.hypot(u - plan.finalTargetsIsland.get(j)[0], v - plan.finalTargetsIsland.get(j)[1]);
                    double minD = ri + plan.finalRadii.get(j) - 0.0015;
                    assertTrue(d >= minD, pattern + " N=220 pairwise overlap d=" + d + " < " + minD);
                }
            }
            assertTrue(elapsedMs < 2500L, pattern + " N=220 too slow: " + elapsedMs + "ms");
        }

        passed++;
        System.out.println("[PASS] testSaturated220AllPlacedItemsNeverThrows (QHD+ estRad="
                + String.format("%.4f", qhdBlobs.get(0).footprintRadius) + ", 220 all-placed r=0.105 clumped items x 7 patterns = 0 throws, 0 overlaps!)");
    }

    private static void testClosedGradientIslandWithYellowItemsAndToggleVerification() {
        int w = 672, h = 1496, ds = 2;
        int dsW = w / ds, dsH = h / ds;
        FroggyCore.IslandProfile base = FroggyCore.buildDeviceProfile(w, h);
        FroggyCore.IslandProfile wide = base.withBounds(w * 0.5, 710.0, 224.0, 355.0);

        // 1. Build realistic CLOSED island with strong vertical sky-to-deep-ocean gradient + 60 yellow items
        int[] closedFrame = new int[w * h];
        for (int y = 0; y < h; y++) {
            double t = (double) y / (h - 1);
            int or = (int) Math.round(126.0 * (1.0 - t) + 40.0 * t); // 0x7E -> 0x28
            int og = (int) Math.round(196.0 * (1.0 - t) + 88.0 * t); // 0xC4 -> 0x58
            int ob = (int) Math.round(235.0 * (1.0 - t) + 128.0 * t); // 0xEB -> 0x80
            int skyOcean = (0xFF << 24) | (or << 16) | (og << 8) | ob;
            int row = y * w;
            for (int x = 0; x < w; x++) {
                double[] uv = wide.screenToIsland(x, y);
                if (wide.superellipseNorm(uv[0], uv[1]) <= wide.islandRadius) {
                    closedFrame[row + x] = 0xFF5FA658;
                } else {
                    closedFrame[row + x] = skyOcean;
                }
            }
        }
        // Paint Mushroom House at (-0.18, -0.18) + 60 bright yellow/gold sunflowers & lanterns spanning >60% W x 40% H
        double[] hSc = wide.islandToScreen(-0.18, -0.18);
        drawDisc(closedFrame, w, h, hSc[0], hSc[1], 24.0, 0xFFE53935);
        int paintedYellow = 0;
        for (int gi = -5; gi <= 5 && paintedYellow < 60; gi++) {
            for (int gj = -5; gj <= 5 && paintedYellow < 60; gj++) {
                double u = gi * 0.145, v = gj * 0.145;
                if (!wide.isValidSpot(u, v, 0.04, 0.01)) continue;
                double[] xy = wide.islandToScreen(u, v);
                if (xy[1] < h * 0.18 || xy[1] > h * 0.84) continue;
                drawDisc(closedFrame, w, h, xy[0], xy[1], 11.0, (paintedYellow % 2 == 0) ? 0xFFF4D03F : 0xFFFFD54F);
                paintedYellow++;
            }
        }
        int[] closedDs = FroggyCore.downsampleArgb(closedFrame, w, h, ds);

        assertTrue(!FroggyCore.isInventoryDrawerOpenDownsampled(closedDs, dsW, dsH, ds, base),
                "Closed island with vertical sky-to-ocean gradient must NOT false-positive as open drawer!");
        assertTrue(!FroggyCore.hasYellowPlacementGridDownsampled(closedDs, dsW, dsH, ds, base),
                "Closed island with 60 solid yellow sunflowers/lanterns must NOT false-positive as yellow grid!");

        // 2. Water-ripple / sway noise frame (+/-18 RGB on 8% of pixels) must NOT confirm drawer opened
        int[] rippleDs = Arrays.copyOf(closedDs, closedDs.length);
        for (int i = 0; i < rippleDs.length; i += 13) {
            int c = rippleDs[i];
            int r = Math.min(255, ((c >> 16) & 0xFF) + 18);
            int g = Math.max(0, ((c >> 8) & 0xFF) - 18);
            int b = Math.min(255, (c & 0xFF) + 15);
            rippleDs[i] = (0xFF << 24) | (r << 16) | (g << 8) | b;
        }
        FroggyCore.DrawerToggleCheck rippleChk = FroggyCore.verifyDrawerOpenedTransitionDownsampled(
                closedDs, rippleDs, dsW, dsH, ds, base);
        assertTrue(!rippleChk.opened,
                "Water-ripple animation noise must NOT confirm drawer opened! chg=" + rippleChk.drawerChangedFrac);

        // 3. Paint open inventory drawer + thin 2px isometric yellow placement grid -> MUST confirm open & detect grid!
        int[] openFrame = Arrays.copyOf(closedFrame, closedFrame.length);
        for (double u = -0.82; u <= 0.84; u += 0.14) {
            double[] a = wide.islandToScreen(u, -0.82);
            double[] b = wide.islandToScreen(u, 0.82);
            drawIslandClippedLine(openFrame, w, h, wide, a[0], a[1], b[0], b[1], 2, 0xFFF4D03F);
            double[] c = wide.islandToScreen(-0.82, u);
            double[] d = wide.islandToScreen(0.82, u);
            drawIslandClippedLine(openFrame, w, h, wide, c[0], c[1], d[0], d[1], 2, 0xFFF4D03F);
        }
        drawRect(openFrame, w, h, (int) (w * 0.08), (int) base.bottomDrawerY, (int) (w * 0.92), h - 20, 0xFFF2ECE0);
        int[] openDs = FroggyCore.downsampleArgb(openFrame, w, h, ds);

        FroggyCore.DrawerToggleCheck openChk = FroggyCore.verifyDrawerOpenedTransitionDownsampled(
                closedDs, openDs, dsW, dsH, ds, base);
        assertTrue(openChk.opened, "Expected open drawer + yellow grid transition to confirm opened=true");
        assertTrue(Math.abs(openChk.detectedDrawerTopY - base.bottomDrawerY) <= 10.0,
                "Expected detectedDrawerTopY near " + base.bottomDrawerY + ", got " + openChk.detectedDrawerTopY);
        assertTrue(FroggyCore.hasYellowPlacementGridDownsampled(openDs, dsW, dsH, ds, base),
                "Expected thin 2px yellow placement grid lines to be detected as TRUE");

        // 4. Verify 2D landmark camera-shift tracker recovers a (+84, -56)px pan within +/-4px
        int shiftFullX = 84, shiftFullY = -56;
        int shiftDsX = shiftFullX / ds, shiftDsY = shiftFullY / ds;
        int[] shiftedDs = new int[dsW * dsH];
        Arrays.fill(shiftedDs, 0xFF3E7FA5);
        for (int dy = 0; dy < dsH; dy++) {
            int srcY = dy - shiftDsY;
            if (srcY < 0 || srcY >= dsH) continue;
            for (int dx = 0; dx < dsW; dx++) {
                int srcX = dx - shiftDsX;
                if (srcX < 0 || srcX >= dsW) continue;
                shiftedDs[dy * dsW + dx] = openDs[srcY * dsW + srcX];
            }
        }
        double[] estShift = FroggyCore.estimateCameraShiftDownsampled(
                openDs, shiftedDs, dsW, dsH, ds, hSc[0], hSc[1], 160);
        assertTrue(Math.abs(estShift[0] - shiftFullX) <= 4.0 && Math.abs(estShift[1] - shiftFullY) <= 4.0,
                "Expected camera shift (" + shiftFullX + "," + shiftFullY + "), got (" + estShift[0] + "," + estShift[1] + ")");

        passed++;
        System.out.println("[PASS] testClosedGradientIslandWithYellowItemsAndToggleVerification (closed=false on gradient+60 yellow items, ripple=false, open=true topY="
                + String.format("%.0f", openChk.detectedDrawerTopY) + ", camShift=(" + String.format("%.0f,%.0f", estShift[0], estShift[1]) + "))");
    }

    private static void testCurrencySparklesSpawnedTokensAnd12SlotInventorySweep() {
        int w = 672, h = 1496, ds = 2;
        int dsW = w / ds, dsH = h / ds;
        FroggyCore.IslandProfile prof = FroggyCore.buildDeviceProfile(w, h).withBounds(w * 0.5, 660.0, 224.0, 310.0);

        // 1. Build two consecutive Normal-Mode frames (frameA, frameB) with:
        //    - Static flowers (muted crimson/violet/gold with 0 temporal change -> must NOT be tapped!)
        //    - A token overlapping Stash (must be ignored to never open Stash's merchant popup!)
        //    - 2 twinkling magic ground sparkles (flashing bright gold/white between frameA & frameB)
        //    - All 4 bobbing weather currency tokens: sun, moon, waterdrop, snowflake
        int[] frameA = new int[w * h];
        Arrays.fill(frameA, 0xFF3E7FA5);
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                double[] uv = prof.screenToIsland(x, y);
                if (prof.superellipseNorm(uv[0], uv[1]) <= prof.islandRadius) {
                    frameA[row + x] = 0xFF5FA658;
                }
            }
        }
        // Static placed decorations (identical in A and B, below ultra-bright 235 glow threshold)
        double[] static1 = prof.islandToScreen(-0.52, 0.28);
        double[] static2 = prof.islandToScreen(-0.48, -0.35);
        drawDisc(frameA, w, h, static1[0], static1[1], 14.0, 0xFFD2A832); // muted static yellow flower
        drawDisc(frameA, w, h, static2[0], static2[1], 14.0, 0xFF8E24AA); // static purple bush

        int[] frameB = Arrays.copyOf(frameA, frameA.length);

        // Token right on Stash (0.62, -0.32) -> MUST be excluded!
        double[] stashPt = prof.islandToScreen(prof.stash.u, prof.stash.v);
        drawDisc(frameA, w, h, stashPt[0], stashPt[1], 12.0, 0xFFFFD822);
        drawDisc(frameB, w, h, stashPt[0], stashPt[1] - 4.0, 12.0, 0xFFFFE533);

        // 2 twinkling magic ground sparkles (starburst / pulsing brightness between A and B)
        double[] sp1 = prof.islandToScreen(0.18, 0.44);
        double[] sp2 = prof.islandToScreen(-0.22, 0.50);
        drawDisc(frameA, w, h, sp1[0], sp1[1], 8.0, 0xFF7CB670);
        drawLine(frameB, w, h, sp1[0] - 10, sp1[1], sp1[0] + 10, sp1[1], 4, 0xFFFFF4A0);
        drawLine(frameB, w, h, sp1[0], sp1[1] - 10, sp1[0], sp1[1] + 10, 4, 0xFFFFF4A0);
        drawLine(frameA, w, h, sp2[0] - 9, sp2[1], sp2[0] + 9, sp2[1], 4, 0xFFFFF090);
        drawLine(frameA, w, h, sp2[0], sp2[1] - 9, sp2[0], sp2[1] + 9, 4, 0xFFFFF090);
        drawDisc(frameB, w, h, sp2[0], sp2[1], 8.0, 0xFF6FAF66);

        // All 4 weather currency icons bobbing slightly between A and B:
        double[] sunPt = prof.islandToScreen(0.42, 0.14);
        double[] moonPt = prof.islandToScreen(-0.34, 0.18);
        double[] dropPt = prof.islandToScreen(0.24, -0.42);
        double[] snowPt = prof.islandToScreen(-0.08, 0.24);
        drawDisc(frameA, w, h, sunPt[0], sunPt[1], 12.0, 0xFFFFC81E);
        drawDisc(frameB, w, h, sunPt[0], sunPt[1] - 3.0, 12.0, 0xFFFFD028);
        drawDisc(frameA, w, h, moonPt[0], moonPt[1], 12.0, 0xFFEEE8A2);
        drawDisc(frameB, w, h, moonPt[0], moonPt[1] - 3.0, 12.0, 0xFFF4EEAA);
        drawDisc(frameA, w, h, dropPt[0], dropPt[1], 12.0, 0xFF28A4FF);
        drawDisc(frameB, w, h, dropPt[0], dropPt[1] - 3.0, 12.0, 0xFF34B0FF);
        drawDisc(frameA, w, h, snowPt[0], snowPt[1], 12.0, 0xFFE6F6FF);
        drawDisc(frameB, w, h, snowPt[0], snowPt[1] - 3.0, 12.0, 0xFFF0FAFF);

        int[] dsA = FroggyCore.downsampleArgb(frameA, w, h, ds);
        int[] dsB = FroggyCore.downsampleArgb(frameB, w, h, ds);
        List<FroggyCore.DetectedHarvestTarget> targets =
                FroggyCore.detectCurrencyAndSparklesDownsampled(dsA, dsB, dsW, dsH, ds, prof, 18);

        java.util.Set<String> foundKinds = new java.util.HashSet<>();
        for (FroggyCore.DetectedHarvestTarget t : targets) {
            foundKinds.add(t.kind);
            assertTrue(Math.hypot(t.screenX - static1[0], t.screenY - static1[1]) > 24.0,
                    "Static yellow flower must NOT be harvested!");
            assertTrue(Math.hypot(t.screenX - static2[0], t.screenY - static2[1]) > 24.0,
                    "Static purple bush must NOT be harvested!");
            assertTrue(Math.hypot(t.screenX - stashPt[0], t.screenY - stashPt[1]) > 24.0,
                    "Token overlapping Stash must be ignored to avoid merchant dialog!");
        }
        assertTrue(foundKinds.contains("sparkle"), "Expected magic sparkle detection, got " + foundKinds);
        assertTrue(foundKinds.contains("sun"), "Expected Sun currency token, got " + foundKinds);
        assertTrue(foundKinds.contains("moon"), "Expected Moon currency token, got " + foundKinds);
        assertTrue(foundKinds.contains("waterdrop"), "Expected Waterdrop currency token, got " + foundKinds);
        assertTrue(foundKinds.contains("snowflake"), "Expected Snowflake currency token, got " + foundKinds);

        // 2. Simulate tapping the 2 sparkles: sparkles vanish to green turf and spawn a Waterdrop + Snowflake nearby!
        int[] postFrame = Arrays.copyOf(frameB, frameB.length);
        drawDisc(postFrame, w, h, sp1[0], sp1[1], 13.0, 0xFF5FA658); // sparkle 1 vanished to turf
        drawDisc(postFrame, w, h, sp2[0], sp2[1], 13.0, 0xFF5FA658); // sparkle 2 vanished to turf
        drawDisc(postFrame, w, h, sp1[0] + 28, sp1[1] - 12, 11.0, 0xFF28A4FF); // spawned waterdrop
        drawDisc(postFrame, w, h, sp2[0] - 26, sp2[1] - 14, 11.0, 0xFFE6F6FF); // spawned snowflake
        int[] dsPost = FroggyCore.downsampleArgb(postFrame, w, h, ds);
        List<FroggyCore.DetectedHarvestTarget> spawned =
                FroggyCore.detectSpawnedCurrencyDownsampled(dsB, dsPost, dsW, dsH, ds, prof, 18);
        assertTrue(spawned.size() == 2, "Expected exactly 2 newly spawned currency tokens, got " + spawned.size());
        java.util.Set<String> spawnedKinds = new java.util.HashSet<>();
        for (FroggyCore.DetectedHarvestTarget sp : spawned) spawnedKinds.add(sp.kind);
        assertTrue(spawnedKinds.contains("waterdrop") && spawnedKinds.contains("snowflake"),
                "Expected spawned waterdrop & snowflake, got " + spawnedKinds);

        // 3. Verify 12-slot (6x2 two-row) inventory drawer detection & color-grouped stacking order!
        int[] bagFrame = Arrays.copyOf(frameA, frameA.length);
        int drawerTop = (int) prof.bottomDrawerY;
        int drawerH = h - drawerTop;
        drawRect(bagFrame, w, h, 0, drawerTop, w, h, 0xFFF2ECE0);
        int[] slotCols = new int[] {
                0xFFE91E63, 0xFF29B6F6, 0xFFFFB300, 0xFF8E24AA, 0xFF43A047, 0xFF546E7A,
                0xFFFF7043, 0xFF00ACC1, 0xFFD81B60, 0xFF7CB342, 0xFF3949AB, 0xFF6D4C41
        };
        double trayX1 = w * 0.10, trayX2 = w * 0.90;
        double colStep = (trayX2 - trayX1) / 6.0;
        double row1Y = drawerTop + drawerH * 0.22;
        double row2Y = drawerTop + drawerH * 0.48;
        for (int r = 0; r < 2; r++) {
            double ry = (r == 0) ? row1Y : row2Y;
            for (int c = 0; c < 6; c++) {
                double rx = trayX1 + (c + 0.5) * colStep;
                drawDisc(bagFrame, w, h, rx, ry, 16.0, slotCols[r * 6 + c]);
            }
        }
        int[] bagDs = FroggyCore.downsampleArgb(bagFrame, w, h, ds);
        List<FroggyCore.DetectedDrawerSlot> bagSlots =
                FroggyCore.detectDrawerSlotsDownsampled(bagDs, dsW, dsH, ds, prof, 12);
        assertTrue(bagSlots.size() == 12, "Expected all 12 slots in 6x2 inventory grid, got " + bagSlots.size());

        List<FroggyCore.DetectedIslandItem> sampleGround = Arrays.asList(
                new FroggyCore.DetectedIslandItem(100, 100, 0.1, 0.1, "crimson", 0.05, 100),
                new FroggyCore.DetectedIslandItem(200, 200, 0.2, 0.2, "gold", 0.05, 100),
                new FroggyCore.DetectedIslandItem(300, 300, 0.3, 0.3, "gold", 0.05, 100),
                new FroggyCore.DetectedIslandItem(400, 400, 0.4, 0.4, "gold", 0.05, 100)
        );
        List<FroggyCore.DetectedIslandItem> stackedOrder = FroggyCore.orderItemsForInventoryStacking(sampleGround);
        assertTrue("gold".equals(stackedOrder.get(0).colorFamily)
                        && "gold".equals(stackedOrder.get(1).colorFamily)
                        && "gold".equals(stackedOrder.get(2).colorFamily),
                "Expected most-frequent color family grouped consecutively first for inventory stacking!");

        passed++;
        System.out.println("[PASS] testCurrencySparklesSpawnedTokensAnd12SlotInventorySweep (sparkles+4 tokens="
                + targets.size() + ", spawned=" + spawned.size() + ", 12/12 6x2 bag slots detected!)");
    }

    private static void testRoutePatternCachingAndTelemetry() {
        FroggyCore.clearCaches();
        FroggyCore.IslandProfile prof = FroggyCore.buildDeviceProfile(1344, 2992);

        // 1. Route cache hit & immutability guard
        double[] st = new double[] { 0.28, -0.58 };
        double[] en = new double[] { 0.80, -0.02 };
        FroggyCore.StashRoute r1 = FroggyCore.routeAroundStash(st, en, 0.065, prof);
        assertTrue(r1.detoured, "Expected first routeAroundStash to detour");
        assertTrue(FroggyCore.getRouteCacheMisses() == 1, "Expected 1 route cache miss");
        assertTrue(FroggyCore.getRouteCacheHits() == 0, "Expected 0 route cache hits");
        // Mutate returned waypoint to verify cache stores defensive copies
        double origMidU = r1.waypointsIsland.get(1)[0];
        r1.waypointsIsland.get(1)[0] = 999.0;

        FroggyCore.StashRoute r2 = FroggyCore.routeAroundStash(st, en, 0.065, prof);
        assertTrue(FroggyCore.getRouteCacheHits() == 1, "Expected route cache hit on repeat route");
        assertTrue(Math.abs(r2.waypointsIsland.get(1)[0] - origMidU) < 1e-9,
                "Route cache was poisoned by caller mutation!");

        // 2. Pattern cache hit + telemetry fields on OptimizationPlan
        List<FroggyCore.PlacedItem> items = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            FroggyCore.ItemSpec spec = new FroggyCore.ItemSpec(
                    "cache_" + i, "Cache Item " + i, (i % 2 == 0) ? "day_flora" : "statue",
                    "day", 0.060, i % 3, (i % 2 == 0) ? "gold" : "cyan", true
            );
            items.add(new FroggyCore.PlacedItem("cuid_" + i, spec, false, 0.0, 0.0));
        }
        FroggyCore.OptimizationPlan p1 = FroggyCore.optimizeLayout(items, "concentric", prof, 6, "island");
        FroggyCore.OptimizationPlan p2 = FroggyCore.optimizeLayout(items, "concentric", prof, 6, "island");
        assertTrue(p1.patternCacheHits == 0 && p2.patternCacheHits == 1,
                "Expected pattern cache hit on repeated optimizeLayout");
        assertTrue(p1.solveTimeMs >= 0.0 && p2.solveTimeMs >= 0.0, "Expected non-negative solveTimeMs telemetry");
        assertTrue(p1.minPairwiseClearance >= 0.005, "Expected positive pairwise clearance: " + p1.minPairwiseClearance);
        assertTrue(p1.minStashClearance >= 0.005, "Expected positive stash clearance: " + p1.minStashClearance);
        assertTrue(p1.densityScale > 0.0 && p1.densityScale <= 1.0, "Invalid densityScale telemetry");

        // 3. Changing islandExponent must separate both route and pattern cache keys + diagonal boundary check
        FroggyCore.IslandProfile profExp2 = new FroggyCore.IslandProfile(
                prof.name, prof.width, prof.height,
                prof.cx, prof.cy, prof.sx, prof.sy,
                prof.topHeaderY, prof.bottomDrawerY,
                new FroggyCore.CircleObstacle(prof.house.u, prof.house.v, prof.house.r, prof.house.buffer),
                new FroggyCore.CircleObstacle(prof.stash.u, prof.stash.v, prof.stash.r, prof.stash.buffer),
                prof.islandRadius, 2.0
        );
        double lim = profExp2.islandRadius - 0.004;
        double diagOut = (lim / Math.sqrt(2.0)) + 1e-12;
        assertTrue(!profExp2.isInsideIsland(diagOut, diagOut, 0.0, 0.004),
                "Superellipse diagonal slightly outside limit must not fast-accept");
        long prevRouteMisses = FroggyCore.getRouteCacheMisses();
        long prevPatMisses = FroggyCore.getPatternCacheMisses();
        FroggyCore.routeAroundStash(st, en, 0.065, profExp2);
        FroggyCore.optimizeLayout(items, "concentric", profExp2, 6, "island");
        assertTrue(FroggyCore.getRouteCacheMisses() == prevRouteMisses + 1,
                "Expected route cache miss when islandExponent changes");
        assertTrue(FroggyCore.getPatternCacheMisses() == prevPatMisses + 1,
                "Expected pattern cache miss when islandExponent changes");

        passed++;
        System.out.println("[PASS] testRoutePatternCachingAndTelemetry (routeHits=" + FroggyCore.getRouteCacheHits()
                + ", patHits=" + FroggyCore.getPatternCacheHits()
                + ", cold=" + String.format("%.1fms", p1.solveTimeMs)
                + ", warm=" + String.format("%.1fms", p2.solveTimeMs) + ")");
    }

    private static void testBenchmarkEngineAndSymmetryTelemetry() {
        assertTrue("2.7.0".equals(FroggyCore.ENGINE_VERSION),
                "Expected FroggyCore.ENGINE_VERSION == 2.7.0, got " + FroggyCore.ENGINE_VERSION);

        FroggyCore.IslandProfile prof = FroggyCore.buildDeviceProfile(1344, 2992);
        List<FroggyCore.PlacedItem> items = new ArrayList<>();
        String[] cats = new String[] { "day_flora", "nocturnal_flora", "statue", "structure", "tree" };
        String[] cols = new String[] { "ivory", "gold", "violet", "cyan", "emerald" };
        for (int i = 0; i < 20; i++) {
            double r = (i % 4 == 0) ? 0.080 : 0.058;
            FroggyCore.ItemSpec spec = new FroggyCore.ItemSpec(
                    "bench_" + i, "Bench Item " + i, cats[i % cats.length],
                    (i % 2 == 0) ? "day" : "night", r, i % 3, cols[i % cols.length], true
            );
            items.add(new FroggyCore.PlacedItem("buid_" + i, spec, false, 0.0, 0.0));
        }

        String[] subset = new String[] { "concentric", "hex-lattice", "star-rose" };
        FroggyCore.BenchmarkSummary summary = FroggyCore.runBenchmark(items, subset, prof, 6, "island", 2, false);
        assertTrue(summary.allOk, "Expected benchmark summary allOk == true");
        assertTrue(summary.deterministicAll, "Expected benchmark deterministicAll == true");
        assertTrue(summary.totalCollisions == 0, "Expected 0 benchmark collisions, got " + summary.totalCollisions);
        assertTrue(summary.totalSeedsReverted == 0, "Expected 0 seeds reverted");
        assertTrue(summary.results.size() == 3, "Expected 3 benchmark pattern results");
        assertTrue(summary.meanSymmetryScore >= 0.0 && summary.meanSymmetryScore <= 100.0,
                "Invalid meanSymmetryScore: " + summary.meanSymmetryScore);

        for (FroggyCore.BenchmarkPatternResult r : summary.results) {
            assertTrue(r.ok && r.deterministic, "Pattern failed benchmark: " + r.pattern);
            assertTrue(r.coldMs >= 0.0 && !Double.isNaN(r.warmMeanMs) && r.warmMeanMs >= 0.0,
                    "Expected valid coldMs and warmMeanMs for " + r.pattern);
            assertTrue(r.minHouseClearance >= 0.0, "Expected non-negative minHouseClearance for " + r.pattern);
            assertTrue(r.minStashClearance >= 0.0, "Expected non-negative minStashClearance for " + r.pattern);
            assertTrue(r.minPairwiseClearance >= 0.0, "Expected non-negative minPairwiseClearance for " + r.pattern);
            assertTrue(r.symmetryScore >= 0.0 && r.symmetryScore <= 100.0, "Invalid symmetryScore for " + r.pattern);
        }

        // Cold-every-round mode should leave warmMeanMs as NaN
        FroggyCore.BenchmarkSummary coldOnly = FroggyCore.runBenchmark(
                items, new String[] { "heart" }, prof, 6, "island", 2, true);
        assertTrue(coldOnly.allOk && Double.isNaN(coldOnly.results.get(0).warmMeanMs),
                "Expected NaN warmMeanMs in coldEveryRound mode");

        // Invalid parameters must be rejected cleanly
        int invalidRejections = 0;
        try {
            FroggyCore.runBenchmark(items, subset, prof, 6, "island", 0, false);
        } catch (IllegalArgumentException ex) { invalidRejections++; }
        try {
            FroggyCore.runBenchmark(items, subset, prof, 6, "island", 51, false);
        } catch (IllegalArgumentException ex) { invalidRejections++; }
        try {
            FroggyCore.runBenchmark(items, subset, prof, 0, "island", 1, false);
        } catch (IllegalArgumentException ex) { invalidRejections++; }
        try {
            FroggyCore.runBenchmark(items, subset, prof, 25, "island", 1, false);
        } catch (IllegalArgumentException ex) { invalidRejections++; }
        try {
            FroggyCore.runBenchmark(items, subset, prof, 6, "bogus-plane", 1, false);
        } catch (IllegalArgumentException ex) { invalidRejections++; }
        try {
            FroggyCore.runBenchmark(items, new String[] { "nonexistent-pattern" }, prof, 6, "island", 1, false);
        } catch (IllegalArgumentException ex) { invalidRejections++; }
        try {
            FroggyCore.runBenchmark(new ArrayList<>(), subset, prof, 6, "island", 1, false);
        } catch (IllegalArgumentException ex) { invalidRejections++; }
        try {
            FroggyCore.runBenchmark(items, subset, null, 6, "island", 1, false);
        } catch (IllegalArgumentException ex) { invalidRejections++; }
        assertTrue(invalidRejections == 8,
                "Expected all 8 invalid runBenchmark invocations to throw IllegalArgumentException, got " + invalidRejections);

        passed++;
        System.out.println("[PASS] testBenchmarkEngineAndSymmetryTelemetry (3 patterns x 2 rounds, 8 invalid-arg guards, mean="
                + String.format("%.2fms", summary.overallMeanMs)
                + ", meanSym=" + String.format("%.1f%%", summary.meanSymmetryScore) + ")");
    }

    public static void main(String[] args) {
        testHungarianBruteForce();
        testAllSevenPatternsBothPlanes();
        testNurseryCycleBreaking();
        testStashHazardDetour();
        testSyntheticArgbVision();
        testYellowGridDoesNotMergeIslandItems();
        testDrawerOpenAndRegionDiff();
        testHighDensity140ItemsAllPatternsAndVision();
        testLoadedIslandClosedDrawerBaseGrabAndEmptyTurf();
        testSaturated220AllPlacedItemsNeverThrows();
        testClosedGradientIslandWithYellowItemsAndToggleVerification();
        testCurrencySparklesSpawnedTokensAnd12SlotInventorySweep();
        testRoutePatternCachingAndTelemetry();
        testBenchmarkEngineAndSymmetryTelemetry();
        System.out.println("ALL " + passed + " FROGGY CORE SELF-TESTS PASSED!");
    }
}
