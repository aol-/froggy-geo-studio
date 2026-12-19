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

    public static void main(String[] args) {
        testHungarianBruteForce();
        testAllSevenPatternsBothPlanes();
        testNurseryCycleBreaking();
        testStashHazardDetour();
        testSyntheticArgbVision();
        System.out.println("ALL " + passed + " FROGGY CORE SELF-TESTS PASSED!");
    }
}
