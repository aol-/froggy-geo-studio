package com.yuup.froggygeostudio;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java geometry, Hungarian assignment, Stash-hazard waypoint routing,
 * seed-safe nursery cycle-breaking move sequencer, and computer-vision frame scanner
 * for Google's Froggy's World. Zero android.* dependencies so it can be verified
 * directly on desktop JVM as well as inside Android DEX.
 *
 * License: GPL-3.0-or-later
 */
public final class FroggyCore {

    public static final String ENGINE_VERSION = "2.7.0";
    public static final double GOLDEN_RATIO = (1.0 + Math.sqrt(5.0)) / 2.0;
    public static final double GOLDEN_ANGLE = 2.0 * Math.PI / (GOLDEN_RATIO * GOLDEN_RATIO);

    public static final String[] PATTERNS = new String[] {
            "concentric",
            "phyllotaxis",
            "hex-lattice",
            "diamond-grid",
            "star-rose",
            "heart",
            "themed-zones"
    };

    public static final List<String> COLOR_ORDER = Arrays.asList(
            "ivory", "gold", "amber", "crimson", "violet", "cyan", "emerald", "wood", "stone"
    );

    private FroggyCore() {}

    // -------------------------------------------------------------------------
    // Core Data Models
    // -------------------------------------------------------------------------

    public static final class CircleObstacle {
        public final double u;
        public final double v;
        public final double r;
        public final double buffer;

        public CircleObstacle(double u, double v, double r, double buffer) {
            this.u = u;
            this.v = v;
            this.r = r;
            this.buffer = buffer;
        }

        public double effectiveR() {
            return r + buffer;
        }
    }

    public static final class IslandProfile {
        public final String name;
        public final int width;
        public final int height;
        public final double cx;
        public final double cy;
        public final double sx;
        public final double sy;
        public final double topHeaderY;
        public final double bottomDrawerY;
        public CircleObstacle house;
        public CircleObstacle stash;
        public final double islandRadius;
        public final double islandExponent;

        public IslandProfile(
                String name, int width, int height,
                double cx, double cy, double sx, double sy,
                double topHeaderY, double bottomDrawerY,
                CircleObstacle house, CircleObstacle stash,
                double islandRadius, double islandExponent) {
            this.name = name;
            this.width = width;
            this.height = height;
            this.cx = cx;
            this.cy = cy;
            this.sx = sx;
            this.sy = sy;
            this.topHeaderY = topHeaderY;
            this.bottomDrawerY = bottomDrawerY;
            this.house = house;
            this.stash = stash;
            this.islandRadius = islandRadius;
            this.islandExponent = islandExponent;
        }

        public IslandProfile copy() {
            return new IslandProfile(
                    name, width, height, cx, cy, sx, sy, topHeaderY, bottomDrawerY,
                    new CircleObstacle(house.u, house.v, house.r, house.buffer),
                    new CircleObstacle(stash.u, stash.v, stash.r, stash.buffer),
                    islandRadius, islandExponent
            );
        }

        public IslandProfile withBounds(double newCx, double newCy, double newSx, double newSy) {
            return new IslandProfile(
                    name, width, height, newCx, newCy, newSx, newSy, topHeaderY, bottomDrawerY,
                    new CircleObstacle(house.u, house.v, house.r, house.buffer),
                    new CircleObstacle(stash.u, stash.v, stash.r, stash.buffer),
                    islandRadius, islandExponent
            );
        }

        public IslandProfile withDrawerTopY(double newBottomDrawerY) {
            double clamped = Math.max(height * 0.65, Math.min(height * 0.86, newBottomDrawerY));
            return new IslandProfile(
                    name, width, height, cx, cy, sx, sy, topHeaderY, clamped,
                    new CircleObstacle(house.u, house.v, house.r, house.buffer),
                    new CircleObstacle(stash.u, stash.v, stash.r, stash.buffer),
                    islandRadius, islandExponent
            );
        }

        public double[] islandToScreen(double u, double v) {
            double x = cx + (u - v) * sx;
            double y = cy + (u + v) * sy;
            return new double[] { x, y };
        }

        public double[] screenToIsland(double x, double y) {
            double dx = (x - cx) / sx;
            double dy = (y - cy) / sy;
            double u = 0.5 * (dx + dy);
            double v = 0.5 * (dy - dx);
            return new double[] { u, v };
        }

        public double superellipseNorm(double u, double v) {
            double p = islandExponent;
            return Math.pow(Math.pow(Math.abs(u), p) + Math.pow(Math.abs(v), p), 1.0 / p);
        }

        public boolean isInsideIsland(double u, double v, double r, double edgeMargin) {
            double limit = islandRadius - r - edgeMargin;
            if (limit <= 0.0) return false;
            double au = Math.abs(u), av = Math.abs(v);
            if (au > limit || av > limit) return false;
            if (islandExponent >= 2.0 && Math.max(au, av) * 1.414213562374 <= limit) return true;
            return superellipseNorm(u, v) <= limit;
        }

        public double[] clampToIsland(double u, double v, double r, double edgeMargin) {
            double limit = Math.max(0.05, islandRadius - r - edgeMargin);
            if (islandExponent >= 2.0 && Math.max(Math.abs(u), Math.abs(v)) * 1.414213562374 <= limit) {
                return new double[] { u, v };
            }
            double norm = superellipseNorm(u, v);
            if (norm > limit && norm > 1e-12) {
                double scale = limit / norm;
                return new double[] { u * scale, v * scale };
            }
            return new double[] { u, v };
        }

        public double houseClearance(double u, double v, double r) {
            return Math.hypot(u - house.u, v - house.v) - (house.effectiveR() + r);
        }

        public double stashClearance(double u, double v, double r) {
            return Math.hypot(u - stash.u, v - stash.v) - (stash.effectiveR() + r);
        }

        public boolean isValidSpot(double u, double v, double r, double margin) {
            if (!isInsideIsland(u, v, r, margin)) return false;
            if (houseClearance(u, v, r) < margin) return false;
            if (stashClearance(u, v, r) < margin) return false;
            return true;
        }

        public boolean inBottomDrawerZone(double u, double v) {
            double[] xy = islandToScreen(u, v);
            return xy[1] >= bottomDrawerY;
        }
    }

    public static IslandProfile buildDeviceProfile(int width, int height) {
        int w = Math.max(320, width);
        int h = Math.max(320, height);
        boolean portrait = h >= w;
        double refW = portrait ? 1344.0 : 2992.0;
        double refH = portrait ? 2992.0 : 1344.0;
        double refCy = portrait ? 1360.0 : 630.0;
        double refSx = portrait ? 450.0 : 580.0;
        double refSy = portrait ? 225.0 : 290.0;
        double refTop = portrait ? 260.0 : 120.0;
        double refBottom = portrait ? 2240.0 : 1050.0;

        double scaleX = w / refW;
        double scaleY = h / refH;
        double scaleIso = Math.min(scaleX, scaleY);

        return new IslandProfile(
                "android-" + w + "x" + h,
                w, h,
                w * 0.5,
                refCy * scaleY,
                refSx * scaleIso,
                refSy * scaleIso,
                refTop * scaleY,
                refBottom * scaleY,
                new CircleObstacle(-0.18, -0.18, 0.23, 0.0),
                new CircleObstacle(0.62, -0.32, 0.14, 0.06),
                0.94,
                2.4
        );
    }

    public static final class ItemSpec {
        public final String id;
        public final String name;
        public final String category;
        public final String weatherPool;
        public final double footprintRadius;
        public final int heightTier;
        public final String colorFamily;
        public final boolean livingFlora;

        public ItemSpec(
                String id, String name, String category, String weatherPool,
                double footprintRadius, int heightTier, String colorFamily, boolean livingFlora) {
            this.id = id;
            this.name = name;
            this.category = category;
            this.weatherPool = weatherPool;
            this.footprintRadius = footprintRadius;
            this.heightTier = heightTier;
            this.colorFamily = colorFamily;
            this.livingFlora = livingFlora;
        }
    }

    public static final class PlacedItem {
        public final String uid;
        public final ItemSpec item;
        public final boolean placed;
        public final double startU;
        public final double startV;

        public PlacedItem(String uid, ItemSpec item, boolean placed, double startU, double startV) {
            this.uid = uid;
            this.item = item;
            this.placed = placed;
            this.startU = startU;
            this.startV = startV;
        }
    }

    public static final class PatternSlot {
        public final int slotId;
        public double u;
        public double v;
        public final double anchorU;
        public final double anchorV;
        public final int expectedTier;
        public final String expectedCategory;
        public final String expectedColor;
        public final String zoneLabel;
        public final int ringOrArm;
        public final double rHint;

        public PatternSlot(
                int slotId, double u, double v, double anchorU, double anchorV,
                int expectedTier, String expectedCategory, String expectedColor,
                String zoneLabel, int ringOrArm, double rHint) {
            this.slotId = slotId;
            this.u = u;
            this.v = v;
            this.anchorU = anchorU;
            this.anchorV = anchorV;
            this.expectedTier = expectedTier;
            this.expectedCategory = expectedCategory;
            this.expectedColor = expectedColor;
            this.zoneLabel = zoneLabel;
            this.ringOrArm = ringOrArm;
            this.rHint = rHint;
        }
    }

    public static final class MoveStep {
        public final int step;
        public final String action; // PLACE_FROM_INVENTORY, DIRECT, STAGE, UNSTAGE, NO_OP
        public final String uid;
        public final String itemName;
        public final String zoneLabel;
        public final boolean hasStart;
        public final double fromU;
        public final double fromV;
        public final double toU;
        public final double toV;
        public final List<double[]> waypointsIsland;
        public final List<double[]> waypointsScreen;
        public final double dragPx;
        public final boolean stashDetour;
        public final boolean panCameraNorthFirst;
        public final boolean seedSafe;

        public MoveStep(
                int step, String action, String uid, String itemName, String zoneLabel,
                boolean hasStart, double fromU, double fromV, double toU, double toV,
                List<double[]> waypointsIsland, List<double[]> waypointsScreen,
                double dragPx, boolean stashDetour, boolean panCameraNorthFirst, boolean seedSafe) {
            this.step = step;
            this.action = action;
            this.uid = uid;
            this.itemName = itemName;
            this.zoneLabel = zoneLabel;
            this.hasStart = hasStart;
            this.fromU = fromU;
            this.fromV = fromV;
            this.toU = toU;
            this.toV = toV;
            this.waypointsIsland = waypointsIsland;
            this.waypointsScreen = waypointsScreen;
            this.dragPx = dragPx;
            this.stashDetour = stashDetour;
            this.panCameraNorthFirst = panCameraNorthFirst;
            this.seedSafe = seedSafe;
        }
    }

    public static final class OptimizationPlan {
        public final List<MoveStep> moves;
        public final List<MoveStep> noOps;
        public final List<double[]> finalTargetsIsland;
        public final List<Double> finalRadii;
        public final int totalItems;
        public final int cyclesBroken;
        public final int stashDetours;
        public final int drawerPanWarnings;
        public final double totalDragPx;
        public final double dragSavedPct;
        public final int seedsReverted;
        public final double solveTimeMs;
        public final double minPairwiseClearance;
        public final double minHouseClearance;
        public final double minStashClearance;
        public final double symmetryScore;
        public final double densityScale;
        public final int routeCacheHits;
        public final int patternCacheHits;

        public OptimizationPlan(
                List<MoveStep> moves, List<MoveStep> noOps,
                List<double[]> finalTargetsIsland, List<Double> finalRadii,
                int totalItems, int cyclesBroken, int stashDetours, int drawerPanWarnings,
                double totalDragPx, double dragSavedPct, int seedsReverted) {
            this(moves, noOps, finalTargetsIsland, finalRadii, totalItems, cyclesBroken, stashDetours,
                    drawerPanWarnings, totalDragPx, dragSavedPct, seedsReverted,
                    0.0, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                    100.0, 1.0, 0, 0);
        }

        public OptimizationPlan(
                List<MoveStep> moves, List<MoveStep> noOps,
                List<double[]> finalTargetsIsland, List<Double> finalRadii,
                int totalItems, int cyclesBroken, int stashDetours, int drawerPanWarnings,
                double totalDragPx, double dragSavedPct, int seedsReverted,
                double solveTimeMs, double minPairwiseClearance, double minStashClearance,
                double densityScale, int routeCacheHits, int patternCacheHits) {
            this(moves, noOps, finalTargetsIsland, finalRadii, totalItems, cyclesBroken, stashDetours,
                    drawerPanWarnings, totalDragPx, dragSavedPct, seedsReverted,
                    solveTimeMs, minPairwiseClearance, Double.POSITIVE_INFINITY, minStashClearance,
                    100.0, densityScale, routeCacheHits, patternCacheHits);
        }

        public OptimizationPlan(
                List<MoveStep> moves, List<MoveStep> noOps,
                List<double[]> finalTargetsIsland, List<Double> finalRadii,
                int totalItems, int cyclesBroken, int stashDetours, int drawerPanWarnings,
                double totalDragPx, double dragSavedPct, int seedsReverted,
                double solveTimeMs, double minPairwiseClearance, double minHouseClearance,
                double minStashClearance, double symmetryScore,
                double densityScale, int routeCacheHits, int patternCacheHits) {
            this.moves = moves;
            this.noOps = noOps;
            this.finalTargetsIsland = finalTargetsIsland;
            this.finalRadii = finalRadii;
            this.totalItems = totalItems;
            this.cyclesBroken = cyclesBroken;
            this.stashDetours = stashDetours;
            this.drawerPanWarnings = drawerPanWarnings;
            this.totalDragPx = totalDragPx;
            this.dragSavedPct = dragSavedPct;
            this.seedsReverted = seedsReverted;
            this.solveTimeMs = solveTimeMs;
            this.minPairwiseClearance = minPairwiseClearance;
            this.minHouseClearance = minHouseClearance;
            this.minStashClearance = minStashClearance;
            this.symmetryScore = symmetryScore;
            this.densityScale = densityScale;
            this.routeCacheHits = routeCacheHits;
            this.patternCacheHits = patternCacheHits;
        }
    }

    public static final class BenchmarkPatternResult {
        public final String pattern;
        public final boolean ok;
        public final boolean deterministic;
        public final int rounds;
        public final double coldMs;
        public final double warmMeanMs; // Double.NaN when no warm rounds executed
        public final double minMs;
        public final double medianMs;
        public final double meanMs;
        public final double maxMs;
        public final int activeMoves;
        public final int cyclesBroken;
        public final int stashDetours;
        public final int seedsReverted;
        public final int collisions;
        public final double minPairwiseClearance;
        public final double minHouseClearance;
        public final double minStashClearance;
        public final double symmetryScore;

        public BenchmarkPatternResult(
                String pattern, boolean ok, boolean deterministic, int rounds,
                double coldMs, double warmMeanMs, double minMs, double medianMs, double meanMs, double maxMs,
                int activeMoves, int cyclesBroken, int stashDetours, int seedsReverted, int collisions,
                double minPairwiseClearance, double minHouseClearance, double minStashClearance, double symmetryScore) {
            this.pattern = pattern;
            this.ok = ok;
            this.deterministic = deterministic;
            this.rounds = rounds;
            this.coldMs = coldMs;
            this.warmMeanMs = warmMeanMs;
            this.minMs = minMs;
            this.medianMs = medianMs;
            this.meanMs = meanMs;
            this.maxMs = maxMs;
            this.activeMoves = activeMoves;
            this.cyclesBroken = cyclesBroken;
            this.stashDetours = stashDetours;
            this.seedsReverted = seedsReverted;
            this.collisions = collisions;
            this.minPairwiseClearance = minPairwiseClearance;
            this.minHouseClearance = minHouseClearance;
            this.minStashClearance = minStashClearance;
            this.symmetryScore = symmetryScore;
        }
    }

    public static final class BenchmarkSummary {
        public final String engineVersion;
        public final boolean allOk;
        public final boolean deterministicAll;
        public final int totalCollisions;
        public final int totalSeedsReverted;
        public final double overallMeanMs;
        public final double meanSymmetryScore;
        public final List<BenchmarkPatternResult> results;

        public BenchmarkSummary(
                String engineVersion, boolean allOk, boolean deterministicAll,
                int totalCollisions, int totalSeedsReverted,
                double overallMeanMs, double meanSymmetryScore,
                List<BenchmarkPatternResult> results) {
            this.engineVersion = engineVersion;
            this.allOk = allOk;
            this.deterministicAll = deterministicAll;
            this.totalCollisions = totalCollisions;
            this.totalSeedsReverted = totalSeedsReverted;
            this.overallMeanMs = overallMeanMs;
            this.meanSymmetryScore = meanSymmetryScore;
            this.results = Collections.unmodifiableList(new ArrayList<>(results));
        }
    }

    // Bounded LRU caches for route & pattern slot synthesis (synchronized for thread safety)
    private static final int ROUTE_CACHE_MAX = 1024;
    private static final int PATTERN_CACHE_MAX = 32;
    private static final Map<String, StashRoute> ROUTE_CACHE =
            new LinkedHashMap<String, StashRoute>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, StashRoute> eldest) {
                    return size() > ROUTE_CACHE_MAX;
                }
            };
    private static final Map<String, List<PatternSlot>> PATTERN_CACHE =
            new LinkedHashMap<String, List<PatternSlot>>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<PatternSlot>> eldest) {
                    return size() > PATTERN_CACHE_MAX;
                }
            };
    private static int routeCacheHits = 0;
    private static int routeCacheMisses = 0;
    private static int patternCacheHits = 0;
    private static int patternCacheMisses = 0;

    public static synchronized int getRouteCacheHits() { return routeCacheHits; }
    public static synchronized int getRouteCacheMisses() { return routeCacheMisses; }
    public static synchronized int getPatternCacheHits() { return patternCacheHits; }
    public static synchronized int getPatternCacheMisses() { return patternCacheMisses; }

    public static synchronized void clearCaches() {
        ROUTE_CACHE.clear();
        PATTERN_CACHE.clear();
        routeCacheHits = 0;
        routeCacheMisses = 0;
        patternCacheHits = 0;
        patternCacheMisses = 0;
    }

    // -------------------------------------------------------------------------
    // Geometric Pattern Synthesis (All 7 Patterns + Screen/Island Planes)
    // -------------------------------------------------------------------------

    private static double[] screenUnitToIsland(double px, double py, IslandProfile profile, double scale) {
        double radPx = Math.min(profile.sx, profile.sy * 1.55) * scale;
        double sx = profile.cx + px * radPx;
        double sy = profile.cy + py * radPx;
        return profile.screenToIsland(sx, sy);
    }

    private static double[] pointPlaneTransform(double a, double b, String plane, IslandProfile profile) {
        if ("screen".equals(plane)) {
            return screenUnitToIsland(a, b, profile, 0.86);
        }
        return new double[] { a, b };
    }

    private static List<ItemSpec> colorAlternatingOrder(List<ItemSpec> items) {
        Map<String, List<ItemSpec>> buckets = new LinkedHashMap<>();
        for (ItemSpec it : items) {
            buckets.computeIfAbsent(it.colorFamily, k -> new ArrayList<>()).add(it);
        }
        List<String> keys = new ArrayList<>(buckets.keySet());
        keys.sort((c1, c2) -> {
            int cmp = Integer.compare(buckets.get(c2).size(), buckets.get(c1).size());
            if (cmp != 0) return cmp;
            int i1 = COLOR_ORDER.indexOf(c1);
            int i2 = COLOR_ORDER.indexOf(c2);
            return Integer.compare(i1 >= 0 ? i1 : 99, i2 >= 0 ? i2 : 99);
        });
        List<ItemSpec> ordered = new ArrayList<>(items.size());
        boolean progress = true;
        while (progress) {
            progress = false;
            for (String k : keys) {
                List<ItemSpec> b = buckets.get(k);
                if (!b.isEmpty()) {
                    ordered.add(b.remove(0));
                    progress = true;
                }
            }
        }
        return ordered;
    }

    private static List<PatternSlot> generateConcentric(
            List<ItemSpec> items, IslandProfile profile, int symmetry, String plane) {
        int n = items.size();
        List<ItemSpec> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparingInt((ItemSpec it) -> it.heightTier)
                .thenComparingDouble(it -> it.footprintRadius)
                .thenComparing(it -> it.name));

        List<ItemSpec> flat = new ArrayList<>(n);
        for (int t = 0; t <= 3; t++) {
            List<ItemSpec> grp = new ArrayList<>();
            for (ItemSpec it : sorted) {
                if (it.heightTier == t) grp.add(it);
            }
            if (!grp.isEmpty()) flat.addAll(colorAlternatingOrder(grp));
        }
        for (ItemSpec it : sorted) {
            if (it.heightTier < 0 || it.heightTier > 3) flat.add(it);
        }

        double centerU = "island".equals(plane) ? 0.04 : 0.0;
        double centerV = "island".equals(plane) ? 0.06 : 0.0;

        double totalRadAll = 0.0;
        for (ItemSpec it : flat) totalRadAll += it.footprintRadius;
        double avgRadAll = totalRadAll / Math.max(1, n);
        double spotR = Math.min(0.055, avgRadAll);

        List<Double> ringRadii = new ArrayList<>();
        List<List<ItemSpec>> ringChunks = new ArrayList<>();
        int idx = 0;
        int ringIdx = 0;
        if (n <= 42) {
            double[] baseRadii = new double[] { 0.24, 0.43, 0.62, 0.79, 0.89 };
            while (idx < n) {
                double r = ringIdx < baseRadii.length ? baseRadii[ringIdx] : Math.min(0.88, 0.24 + 0.17 * ringIdx);
                int endLook = Math.min(n, idx + 8);
                double radSum = 0.0;
                for (int k = idx; k < endLook; k++) radSum += flat.get(k).footprintRadius;
                double avgRad = radSum / Math.max(1, endLook - idx);
                int minCap = (ringIdx == 0 && n >= symmetry) ? Math.max(3, symmetry) : 4;
                int cap = Math.max(minCap, (int) ((2.0 * Math.PI * r * 0.74) / Math.max(0.11, 2.25 * avgRad)));
                if (ringIdx >= 3) cap = Math.max(cap, n - idx);
                int chunkEnd = Math.min(n, idx + cap);
                ringRadii.add(r);
                ringChunks.add(new ArrayList<>(flat.subList(idx, chunkEnd)));
                idx = chunkEnd;
                ringIdx++;
            }
        } else {
            double dr = Math.max(0.065, 2.15 * avgRadAll);
            double r = 0.16;
            while (idx < n) {
                double rr = Math.min(0.90, r);
                int endLook = Math.min(n, idx + 12);
                double radSum = 0.0;
                for (int k = idx; k < endLook; k++) radSum += flat.get(k).footprintRadius;
                double avgRad = radSum / Math.max(1, endLook - idx);
                int minCap = (ringIdx == 0 && n >= symmetry) ? Math.max(4, symmetry) : 6;
                int cap = Math.max(minCap, (int) ((2.0 * Math.PI * rr * 0.78) / Math.max(0.045, 2.10 * avgRad)));
                if (rr >= 0.885 || ringIdx >= 11) cap = Math.max(cap, n - idx);
                int chunkEnd = Math.min(n, idx + cap);
                ringRadii.add(rr);
                ringChunks.add(new ArrayList<>(flat.subList(idx, chunkEnd)));
                idx = chunkEnd;
                ringIdx++;
                r += dr;
            }
        }

        List<PatternSlot> slots = new ArrayList<>(n);
        int slotId = 0;
        for (int rIdx = 0; rIdx < ringChunks.size(); rIdx++) {
            double radius = ringRadii.get(rIdx);
            List<ItemSpec> chunk = ringChunks.get(rIdx);
            int k = chunk.size();
            int sampleCount = Math.max(72, k * 12);
            double phase = (Math.PI / Math.max(3, symmetry)) * (rIdx % 2);
            List<double[]> validPts = new ArrayList<>();
            for (int s = 0; s < sampleCount; s++) {
                double theta = phase + 2.0 * Math.PI * s / sampleCount;
                double[] uv = pointPlaneTransform(centerU + radius * Math.cos(theta), centerV + radius * Math.sin(theta), plane, profile);
                if (profile.isValidSpot(uv[0], uv[1], spotR, 0.005)) {
                    validPts.add(new double[] { theta, uv[0], uv[1] });
                }
            }
            if (validPts.size() < k) {
                double[] drs = new double[] { 0.055, -0.055, 0.11, -0.11 };
                for (double dRad : drs) {
                    double rr = Math.max(0.10, Math.min(0.89, radius + dRad));
                    for (int s = 0; s < 64; s++) {
                        double theta = phase + 2.0 * Math.PI * s / 64.0;
                        double[] uv = pointPlaneTransform(centerU + rr * Math.cos(theta), centerV + rr * Math.sin(theta), plane, profile);
                        if (profile.isValidSpot(uv[0], uv[1], spotR, 0.004)) {
                            validPts.add(new double[] { theta, uv[0], uv[1] });
                        }
                    }
                }
            }
            if (validPts.isEmpty()) {
                for (int i = 0; i < k; i++) {
                    double th = 2.0 * Math.PI * i / Math.max(1, k);
                    validPts.add(new double[] { th, 0.3 * Math.cos(i), 0.3 * Math.sin(i) });
                }
            }

            for (int j = 0; j < k; j++) {
                ItemSpec it = chunk.get(j);
                int pick = k > 1 ? (int) Math.round(j * (validPts.size() - 1.0) / (k - 1.0)) : 0;
                double[] pt = validPts.get(Math.min(pick, validPts.size() - 1));
                slots.add(new PatternSlot(
                        slotId++, pt[1], pt[2], pt[1], pt[2],
                        it.heightTier, it.category, it.colorFamily,
                        "Ring " + (rIdx + 1), rIdx + 1, it.footprintRadius
                ));
            }
        }
        return slots;
    }

    private static List<PatternSlot> generatePhyllotaxis(
            List<ItemSpec> items, IslandProfile profile, int symmetry, String plane) {
        int n = items.size();
        List<ItemSpec> ordered = new ArrayList<>(items);
        ordered.sort(Comparator.comparingDouble((ItemSpec it) -> it.footprintRadius)
                .thenComparingInt(it -> it.heightTier)
                .thenComparing(it -> it.colorFamily));

        double totalArea = 0.0;
        double radSumAll = 0.0;
        for (ItemSpec it : ordered) {
            double rr = it.footprintRadius + Math.min(0.012, it.footprintRadius * 0.20);
            totalArea += Math.PI * rr * rr;
            radSumAll += it.footprintRadius;
        }
        double avgRad = radSumAll / Math.max(1, n);
        double minScaleC = Math.max(0.030, avgRad * 1.25);
        double scaleC = Math.max(minScaleC, Math.min(0.185, Math.sqrt(Math.max(0.06, totalArea * 1.42) / Math.max(1, n)) * 1.05));
        double phaseOffset = (symmetry % 12) * 0.21;

        List<PatternSlot> slots = new ArrayList<>(n);
        int k = 1;
        int resets = 0;
        int kLimit = Math.max(1500, n * 45);
        while (slots.size() < n && k < kLimit) {
            ItemSpec it = ordered.get(slots.size());
            double r = scaleC * Math.sqrt(k);
            if (r > 0.90 && resets < 18) {
                scaleC *= 0.90;
                k = 1;
                slots.clear();
                resets++;
                continue;
            }
            double theta = k * GOLDEN_ANGLE + phaseOffset;
            double[] uv = pointPlaneTransform(r * Math.cos(theta), r * Math.sin(theta), plane, profile);
            k++;
            if (!profile.isValidSpot(uv[0], uv[1], it.footprintRadius, 0.004)) continue;

            boolean tooClose = false;
            for (PatternSlot s : slots) {
                if (Math.hypot(uv[0] - s.u, uv[1] - s.v) < (it.footprintRadius + s.rHint) * 0.88) {
                    tooClose = true;
                    break;
                }
            }
            if (tooClose) continue;

            int arm = (slots.size() % Math.max(3, symmetry)) + 1;
            slots.add(new PatternSlot(
                    slots.size(), uv[0], uv[1], uv[0], uv[1],
                    it.heightTier, it.category, it.colorFamily,
                    "Spiral Arm " + arm, arm, it.footprintRadius
            ));
        }

        while (slots.size() < n) {
            ItemSpec it = ordered.get(slots.size());
            double theta = slots.size() * GOLDEN_ANGLE;
            double r = 0.2 + 0.6 * ((slots.size() + 1.0) / (n + 1.0));
            double[] uv = profile.clampToIsland(r * Math.cos(theta), r * Math.sin(theta), it.footprintRadius, 0.008);
            slots.add(new PatternSlot(
                    slots.size(), uv[0], uv[1], uv[0], uv[1],
                    it.heightTier, it.category, it.colorFamily,
                    "Spiral Outer", 1, it.footprintRadius
            ));
        }
        return slots;
    }

    private static List<PatternSlot> generateHexLattice(
            List<ItemSpec> items, IslandProfile profile, int symmetry, String plane) {
        int n = items.size();
        double radSum = 0.0;
        for (ItemSpec it : items) radSum += it.footprintRadius;
        double avgR = radSum / Math.max(1, n);

        double pitch = Math.max(0.28, avgR * 3.4);
        double minPitch = Math.max(0.036, avgR * 1.82);
        double rot = (symmetry % 6) * (Math.PI / 18.0);
        double cosR = Math.cos(rot);
        double sinR = Math.sin(rot);

        List<double[]> bestNodes = new ArrayList<>();
        List<double[]> lastNodes = new ArrayList<>();
        while (pitch >= minPitch) {
            List<double[]> nodes = new ArrayList<>();
            int span = (int) Math.ceil(1.25 / pitch) + 2;
            for (int q = -span; q <= span; q++) {
                for (int s = -span; s <= span; s++) {
                    double ax = pitch * (q + 0.5 * s);
                    double ay = pitch * (Math.sqrt(3.0) * 0.5 * s);
                    double rx = ax * cosR - ay * sinR;
                    double ry = ax * sinR + ay * cosR;
                    double[] uv = pointPlaneTransform(rx, ry, plane, profile);
                    if (profile.isValidSpot(uv[0], uv[1], avgR * 0.88, 0.004)) {
                        nodes.add(new double[] { uv[0], uv[1], q, s });
                    }
                }
            }
            lastNodes = nodes;
            if (nodes.size() >= n) {
                bestNodes = nodes;
                break;
            }
            pitch *= 0.92;
        }
        if (bestNodes.size() < n) bestNodes = lastNodes;

        bestNodes.sort((a, b) -> {
            int qa = (int) a[2], sa = (int) a[3];
            int qb = (int) b[2], sb = (int) b[3];
            int ra = Math.max(Math.abs(qa), Math.max(Math.abs(sa), Math.abs(qa + sa)));
            int rb = Math.max(Math.abs(qb), Math.max(Math.abs(sb), Math.abs(qb + sb)));
            int cmp = Integer.compare(ra, rb);
            if (cmp != 0) return cmp;
            return Double.compare(Math.atan2(a[1], a[0]), Math.atan2(b[1], b[0]));
        });

        List<double[]> selected = bestNodes.subList(0, Math.min(n, bestNodes.size()));
        List<double[]> axisNodes = new ArrayList<>();
        List<double[]> cellNodes = new ArrayList<>();
        for (double[] nd : selected) {
            if (nd[2] == 0.0 || nd[3] == 0.0) axisNodes.add(nd);
            else cellNodes.add(nd);
        }
        List<double[]> orderedNodes = new ArrayList<>(selected.size());
        orderedNodes.addAll(axisNodes);
        orderedNodes.addAll(cellNodes);

        List<ItemSpec> structs = new ArrayList<>();
        List<ItemSpec> floraRaw = new ArrayList<>();
        for (ItemSpec it : items) {
            if ("structure".equals(it.category) || "statue".equals(it.category) || "recreation".equals(it.category)) {
                structs.add(it);
            } else {
                floraRaw.add(it);
            }
        }
        List<ItemSpec> orderedItems = new ArrayList<>(n);
        orderedItems.addAll(structs);
        orderedItems.addAll(colorAlternatingOrder(floraRaw));

        List<PatternSlot> slots = new ArrayList<>(n);
        for (int idx = 0; idx < n; idx++) {
            ItemSpec it = orderedItems.get(idx);
            double u, v;
            int hexRing;
            String label;
            if (idx < orderedNodes.size()) {
                double[] nd = orderedNodes.get(idx);
                u = nd[0];
                v = nd[1];
                int q = (int) nd[2], s = (int) nd[3];
                hexRing = Math.max(Math.abs(q), Math.max(Math.abs(s), Math.abs(q + s)));
                label = (q == 0 || s == 0) ? "Hex Axis" : ("Hex Shell " + hexRing);
            } else {
                double theta = idx * GOLDEN_ANGLE;
                double[] uv = profile.clampToIsland(0.5 * Math.cos(theta), 0.5 * Math.sin(theta), it.footprintRadius, 0.008);
                u = uv[0];
                v = uv[1];
                hexRing = 3;
                label = "Hex Edge";
            }
            slots.add(new PatternSlot(
                    idx, u, v, u, v,
                    it.heightTier, it.category, it.colorFamily, label, hexRing, it.footprintRadius
            ));
        }
        return slots;
    }

    private static List<PatternSlot> generateDiamondGrid(
            List<ItemSpec> items, IslandProfile profile, int symmetry, String plane) {
        int n = items.size();
        double radSum = 0.0;
        for (ItemSpec it : items) radSum += it.footprintRadius;
        double avgR = radSum / Math.max(1, n);

        double pitch = Math.max(0.28, avgR * 3.4);
        double minPitch = Math.max(0.036, avgR * 1.82);
        List<double[]> bestNodes = new ArrayList<>();
        List<double[]> lastNodes = new ArrayList<>();
        while (pitch >= minPitch) {
            List<double[]> nodes = new ArrayList<>();
            int span = (int) Math.ceil(1.1 / pitch) + 1;
            for (int gi = -span; gi <= span; gi++) {
                for (int gj = -span; gj <= span; gj++) {
                    double[] uv = pointPlaneTransform(gi * pitch, gj * pitch, plane, profile);
                    if (profile.isValidSpot(uv[0], uv[1], avgR * 0.88, 0.004)) {
                        nodes.add(new double[] { uv[0], uv[1], gi, gj });
                    }
                }
            }
            lastNodes = nodes;
            if (nodes.size() >= n) {
                bestNodes = nodes;
                break;
            }
            pitch *= 0.92;
        }
        if (bestNodes.size() < n) bestNodes = lastNodes;

        bestNodes.sort((a, b) -> {
            int ma = Math.abs((int) a[2]) + Math.abs((int) a[3]);
            int mb = Math.abs((int) b[2]) + Math.abs((int) b[3]);
            int cmp = Integer.compare(ma, mb);
            if (cmp != 0) return cmp;
            int da = Math.abs(Math.abs((int) a[2]) - Math.abs((int) a[3]));
            int db = Math.abs(Math.abs((int) b[2]) - Math.abs((int) b[3]));
            cmp = Integer.compare(da, db);
            if (cmp != 0) return cmp;
            return Double.compare(Math.atan2(a[1], a[0]), Math.atan2(b[1], b[0]));
        });

        List<double[]> selected = bestNodes.subList(0, Math.min(n, bestNodes.size()));
        List<double[]> avenueNodes = new ArrayList<>();
        List<double[]> parterreNodes = new ArrayList<>();
        for (double[] nd : selected) {
            if (nd[2] == 0.0 || nd[3] == 0.0) avenueNodes.add(nd);
            else parterreNodes.add(nd);
        }
        List<double[]> orderedNodes = new ArrayList<>(selected.size());
        orderedNodes.addAll(avenueNodes);
        orderedNodes.addAll(parterreNodes);

        List<ItemSpec> avenueItems = new ArrayList<>();
        List<ItemSpec> parterreItems = new ArrayList<>();
        for (ItemSpec it : items) {
            if ("structure".equals(it.category) || "recreation".equals(it.category) || "statue".equals(it.category)) {
                avenueItems.add(it);
            } else {
                parterreItems.add(it);
            }
        }
        parterreItems.sort(Comparator.comparingInt((ItemSpec it) -> it.heightTier)
                .thenComparing(it -> it.colorFamily));
        List<ItemSpec> orderedItems = new ArrayList<>(n);
        orderedItems.addAll(avenueItems);
        orderedItems.addAll(parterreItems);

        List<PatternSlot> slots = new ArrayList<>(n);
        for (int idx = 0; idx < n; idx++) {
            ItemSpec it = orderedItems.get(idx);
            double u, v;
            int quad;
            String label;
            if (idx < orderedNodes.size()) {
                double[] nd = orderedNodes.get(idx);
                u = nd[0];
                v = nd[1];
                int gi = (int) nd[2], gj = (int) nd[3];
                quad = (gi >= 0 ? 1 : 2) + (gj >= 0 ? 0 : 2);
                label = (gi == 0 || gj == 0) ? "Central Avenue" : ("Parterre Q" + quad);
            } else {
                double theta = idx * GOLDEN_ANGLE;
                double[] uv = profile.clampToIsland(0.55 * Math.cos(theta), 0.55 * Math.sin(theta), it.footprintRadius, 0.008);
                u = uv[0];
                v = uv[1];
                quad = 1;
                label = "Courtyard Rim";
            }
            slots.add(new PatternSlot(
                    idx, u, v, u, v,
                    it.heightTier, it.category, it.colorFamily, label, quad, it.footprintRadius
            ));
        }
        return slots;
    }

    private static List<PatternSlot> generateStarRose(
            List<ItemSpec> items, IslandProfile profile, int symmetry, String plane) {
        int n = items.size();
        int kPts = Math.max(3, Math.min(10, symmetry));

        List<ItemSpec> focal = new ArrayList<>();
        List<ItemSpec> petalsRaw = new ArrayList<>();
        for (ItemSpec it : items) {
            if ("statue".equals(it.category) || "structure".equals(it.category)
                    || "recreation".equals(it.category) || "tree".equals(it.category)) {
                focal.add(it);
            } else {
                petalsRaw.add(it);
            }
        }
        List<ItemSpec> orderedItems = new ArrayList<>(n);
        orderedItems.addAll(focal);
        orderedItems.addAll(colorAlternatingOrder(petalsRaw));

        double avgRad = 0.0;
        for (ItemSpec it : items) avgRad += it.footprintRadius;
        avgRad /= Math.max(1, n);
        double spotR = Math.min(0.055, avgRad);

        List<double[]> candidates = new ArrayList<>();
        List<String> candLabels = new ArrayList<>();
        double[] apexRads = new double[] { 0.80, 0.70, 0.58 };
        for (int p = 0; p < kPts; p++) {
            double theta = 2.0 * Math.PI * p / kPts - Math.PI / 2.0;
            for (double rad : apexRads) {
                double[] uv = pointPlaneTransform(rad * Math.cos(theta), rad * Math.sin(theta), plane, profile);
                if (profile.isValidSpot(uv[0], uv[1], Math.min(0.065, avgRad), 0.005)) {
                    candidates.add(new double[] { uv[0], uv[1], p + 1 });
                    candLabels.add("Star Apex " + (p + 1));
                    break;
                }
            }
        }

        int remaining = Math.max(0, n - candidates.size());
        int dense = Math.max(240, remaining * 10);
        List<double[]> rosePts = new ArrayList<>();
        List<String> roseLabels = new ArrayList<>();
        double[][] shells = n > 48
                ? new double[][] { { 0.28, 0.54, 0 }, { 0.20, 0.44, 1 }, { 0.14, 0.34, 0 }, { 0.12, 0.22, 1 } }
                : new double[][] { { 0.24, 0.54, 0 }, { 0.18, 0.34, 1 } };
        for (int sh = 0; sh < shells.length; sh++) {
            if (sh > 0 && rosePts.size() >= remaining * 2 && n <= 48) break;
            double rBase = shells[sh][0], rAmp = shells[sh][1];
            boolean useSin = shells[sh][2] > 0.5;
            for (int s = 0; s < dense; s++) {
                double theta = 2.0 * Math.PI * s / dense - Math.PI / 2.0;
                double wave = useSin ? Math.abs(Math.sin(0.5 * kPts * theta)) : Math.abs(Math.cos(0.5 * kPts * theta));
                double r = rBase + rAmp * wave;
                double[] uv = pointPlaneTransform(r * Math.cos(theta), r * Math.sin(theta), plane, profile);
                if (profile.isValidSpot(uv[0], uv[1], spotR, 0.004)) {
                    double normAng = ((theta + Math.PI / 2.0) % (2.0 * Math.PI) + 2.0 * Math.PI) % (2.0 * Math.PI);
                    int arm = (int) (normAng / (2.0 * Math.PI / kPts)) + 1;
                    rosePts.add(new double[] { uv[0], uv[1], arm });
                    roseLabels.add((sh == 0 ? "Petal " : "Inner Petal ") + arm);
                }
            }
        }

        List<double[]> picked = new ArrayList<>(n);
        List<String> pickedLabels = new ArrayList<>(n);
        int takeApex = Math.min(n, candidates.size());
        for (int i = 0; i < takeApex; i++) {
            picked.add(candidates.get(i));
            pickedLabels.add(candLabels.get(i));
        }
        int need = n - picked.size();
        if (need > 0 && !rosePts.isEmpty()) {
            for (int j = 0; j < need; j++) {
                int idx = need > 1 ? (int) Math.round(j * (rosePts.size() - 1.0) / (need - 1.0)) : 0;
                int safeIdx = Math.min(idx, rosePts.size() - 1);
                picked.add(rosePts.get(safeIdx));
                pickedLabels.add(roseLabels.get(safeIdx));
            }
        }

        List<PatternSlot> slots = new ArrayList<>(n);
        for (int idx = 0; idx < n; idx++) {
            ItemSpec it = orderedItems.get(idx);
            double u, v;
            int arm;
            String label;
            if (idx < picked.size()) {
                double[] pt = picked.get(idx);
                u = pt[0];
                v = pt[1];
                arm = (int) pt[2];
                label = pickedLabels.get(idx);
            } else {
                double theta = idx * GOLDEN_ANGLE;
                double[] uv = profile.clampToIsland(0.55 * Math.cos(theta), 0.55 * Math.sin(theta), it.footprintRadius, 0.008);
                u = uv[0];
                v = uv[1];
                arm = 1;
                label = "Star Accent";
            }
            slots.add(new PatternSlot(
                    idx, u, v, u, v,
                    it.heightTier, it.category, it.colorFamily, label, arm, it.footprintRadius
            ));
        }
        return slots;
    }

    private static double[] heartPoint(double t, double scale, String plane, IslandProfile profile) {
        double sinT = Math.sin(t);
        double hx = 16.0 * sinT * sinT * sinT;
        double hy = -(13.0 * Math.cos(t) - 5.0 * Math.cos(2.0 * t) - 2.0 * Math.cos(3.0 * t) - Math.cos(4.0 * t));
        double nx = (hx / 17.5) * scale;
        double ny = ((hy + 2.2) / 17.5) * scale;
        if ("island".equals(plane)) {
            double ang = Math.PI / 4.0;
            double u = (nx * Math.cos(ang) + ny * Math.sin(ang)) + 0.04;
            double v = (-nx * Math.sin(ang) + ny * Math.cos(ang)) + 0.04;
            return new double[] { u, v };
        }
        return screenUnitToIsland(nx, ny, profile, 0.88);
    }

    private static List<PatternSlot> generateHeart(
            List<ItemSpec> items, IslandProfile profile, int symmetry, String plane) {
        int n = items.size();
        List<ItemSpec> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparingInt((ItemSpec it) -> it.heightTier)
                .thenComparingDouble(it -> it.footprintRadius));
        List<ItemSpec> ordered = colorAlternatingOrder(sorted);

        double avgRad = 0.0;
        for (ItemSpec it : ordered) avgRad += it.footprintRadius;
        avgRad /= Math.max(1, n);
        double spotR = Math.min(0.055, avgRad);

        double[] scales = n > 90 ? new double[] { 0.90, 0.77, 0.64, 0.51, 0.38, 0.25 }
                : (n > 45 ? new double[] { 0.88, 0.70, 0.52, 0.34 }
                : (n > 16 ? new double[] { 0.86, 0.60, 0.36 }
                : (n > 10 ? new double[] { 0.84, 0.54 } : new double[] { 0.78 })));
        double wSum = 0.0;
        for (double s : scales) wSum += s;

        int[] perShell = new int[scales.length];
        int rem = n;
        for (int i = 0; i < scales.length; i++) {
            int cnt = (i == scales.length - 1) ? rem : Math.max(1, (int) Math.round(n * scales[i] / wSum));
            cnt = Math.min(cnt, rem);
            perShell[i] = cnt;
            rem -= cnt;
        }

        List<double[]> shellPts = new ArrayList<>(n);
        for (int sIdx = 0; sIdx < scales.length; sIdx++) {
            int cnt = perShell[sIdx];
            if (cnt <= 0) continue;
            double sc = scales[sIdx];
            int samples = Math.max(360, cnt * 8);
            List<double[]> raw = new ArrayList<>(samples);
            List<double[]> valid = new ArrayList<>();
            for (int i = 0; i < samples; i++) {
                double[] pt = heartPoint(2.0 * Math.PI * i / samples, sc, plane, profile);
                raw.add(pt);
                if (profile.isValidSpot(pt[0], pt[1], spotR, 0.005)) {
                    valid.add(pt);
                }
            }
            if (valid.isEmpty()) {
                for (double[] pt : raw) {
                    valid.add(profile.clampToIsland(pt[0], pt[1], 0.06, 0.008));
                }
            }
            double[] arc = new double[valid.size()];
            arc[0] = 0.0;
            for (int i = 1; i < valid.size(); i++) {
                arc[i] = arc[i - 1] + Math.hypot(valid.get(i)[0] - valid.get(i - 1)[0], valid.get(i)[1] - valid.get(i - 1)[1]);
            }
            double totalLen = Math.max(1e-6, arc[arc.length - 1]);
            for (int j = 0; j < cnt; j++) {
                double targetD = totalLen * (j + 0.5) / cnt;
                int bestI = 0;
                for (int i = 0; i < arc.length; i++) {
                    if (arc[i] >= targetD) {
                        bestI = i;
                        break;
                    }
                }
                double[] pt = valid.get(bestI);
                shellPts.add(new double[] { pt[0], pt[1], sIdx + 1 });
            }
        }

        List<PatternSlot> slots = new ArrayList<>(n);
        for (int idx = 0; idx < n; idx++) {
            ItemSpec it = ordered.get(idx);
            double[] pt = shellPts.get(idx);
            int sh = (int) pt[2];
            slots.add(new PatternSlot(
                    idx, pt[0], pt[1], pt[0], pt[1],
                    it.heightTier, it.category, it.colorFamily,
                    "Heart Shell " + sh, sh, it.footprintRadius
            ));
        }
        return slots;
    }

    private static List<PatternSlot> generateThemedZones(
            List<ItemSpec> items, IslandProfile profile, int symmetry, String plane) {
        String[] zoneNames = new String[] {
                "NE Orchard & Park",
                "SW Moon Garden",
                "NW Guardian Shrine",
                "SE Lantern Walk"
        };
        Map<String, List<ItemSpec>> buckets = new LinkedHashMap<>();
        for (String z : zoneNames) buckets.put(z, new ArrayList<>());

        for (ItemSpec it : items) {
            if ("tree".equals(it.category) || "recreation".equals(it.category)) {
                buckets.get("NE Orchard & Park").add(it);
            } else if ("nocturnal_flora".equals(it.category)
                    || ("night".equals(it.weatherPool) && "seasonal".equals(it.category))) {
                buckets.get("SW Moon Garden").add(it);
            } else if ("statue".equals(it.category) || "day_flora".equals(it.category) || "snow_flora".equals(it.category)) {
                buckets.get("NW Guardian Shrine").add(it);
            } else {
                buckets.get("SE Lantern Walk").add(it);
            }
        }

        int maxPerZone = Math.max(8, (int) Math.ceil(items.size() * 0.55));
        for (String z : zoneNames) {
            List<ItemSpec> b = buckets.get(z);
            while (b.size() > maxPerZone) {
                String smallest = zoneNames[0];
                for (String cand : zoneNames) {
                    if (buckets.get(cand).size() < buckets.get(smallest).size()) smallest = cand;
                }
                buckets.get(smallest).add(b.remove(b.size() - 1));
            }
        }

        Map<String, List<double[]>> zonePts = new HashMap<>();
        int nTot = items.size();
        double avgRadZ = 0.0;
        for (ItemSpec it : items) avgRadZ += it.footprintRadius;
        avgRadZ /= Math.max(1, nTot);
        double spotR = Math.min(0.060, avgRadZ);
        int gridSide = Math.max(6, (int) Math.ceil(Math.sqrt(nTot) * 0.85));
        double stepNE = 0.72 / Math.max(5, gridSide - 1);

        List<double[]> nePts = new ArrayList<>();
        for (int row = 0; row < gridSide; row++) {
            for (int col = 0; col < gridSide; col++) {
                double u = 0.04 + col * stepNE + (row % 2 == 1 ? stepNE * 0.5 : 0.0);
                double v = -0.80 + row * stepNE;
                if (profile.isValidSpot(u, v, spotR, 0.006)) nePts.add(new double[] { u, v });
            }
        }
        nePts.sort(Comparator.comparingDouble(p -> Math.hypot(p[0] - 0.22, p[1] + 0.52)));
        zonePts.put("NE Orchard & Park", nePts);

        List<double[]> swPts = new ArrayList<>();
        int swRings = nTot > 60 ? 5 : 3;
        int swSteps = Math.max(14, gridSide * 2);
        for (int ri = 0; ri < swRings; ri++) {
            double ringR = 0.22 + (0.58 * ri) / Math.max(1, swRings - 1);
            for (int step = 0; step < swSteps; step++) {
                double theta = Math.PI * 0.52 + (Math.PI * 0.45) * (step / (double) Math.max(1, swSteps - 1));
                double u = -0.05 + ringR * Math.cos(theta);
                double v = 0.05 + ringR * Math.sin(theta);
                if (profile.isValidSpot(u, v, spotR, 0.006)) swPts.add(new double[] { u, v });
            }
        }
        zonePts.put("SW Moon Garden", swPts);

        List<double[]> nwPts = new ArrayList<>();
        int nwRings = nTot > 60 ? 5 : 3;
        int nwSteps = Math.max(16, gridSide * 2);
        for (int ri = 0; ri < nwRings; ri++) {
            double ringR = 0.30 + (0.48 * ri) / Math.max(1, nwRings - 1);
            for (int step = 0; step < nwSteps; step++) {
                double theta = Math.PI * 0.82 + (Math.PI * 0.84) * (step / (double) Math.max(1, nwSteps - 1));
                double u = profile.house.u + ringR * Math.cos(theta);
                double v = profile.house.v + ringR * Math.sin(theta);
                if (profile.isValidSpot(u, v, spotR, 0.006)) nwPts.add(new double[] { u, v });
            }
        }
        zonePts.put("NW Guardian Shrine", nwPts);

        List<double[]> sePts = new ArrayList<>();
        double stepSE = 0.74 / Math.max(5, gridSide - 1);
        for (int row = 0; row < gridSide; row++) {
            for (int col = 0; col < gridSide; col++) {
                double u = 0.06 + col * stepSE;
                double v = 0.06 + row * stepSE;
                if (profile.isValidSpot(u, v, spotR, 0.006)) sePts.add(new double[] { u, v });
            }
        }
        sePts.sort(Comparator.comparingDouble((double[] p) -> Math.abs(p[0] - p[1]))
                .thenComparingDouble(p -> p[0] + p[1]));
        zonePts.put("SE Lantern Walk", sePts);

        List<PatternSlot> slots = new ArrayList<>(items.size());
        int slotId = 0;
        for (int zIdx = 0; zIdx < zoneNames.length; zIdx++) {
            String zName = zoneNames[zIdx];
            List<double[]> pts = zonePts.get(zName);
            List<ItemSpec> zItems = buckets.get(zName);
            for (int j = 0; j < zItems.size(); j++) {
                ItemSpec it = zItems.get(j);
                double u, v;
                if (j < pts.size()) {
                    u = pts.get(j)[0];
                    v = pts.get(j)[1];
                } else {
                    double theta = (slotId + 1) * GOLDEN_ANGLE;
                    double[] uv = profile.clampToIsland(0.45 * Math.cos(theta), 0.45 * Math.sin(theta), it.footprintRadius, 0.008);
                    u = uv[0];
                    v = uv[1];
                }
                slots.add(new PatternSlot(
                        slotId++, u, v, u, v,
                        it.heightTier, it.category, it.colorFamily, zName, zIdx + 1, it.footprintRadius
                ));
            }
        }
        return slots;
    }

    public static List<double[]> relaxPositions(
            List<double[]> coords,
            List<double[]> anchors,
            double[] radii,
            IslandProfile profile,
            double margin,
            int maxIters) {
        int n = coords.size();
        if (n == 0) return Collections.emptyList();
        double[][] pts = new double[n][2];
        for (int i = 0; i < n; i++) {
            pts[i][0] = coords.get(i)[0];
            pts[i][1] = coords.get(i)[1];
        }
        double edgePad = Math.max(0.004, margin * 0.75);
        int effIters = Math.max(maxIters, Math.min(720, 320 + n * 2));
        int springCutoff = (int) (effIters * 0.55);
        CircleObstacle[] obstacles = new CircleObstacle[] { profile.house, profile.stash };
        double maxR = 0.0;
        for (int i = 0; i < n; i++) {
            if (radii[i] > maxR) maxR = radii[i];
        }
        boolean useGrid = n >= 40;
        double invCell = useGrid ? 1.0 / Math.max(0.05, 2.0 * maxR + margin) : 0.0;
        final int[][] fwdOffsets = new int[][] { { 1, 0 }, { -1, 1 }, { 0, 1 }, { 1, 1 } };
        double[] anchorU = new double[n];
        double[] anchorV = new double[n];
        for (int i = 0; i < n; i++) {
            anchorU[i] = anchors.get(i)[0];
            anchorV[i] = anchors.get(i)[1];
        }

        for (int it = 0; it < effIters; it++) {
            double spring = (it < springCutoff) ? 0.14 * (1.0 - (double) it / springCutoff) : 0.0;
            double maxViolation = 0.0;

            if (spring > 0.0) {
                for (int i = 0; i < n; i++) {
                    pts[i][0] += (anchorU[i] - pts[i][0]) * spring;
                    pts[i][1] += (anchorV[i] - pts[i][1]) * spring;
                }
            }

            if (useGrid) {
                Map<Long, List<Integer>> grid = new HashMap<>(n * 2);
                for (int i = 0; i < n; i++) {
                    int gx = (int) Math.floor(pts[i][0] * invCell);
                    int gy = (int) Math.floor(pts[i][1] * invCell);
                    long key = (((long) gx) << 32) ^ (gy & 0xFFFFFFFFL);
                    List<Integer> cell = grid.get(key);
                    if (cell == null) {
                        cell = new ArrayList<>(4);
                        grid.put(key, cell);
                    }
                    cell.add(i);
                }
                for (Map.Entry<Long, List<Integer>> entry : grid.entrySet()) {
                    long key = entry.getKey();
                    int gx = (int) (key >> 32);
                    int gy = (int) key;
                    List<Integer> cell = entry.getValue();
                    int clen = cell.size();
                    for (int aIdx = 0; aIdx < clen; aIdx++) {
                        int i = cell.get(aIdx);
                        double ri = radii[i];
                        for (int bIdx = aIdx + 1; bIdx < clen; bIdx++) {
                            int j = cell.get(bIdx);
                            double dx = pts[j][0] - pts[i][0];
                            double dy = pts[j][1] - pts[i][1];
                            double minD = ri + radii[j] + margin;
                            double dSq = dx * dx + dy * dy;
                            if (dSq < minD * minD) {
                                double d = Math.sqrt(dSq);
                                double overlap = minD - d;
                                if (overlap > maxViolation) maxViolation = overlap;
                                double ux, uy;
                                if (d < 1e-9) {
                                    double ang = ((i * 37 + j * 17 + it) % 360) * (Math.PI / 180.0);
                                    ux = Math.cos(ang);
                                    uy = Math.sin(ang);
                                } else {
                                    double invD = 1.0 / d;
                                    ux = dx * invD;
                                    uy = dy * invD;
                                }
                                double push = overlap * 0.54;
                                pts[i][0] -= ux * push;
                                pts[i][1] -= uy * push;
                                pts[j][0] += ux * push;
                                pts[j][1] += uy * push;
                            }
                        }
                    }
                    for (int[] off : fwdOffsets) {
                        long nbKey = (((long) (gx + off[0])) << 32) ^ ((gy + off[1]) & 0xFFFFFFFFL);
                        List<Integer> nb = grid.get(nbKey);
                        if (nb == null) continue;
                        int nlen = nb.size();
                        for (int aIdx = 0; aIdx < clen; aIdx++) {
                            int i = cell.get(aIdx);
                            double ri = radii[i];
                            for (int bIdx = 0; bIdx < nlen; bIdx++) {
                                int j = nb.get(bIdx);
                                double dx = pts[j][0] - pts[i][0];
                                double dy = pts[j][1] - pts[i][1];
                                double minD = ri + radii[j] + margin;
                                double dSq = dx * dx + dy * dy;
                                if (dSq < minD * minD) {
                                    double d = Math.sqrt(dSq);
                                    double overlap = minD - d;
                                    if (overlap > maxViolation) maxViolation = overlap;
                                    double ux, uy;
                                    if (d < 1e-9) {
                                        int lo = Math.min(i, j), hi = Math.max(i, j);
                                        double ang = ((lo * 37 + hi * 17 + it) % 360) * (Math.PI / 180.0);
                                        ux = Math.cos(ang);
                                        uy = Math.sin(ang);
                                    } else {
                                        double invD = 1.0 / d;
                                        ux = dx * invD;
                                        uy = dy * invD;
                                    }
                                    double push = overlap * 0.54;
                                    pts[i][0] -= ux * push;
                                    pts[i][1] -= uy * push;
                                    pts[j][0] += ux * push;
                                    pts[j][1] += uy * push;
                                }
                            }
                        }
                    }
                }
            } else {
                for (int i = 0; i < n; i++) {
                    double ri = radii[i];
                    for (int j = i + 1; j < n; j++) {
                        double dx = pts[j][0] - pts[i][0];
                        double dy = pts[j][1] - pts[i][1];
                        double minD = ri + radii[j] + margin;
                        double dSq = dx * dx + dy * dy;
                        if (dSq < minD * minD) {
                            double d = Math.sqrt(dSq);
                            double overlap = minD - d;
                            if (overlap > maxViolation) maxViolation = overlap;
                            double ux, uy;
                            if (d < 1e-9) {
                                double ang = ((i * 37 + j * 17 + it) % 360) * (Math.PI / 180.0);
                                ux = Math.cos(ang);
                                uy = Math.sin(ang);
                            } else {
                                double invD = 1.0 / d;
                                ux = dx * invD;
                                uy = dy * invD;
                            }
                            double push = overlap * 0.54;
                            pts[i][0] -= ux * push;
                            pts[i][1] -= uy * push;
                            pts[j][0] += ux * push;
                            pts[j][1] += uy * push;
                        }
                    }
                }
            }

            for (int i = 0; i < n; i++) {
                double ri = radii[i];
                for (CircleObstacle obs : obstacles) {
                    double dx = pts[i][0] - obs.u;
                    double dy = pts[i][1] - obs.v;
                    double minD = obs.effectiveR() + ri + margin;
                    double dSq = dx * dx + dy * dy;
                    if (dSq < minD * minD) {
                        double d = Math.sqrt(dSq);
                        double overlap = minD - d;
                        if (overlap > maxViolation) maxViolation = overlap;
                        double ux, uy;
                        if (d < 1e-9) {
                            double ang = (i * GOLDEN_ANGLE) % (2.0 * Math.PI);
                            ux = Math.cos(ang);
                            uy = Math.sin(ang);
                        } else {
                            double invD = 1.0 / d;
                            ux = dx * invD;
                            uy = dy * invD;
                        }
                        pts[i][0] = obs.u + ux * (minD + 0.001);
                        pts[i][1] = obs.v + uy * (minD + 0.001);
                    }
                }

                double[] clamped = profile.clampToIsland(pts[i][0], pts[i][1], ri, edgePad);
                if (Math.abs(clamped[0] - pts[i][0]) > 1e-9 || Math.abs(clamped[1] - pts[i][1]) > 1e-9) {
                    maxViolation = Math.max(maxViolation, Math.hypot(clamped[0] - pts[i][0], clamped[1] - pts[i][1]));
                    pts[i][0] = clamped[0];
                    pts[i][1] = clamped[1];
                }
            }

            if (maxViolation < 1e-5 && spring == 0.0) break;
        }

        List<double[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add(new double[] { pts[i][0], pts[i][1] });
        return out;
    }

    public static double computeDensityScale(List<ItemSpec> items) {
        if (items == null || items.isEmpty()) return 1.0;
        double pureArea = 0.0;
        for (ItemSpec it : items) {
            double r = Math.max(0.015, it.footprintRadius);
            pureArea += Math.PI * r * r;
        }
        if (items.size() <= 36 && pureArea <= 0.55) return 1.0;
        if (pureArea <= 0.38) return 1.0;
        return Math.max(0.14, Math.min(1.0, Math.sqrt(0.38 / pureArea)));
    }

    private static String buildPatternCacheKey(
            List<ItemSpec> items, String pattern, IslandProfile profile, int symmetry, String normPlane) {
        StringBuilder sb = new StringBuilder(items.size() * 24 + 96);
        sb.append(pattern).append('|').append(symmetry).append('|').append(normPlane).append('|')
                .append(profile.width).append('x').append(profile.height).append('|')
                .append(Math.round(profile.cx * 10)).append(',').append(Math.round(profile.cy * 10)).append(',')
                .append(Math.round(profile.sx * 10)).append(',').append(Math.round(profile.sy * 10)).append('|')
                .append(Math.round(profile.islandRadius * 10000)).append(',')
                .append(Math.round(profile.islandExponent * 1000)).append('|')
                .append(Math.round(profile.house.u * 10000)).append(',').append(Math.round(profile.house.v * 10000)).append(',')
                .append(Math.round(profile.house.effectiveR() * 10000)).append('|')
                .append(Math.round(profile.stash.u * 10000)).append(',').append(Math.round(profile.stash.v * 10000)).append(',')
                .append(Math.round(profile.stash.effectiveR() * 10000)).append('|');
        for (ItemSpec it : items) {
            sb.append(it.id).append(':')
                    .append(Math.round(it.footprintRadius * 10000)).append(':')
                    .append(it.heightTier).append(':')
                    .append(it.category).append(':')
                    .append(it.colorFamily).append(';');
        }
        return sb.toString();
    }

    private static List<PatternSlot> cloneSlots(List<PatternSlot> src) {
        List<PatternSlot> copy = new ArrayList<>(src.size());
        for (PatternSlot s : src) {
            copy.add(new PatternSlot(
                    s.slotId, s.u, s.v, s.anchorU, s.anchorV,
                    s.expectedTier, s.expectedCategory, s.expectedColor,
                    s.zoneLabel, s.ringOrArm, s.rHint
            ));
        }
        return copy;
    }

    public static List<PatternSlot> generatePatternSlots(
            List<ItemSpec> items, String pattern, IslandProfile profile, int symmetry, String plane) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        String normPlane = "screen".equals(plane) ? "screen" : "island";
        String cacheKey = buildPatternCacheKey(items, pattern, profile, symmetry, normPlane);
        synchronized (FroggyCore.class) {
            List<PatternSlot> cached = PATTERN_CACHE.get(cacheKey);
            if (cached != null) {
                patternCacheHits++;
                return cloneSlots(cached);
            }
            patternCacheMisses++;
        }

        List<PatternSlot> slots;
        switch (pattern) {
            case "concentric":
                slots = generateConcentric(items, profile, symmetry, normPlane);
                break;
            case "phyllotaxis":
                slots = generatePhyllotaxis(items, profile, symmetry, normPlane);
                break;
            case "hex-lattice":
                slots = generateHexLattice(items, profile, symmetry, normPlane);
                break;
            case "diamond-grid":
                slots = generateDiamondGrid(items, profile, symmetry, normPlane);
                break;
            case "star-rose":
                slots = generateStarRose(items, profile, symmetry, normPlane);
                break;
            case "heart":
                slots = generateHeart(items, profile, symmetry, normPlane);
                break;
            case "themed-zones":
                slots = generateThemedZones(items, profile, symmetry, normPlane);
                break;
            default:
                throw new IllegalArgumentException("Unknown pattern: " + pattern);
        }

        int n = slots.size();
        List<double[]> coords = new ArrayList<>(n);
        List<double[]> anchors = new ArrayList<>(n);
        double[] radii = new double[n];
        for (int i = 0; i < n; i++) {
            PatternSlot s = slots.get(i);
            coords.add(new double[] { s.u, s.v });
            anchors.add(new double[] { s.anchorU, s.anchorV });
            radii[i] = s.rHint;
        }
        double dScale = computeDensityScale(items);
        double relaxMargin = Math.max(0.003, 0.012 * dScale);
        int relaxIters = Math.min(720, Math.max(420, 300 + n * 2));
        List<double[]> relaxed = relaxPositions(coords, anchors, radii, profile, relaxMargin, relaxIters);
        for (int i = 0; i < n; i++) {
            slots.get(i).u = relaxed.get(i)[0];
            slots.get(i).v = relaxed.get(i)[1];
        }
        synchronized (FroggyCore.class) {
            PATTERN_CACHE.put(cacheKey, cloneSlots(slots));
        }
        return slots;
    }

    // -------------------------------------------------------------------------
    // Exact O(N^3) Hungarian / Kuhn-Munkres Minimum-Cost Assignment
    // -------------------------------------------------------------------------

    public static final class HungarianResult {
        public final int[] assignment;
        public final double totalCost;

        public HungarianResult(int[] assignment, double totalCost) {
            this.assignment = assignment;
            this.totalCost = totalCost;
        }
    }

    public static HungarianResult hungarianMinCost(double[][] costMatrix) {
        int nRows = costMatrix.length;
        if (nRows == 0) return new HungarianResult(new int[0], 0.0);
        int nCols = costMatrix[0].length;
        if (nCols == 0) return new HungarianResult(new int[0], 0.0);

        boolean transposed = false;
        double[][] mat;
        if (nRows > nCols) {
            mat = new double[nCols][nRows];
            for (int r = 0; r < nRows; r++) {
                for (int c = 0; c < nCols; c++) {
                    mat[c][r] = costMatrix[r][c];
                }
            }
            int tmp = nRows;
            nRows = nCols;
            nCols = tmp;
            transposed = true;
        } else {
            mat = new double[nRows][nCols];
            for (int r = 0; r < nRows; r++) {
                System.arraycopy(costMatrix[r], 0, mat[r], 0, nCols);
            }
        }

        double minVal = Double.POSITIVE_INFINITY;
        for (int r = 0; r < nRows; r++) {
            for (int c = 0; c < nCols; c++) {
                if (mat[r][c] < minVal) minVal = mat[r][c];
            }
        }
        double shift = minVal < 0.0 ? -minVal : 0.0;

        double[] u = new double[nRows + 1];
        double[] v = new double[nCols + 1];
        int[] p = new int[nCols + 1];
        int[] way = new int[nCols + 1];
        final double eps = 1e-9;

        for (int i = 1; i <= nRows; i++) {
            p[0] = i;
            int j0 = 0;
            double[] minv = new double[nCols + 1];
            Arrays.fill(minv, Double.POSITIVE_INFINITY);
            boolean[] used = new boolean[nCols + 1];

            while (true) {
                used[j0] = true;
                int i0 = p[j0];
                double delta = Double.POSITIVE_INFINITY;
                int j1 = 0;
                double[] rowI0 = mat[i0 - 1];
                for (int j = 1; j <= nCols; j++) {
                    if (!used[j]) {
                        double cur = (rowI0[j - 1] + shift) - u[i0] - v[j];
                        if (cur + eps < minv[j]) {
                            minv[j] = cur;
                            way[j] = j0;
                        }
                        if (minv[j] + eps < delta) {
                            delta = minv[j];
                            j1 = j;
                        }
                    }
                }
                if (Math.abs(delta) > eps) {
                    for (int j = 0; j <= nCols; j++) {
                        if (used[j]) {
                            u[p[j]] += delta;
                            v[j] -= delta;
                        } else {
                            minv[j] -= delta;
                        }
                    }
                }
                j0 = j1;
                if (p[j0] == 0) break;
            }
            while (true) {
                int j1 = way[j0];
                p[j0] = p[j1];
                j0 = j1;
                if (j0 == 0) break;
            }
        }

        if (!transposed) {
            int[] rowToCol = new int[nRows];
            Arrays.fill(rowToCol, -1);
            for (int j = 1; j <= nCols; j++) {
                if (p[j] > 0) rowToCol[p[j] - 1] = j - 1;
            }
            double total = 0.0;
            for (int r = 0; r < nRows; r++) total += costMatrix[r][rowToCol[r]];
            return new HungarianResult(rowToCol, total);
        } else {
            int origRows = nCols;
            int[] rowToCol = new int[origRows];
            Arrays.fill(rowToCol, -1);
            for (int j = 1; j <= nCols; j++) {
                if (p[j] > 0) rowToCol[j - 1] = p[j] - 1;
            }
            double total = 0.0;
            for (int r = 0; r < origRows; r++) {
                if (rowToCol[r] != -1) total += costMatrix[r][rowToCol[r]];
            }
            return new HungarianResult(rowToCol, total);
        }
    }

    // -------------------------------------------------------------------------
    // Stash-Hazard Waypoint Routing & Seed-Safe Move Sequencer
    // -------------------------------------------------------------------------

    public static double pointToSegmentDistance(
            double px, double py, double ax, double ay, double bx, double by) {
        double vx = bx - ax;
        double vy = by - ay;
        double segLenSq = vx * vx + vy * vy;
        if (segLenSq < 1e-12) return Math.hypot(px - ax, py - ay);
        double t = Math.max(0.0, Math.min(1.0, ((px - ax) * vx + (py - ay) * vy) / segLenSq));
        double cx = ax + t * vx;
        double cy = ay + t * vy;
        return Math.hypot(px - cx, py - cy);
    }

    private static double pathMinClearance(List<double[]> path, double su, double sv) {
        double best = Double.POSITIVE_INFINITY;
        for (int k = 0; k < path.size() - 1; k++) {
            double d = pointToSegmentDistance(su, sv, path.get(k)[0], path.get(k)[1], path.get(k + 1)[0], path.get(k + 1)[1]);
            if (d < best) best = d;
        }
        return best;
    }

    private static double pathLength(List<double[]> path) {
        double sum = 0.0;
        for (int k = 0; k < path.size() - 1; k++) {
            sum += Math.hypot(path.get(k + 1)[0] - path.get(k)[0], path.get(k + 1)[1] - path.get(k)[1]);
        }
        return sum;
    }

    public static final class StashRoute {
        public final List<double[]> waypointsIsland;
        public final boolean detoured;

        public StashRoute(List<double[]> waypointsIsland, boolean detoured) {
            this.waypointsIsland = waypointsIsland;
            this.detoured = detoured;
        }
    }

    private static StashRoute cloneRoute(StashRoute r, double[] pStart, double[] pEnd) {
        List<double[]> pts = new ArrayList<>(r.waypointsIsland.size());
        pts.add(pStart);
        for (int k = 1; k < r.waypointsIsland.size() - 1; k++) {
            double[] wp = r.waypointsIsland.get(k);
            pts.add(new double[] { wp[0], wp[1] });
        }
        pts.add(pEnd);
        return new StashRoute(pts, r.detoured);
    }

    public static StashRoute routeAroundStash(
            double[] pStart, double[] pEnd, double rItem, IslandProfile profile) {
        double su = profile.stash.u;
        double sv = profile.stash.v;
        double safeR = profile.stash.effectiveR() + rItem + 0.015;

        double d0 = pointToSegmentDistance(su, sv, pStart[0], pStart[1], pEnd[0], pEnd[1]);
        if (d0 >= safeR) {
            return new StashRoute(Arrays.asList(pStart, pEnd), false);
        }

        String routeKey = Math.round(pStart[0] * 10000) + "," + Math.round(pStart[1] * 10000) + ">"
                + Math.round(pEnd[0] * 10000) + "," + Math.round(pEnd[1] * 10000) + "|"
                + Math.round(rItem * 10000) + "|"
                + Math.round(su * 10000) + "," + Math.round(sv * 10000) + "," + Math.round(profile.stash.effectiveR() * 10000)
                + "|" + Math.round(profile.house.u * 10000) + "," + Math.round(profile.house.v * 10000) + "," + Math.round(profile.house.effectiveR() * 10000)
                + "|" + Math.round(profile.islandRadius * 10000) + "," + Math.round(profile.islandExponent * 1000)
                + "|" + profile.width + "x" + profile.height;
        synchronized (FroggyCore.class) {
            StashRoute cached = ROUTE_CACHE.get(routeKey);
            if (cached != null) {
                routeCacheHits++;
                return cloneRoute(cached, pStart, pEnd);
            }
            routeCacheMisses++;
        }

        double dx = pEnd[0] - pStart[0];
        double dy = pEnd[1] - pStart[1];
        double segLen = Math.hypot(dx, dy);
        if (segLen < 1e-6) {
            return new StashRoute(Arrays.asList(pStart, pEnd), false);
        }
        double nx = -dy / segLen;
        double ny = dx / segLen;

        // 1. Clean 1-waypoint perpendicular dogleg on both sides of Stash
        List<double[]> bestPath = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (double offset : new double[] { safeR + 0.055, safeR + 0.11, safeR + 0.18 }) {
            for (double sign : new double[] { 1.0, -1.0 }) {
                double[] wp = profile.clampToIsland(su + sign * nx * offset, sv + sign * ny * offset, rItem, 0.01);
                List<double[]> cand = Arrays.asList(pStart, wp, pEnd);
                if (pathMinClearance(cand, su, sv) >= safeR) {
                    double housePen = profile.houseClearance(wp[0], wp[1], rItem) >= 0.0 ? 0.0 : 0.4;
                    double score = pathLength(cand) + housePen;
                    if (score < bestScore) {
                        bestScore = score;
                        bestPath = cand;
                    }
                }
            }
            if (bestPath != null) {
                StashRoute res = new StashRoute(bestPath, true);
                synchronized (FroggyCore.class) {
                    ROUTE_CACHE.put(routeKey, cloneRoute(res, new double[] { pStart[0], pStart[1] }, new double[] { pEnd[0], pEnd[1] }));
                }
                return res;
            }
        }

        // 2. Guaranteed-clear multi-waypoint circular tangent arc around Stash (steps <= 28 deg)
        double angA = Math.atan2(pStart[1] - sv, pStart[0] - su);
        double angB = Math.atan2(pEnd[1] - sv, pEnd[0] - su);
        double arcR = (safeR + 0.014) / Math.cos(Math.toRadians(14.0));
        double distA = Math.hypot(pStart[0] - su, pStart[1] - sv);
        double distB = Math.hypot(pEnd[0] - su, pEnd[1] - sv);
        double endpointFloor = Math.min(safeR, Math.min(distA, distB)) - 1e-6;

        List<double[]> bestArc = null;
        double bestArcScore = Double.POSITIVE_INFINITY;
        for (double direction : new double[] { 1.0, -1.0 }) {
            double diff = ((angB - angA) % (2.0 * Math.PI) + 2.0 * Math.PI) % (2.0 * Math.PI);
            if (direction < 0) diff -= 2.0 * Math.PI;
            int nSteps = Math.max(2, (int) Math.ceil(Math.abs(diff) / Math.toRadians(28.0)));

            List<double[]> path = new ArrayList<>();
            path.add(pStart);
            if (distA < arcR + 0.01) {
                path.add(new double[] { su + arcR * Math.cos(angA), sv + arcR * Math.sin(angA) });
            }
            for (int s = 1; s < nSteps; s++) {
                double th = angA + diff * ((double) s / nSteps);
                path.add(new double[] { su + arcR * Math.cos(th), sv + arcR * Math.sin(th) });
            }
            if (distB < arcR + 0.01) {
                path.add(new double[] { su + arcR * Math.cos(angB), sv + arcR * Math.sin(angB) });
            }
            path.add(pEnd);

            List<double[]> pruned = new ArrayList<>();
            pruned.add(path.get(0));
            int idx = 0;
            while (idx < path.size() - 1) {
                int nxt = path.size() - 1;
                while (nxt > idx + 1) {
                    double segD = pointToSegmentDistance(
                            su, sv, path.get(idx)[0], path.get(idx)[1], path.get(nxt)[0], path.get(nxt)[1]);
                    if (segD >= endpointFloor) break;
                    nxt--;
                }
                pruned.add(path.get(nxt));
                idx = nxt;
            }

            double oobPen = 0.0;
            double centerBias = 0.0;
            for (int k = 1; k < pruned.size() - 1; k++) {
                double[] wp = pruned.get(k);
                double sx = profile.islandToScreen(wp[0], wp[1])[0];
                if (sx < 25.0 || sx > profile.width - 25.0) oobPen += 1.5;
                centerBias += Math.hypot(wp[0], wp[1]) * 0.25;
            }
            double score = oobPen + pathLength(pruned) + centerBias;
            if (score < bestArcScore) {
                bestArcScore = score;
                bestArc = pruned;
            }
        }
        StashRoute arcRes = new StashRoute(bestArc != null ? bestArc : Arrays.asList(pStart, pEnd), true);
        synchronized (FroggyCore.class) {
            ROUTE_CACHE.put(routeKey, cloneRoute(arcRes, new double[] { pStart[0], pStart[1] }, new double[] { pEnd[0], pEnd[1] }));
        }
        return arcRes;
    }

    private static double[] findStagingSpot(
            int moverIdx, double moverR,
            double[][] livePos, double[] radii,
            List<double[]> avoidTargets, IslandProfile profile, double margin) {
        double ou = livePos[moverIdx][0];
        double ov = livePos[moverIdx][1];

        List<double[]> candidates = new ArrayList<>();
        for (double rad : new double[] { 0.14, 0.22, 0.32, 0.44, 0.58 }) {
            for (int s = 0; s < 24; s++) {
                double th = 2.0 * Math.PI * s / 24.0;
                candidates.add(new double[] { ou + rad * Math.cos(th), ov + rad * Math.sin(th) });
            }
        }
        double gridStep = Math.min(0.065, Math.max(0.024, moverR * 1.10));
        int gSpan = (int) Math.ceil(0.90 / gridStep);
        for (int gi = -gSpan; gi <= gSpan; gi++) {
            for (int gj = -gSpan; gj <= gSpan; gj++) {
                candidates.add(new double[] { gi * gridStep, gj * gridStep });
            }
        }
        for (double rimR : new double[] { 0.87, 0.90 }) {
            for (int s = 0; s < 64; s++) {
                double th = 2.0 * Math.PI * s / 64.0;
                candidates.add(new double[] { rimR * Math.cos(th), rimR * Math.sin(th) });
            }
        }

        // Pre-filter valid candidates once instead of re-evaluating superellipseNorm in all 6 passes
        List<double[]> validCands = new ArrayList<>(candidates.size() / 2);
        for (double[] cand : candidates) {
            double u = cand[0], v = cand[1];
            if (profile.isValidSpot(u, v, moverR, 0.001)) {
                double inDrawerFlag = profile.inBottomDrawerZone(u, v) ? 1.0 : 0.0;
                double stashD = profile.stashClearance(u, v, moverR);
                double origD = Math.hypot(u - ou, v - ov);
                validCands.add(new double[] { u, v, inDrawerFlag, stashD, origD });
            }
        }

        double[][] passes = new double[][] {
                { 1, 1, margin },
                { 1, 0, margin },
                { 0, 1, margin },
                { 0, 0, Math.min(0.004, margin) },
                { 0, 0, 0.001 },
                { 0, 0, 0.0 }
        };

        for (double[] pass : passes) {
            boolean checkTargets = pass[0] > 0.5;
            boolean checkDrawer = pass[1] > 0.5;
            double pad = pass[2];
            double reqMargin = Math.min(0.004, Math.max(0.001, pad));
            double[] bestPt = null;
            double bestScore = Double.POSITIVE_INFINITY;

            for (double[] vc : validCands) {
                double u = vc[0], v = vc[1];
                if (checkDrawer && vc[2] > 0.5) continue;
                if (reqMargin > 0.001 && !profile.isValidSpot(u, v, moverR, reqMargin)) continue;

                double score = vc[4] + (vc[3] < 0.08 ? 0.25 : 0.0);
                if (score >= bestScore) continue;

                boolean hitsLive = false;
                for (int j = 0; j < livePos.length; j++) {
                    if (j == moverIdx || livePos[j] == null) continue;
                    double dx = u - livePos[j][0];
                    double dy = v - livePos[j][1];
                    double lim = moverR + radii[j] + pad;
                    if (dx * dx + dy * dy < lim * lim) {
                        hitsLive = true;
                        break;
                    }
                }
                if (hitsLive) continue;

                if (checkTargets) {
                    boolean hitsTarget = false;
                    for (double[] av : avoidTargets) {
                        double dx = u - av[0];
                        double dy = v - av[1];
                        double lim = moverR + av[2] + pad;
                        if (dx * dx + dy * dy < lim * lim) {
                            hitsTarget = true;
                            break;
                        }
                    }
                    if (hitsTarget) continue;
                }

                bestScore = score;
                bestPt = new double[] { u, v };
            }
            if (bestPt != null) return bestPt;
        }

        // Pass 7 (Maximum-Clearance Non-Throwing Fallback): even on an ultra-cluttered 250-item island
        // with pre-existing overlaps, always pick the valid spot with maximum neighbor clearance.
        double[] bestFallback = null;
        double bestUtility = Double.NEGATIVE_INFINITY;
        double relaxR = Math.min(0.020, moverR * 0.6);
        for (double[] cand : candidates) {
            double u = cand[0], v = cand[1];
            if (!profile.isValidSpot(u, v, relaxR, 0.002)) continue;
            double minClearance = Double.POSITIVE_INFINITY;
            for (int j = 0; j < livePos.length; j++) {
                if (j == moverIdx || livePos[j] == null) continue;
                double cl = Math.hypot(u - livePos[j][0], v - livePos[j][1]) - (moverR + radii[j]);
                if (cl < minClearance) minClearance = cl;
            }
            if (minClearance == Double.POSITIVE_INFINITY) minClearance = 1.0;
            double utility = minClearance
                    - (profile.inBottomDrawerZone(u, v) ? 0.08 : 0.0)
                    - (profile.stashClearance(u, v, moverR) < 0.08 ? 0.06 : 0.0)
                    - 0.015 * Math.hypot(u - ou, v - ov);
            if (utility > bestUtility) {
                bestUtility = utility;
                bestFallback = cand;
            }
        }
        if (bestFallback != null) return bestFallback;
        return profile.clampToIsland(0.0, 0.32, Math.min(0.020, moverR), 0.005);
    }

    private static boolean targetIsClear(
            int i, double[][] targets, double[][] livePos, double[] radii, double liveMargin) {
        double tu = targets[i][0], tv = targets[i][1];
        double ri = radii[i];
        for (int j = 0; j < livePos.length; j++) {
            if (j == i || livePos[j] == null) continue;
            double dx = tu - livePos[j][0];
            double dy = tv - livePos[j][1];
            double lim = ri + radii[j] + liveMargin;
            if (dx * dx + dy * dy < lim * lim) {
                return false;
            }
        }
        return true;
    }

    private static List<Integer> blockersOf(
            int i, double[][] targets, double[][] livePos, double[] radii, double liveMargin) {
        double tu = targets[i][0], tv = targets[i][1];
        double ri = radii[i];
        List<Integer> res = new ArrayList<>();
        for (int j = 0; j < livePos.length; j++) {
            if (j == i || livePos[j] == null) continue;
            double dx = tu - livePos[j][0];
            double dy = tv - livePos[j][1];
            double lim = ri + radii[j] + liveMargin;
            if (dx * dx + dy * dy < lim * lim) {
                res.add(j);
            }
        }
        return res;
    }

    public static OptimizationPlan optimizeLayout(
            List<PlacedItem> placedItems,
            String pattern,
            IslandProfile profile,
            int symmetry,
            String plane) {
        if (placedItems == null || placedItems.isEmpty()) {
            throw new IllegalArgumentException("No ornamentals provided to optimize.");
        }
        long tStartNs = System.nanoTime();
        int routeHitsBefore = getRouteCacheHits();
        int patHitsBefore = getPatternCacheHits();
        int n = placedItems.size();
        List<ItemSpec> rawItems = new ArrayList<>(n);
        for (PlacedItem pi : placedItems) rawItems.add(pi.item);

        // Adaptive density scaling keeps 100-250+ items 100% collision-free with nursery slack
        double densityScale = computeDensityScale(rawItems);
        List<PlacedItem> workingItems = new ArrayList<>(n);
        List<ItemSpec> catItems = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            PlacedItem pi = placedItems.get(i);
            ItemSpec it = pi.item;
            if (densityScale < 0.999) {
                double scaledR = Math.max(0.015, it.footprintRadius * densityScale);
                ItemSpec scIt = new ItemSpec(it.id, it.name, it.category, it.weatherPool,
                        scaledR, it.heightTier, it.colorFamily, it.livingFlora);
                catItems.add(scIt);
                workingItems.add(new PlacedItem(pi.uid, scIt, pi.placed, pi.startU, pi.startV));
            } else {
                catItems.add(it);
                workingItems.add(pi);
            }
        }

        List<PatternSlot> slots = generatePatternSlots(catItems, pattern, profile, symmetry, plane);

        // Precompute slot screen coords & penalties once in O(N) instead of O(N^2)
        double[] slotSx = new double[n];
        double[] slotSy = new double[n];
        double[] slotDrawerPen = new double[n];
        int[] slotTiers = new int[n];
        String[] slotCats = new String[n];
        String[] slotCols = new String[n];
        double[] slotRHints = new double[n];
        for (int j = 0; j < n; j++) {
            PatternSlot sl = slots.get(j);
            double[] endScreen = profile.islandToScreen(sl.u, sl.v);
            slotSx[j] = endScreen[0];
            slotSy[j] = endScreen[1];
            slotDrawerPen[j] = (endScreen[1] >= profile.bottomDrawerY) ? 75.0 : 0.0;
            slotTiers[j] = sl.expectedTier;
            slotCats[j] = sl.expectedCategory;
            slotCols[j] = sl.expectedColor;
            slotRHints[j] = sl.rHint;
        }

        double[][] costMatrix = new double[n][n];
        double naiveDragPx = 0.0;
        for (int i = 0; i < n; i++) {
            PlacedItem pi = workingItems.get(i);
            ItemSpec it = pi.item;
            double[] startScreen = pi.placed
                    ? profile.islandToScreen(pi.startU, pi.startV)
                    : new double[] { profile.cx, profile.bottomDrawerY };
            double sxStart = startScreen[0], syStart = startScreen[1];
            double dragWeight = pi.placed ? 1.0 : 0.15;
            double[] row = costMatrix[i];
            for (int j = 0; j < n; j++) {
                double distPx = Math.hypot(slotSx[j] - sxStart, slotSy[j] - syStart);
                if (i == j && pi.placed) naiveDragPx += distPx;

                double tierPen = Math.abs(it.heightTier - slotTiers[j]) * 260.0;
                double catPen = it.category.equals(slotCats[j]) ? 0.0 : 190.0;
                double colorPen = it.colorFamily.equals(slotCols[j]) ? 0.0 : 55.0;
                double radPen = Math.abs(it.footprintRadius - slotRHints[j]) * 2200.0;
                row[j] = distPx * dragWeight + tierPen + catPen + colorPen + radPen + slotDrawerPen[j];
            }
        }

        HungarianResult hung = hungarianMinCost(costMatrix);
        int[] assign = hung.assignment;

        List<double[]> assignedCoords = new ArrayList<>(n);
        List<double[]> assignedAnchors = new ArrayList<>(n);
        double[] radii = new double[n];
        for (int i = 0; i < n; i++) {
            PatternSlot sl = slots.get(assign[i]);
            assignedCoords.add(new double[] { sl.u, sl.v });
            assignedAnchors.add(new double[] { sl.anchorU, sl.anchorV });
            radii[i] = workingItems.get(i).item.footprintRadius;
        }
        double relaxMargin = Math.max(0.003, 0.012 * densityScale);
        int relaxIters = Math.min(720, Math.max(420, 300 + n * 2));
        List<double[]> polished = relaxPositions(assignedCoords, assignedAnchors, radii, profile, relaxMargin, relaxIters);

        double[][] targets = new double[n][2];
        double[][] livePos = new double[n][];
        double optimizedDirectPx = 0.0;
        double minHouseCl = Double.POSITIVE_INFINITY;
        double minStashCl = Double.POSITIVE_INFINITY;
        double anchorDriftSum = 0.0;
        List<Double> finalRadii = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            PlacedItem pi = workingItems.get(i);
            targets[i][0] = polished.get(i)[0];
            targets[i][1] = polished.get(i)[1];
            finalRadii.add(radii[i]);
            double hCl = profile.houseClearance(targets[i][0], targets[i][1], radii[i]);
            if (hCl < minHouseCl) minHouseCl = hCl;
            double sCl = profile.stashClearance(targets[i][0], targets[i][1], radii[i]);
            if (sCl < minStashCl) minStashCl = sCl;
            double[] anc = assignedAnchors.get(i);
            anchorDriftSum += Math.hypot(targets[i][0] - anc[0], targets[i][1] - anc[1]);
            if (pi.placed) {
                livePos[i] = new double[] { pi.startU, pi.startV };
                double[] ss = profile.islandToScreen(pi.startU, pi.startV);
                double[] ts = profile.islandToScreen(targets[i][0], targets[i][1]);
                optimizedDirectPx += Math.hypot(ts[0] - ss[0], ts[1] - ss[1]);
            } else {
                livePos[i] = null;
            }
        }
        double meanDrift = anchorDriftSum / Math.max(1, n);
        double symmetryScore = Math.round(Math.max(0.0, Math.min(100.0, 100.0 * (1.0 - meanDrift / 0.25))) * 10.0) / 10.0;
        double minPairCl = Double.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                double cl = Math.hypot(targets[i][0] - targets[j][0], targets[i][1] - targets[j][1]) - (radii[i] + radii[j]);
                if (cl < minPairCl) minPairCl = cl;
            }
        }

        double liveMargin = Math.max(0.0015, 0.004 * densityScale);
        OptimizationPlan basePlan = sequenceMoves(workingItems, slots, assign, targets, livePos, radii, finalRadii, profile, naiveDragPx, optimizedDirectPx, liveMargin);
        double solveMs = (System.nanoTime() - tStartNs) / 1_000_000.0;
        return new OptimizationPlan(
                basePlan.moves, basePlan.noOps, basePlan.finalTargetsIsland, basePlan.finalRadii,
                basePlan.totalItems, basePlan.cyclesBroken, basePlan.stashDetours, basePlan.drawerPanWarnings,
                basePlan.totalDragPx, basePlan.dragSavedPct, basePlan.seedsReverted,
                solveMs, minPairCl, minHouseCl, minStashCl, symmetryScore, densityScale,
                getRouteCacheHits() - routeHitsBefore,
                getPatternCacheHits() - patHitsBefore
        );
    }

    /**
     * Deterministic multi-pattern latency, collision/clearance, and symmetry benchmark
     * mirroring the Python `froggy-geo-studio benchmark` CLI engine.
     */
    public static BenchmarkSummary runBenchmark(
            List<PlacedItem> items,
            String[] patterns,
            IslandProfile profile,
            int symmetry,
            String plane,
            int rounds,
            boolean coldEveryRound) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("Benchmark items must not be empty.");
        }
        if (profile == null) {
            throw new IllegalArgumentException("Benchmark profile must not be null.");
        }
        if (rounds < 1 || rounds > 50) {
            throw new IllegalArgumentException("rounds must be between 1 and 50.");
        }
        if (symmetry < 1 || symmetry > 24) {
            throw new IllegalArgumentException("symmetry must be between 1 and 24.");
        }
        if (!"island".equals(plane) && !"screen".equals(plane)) {
            throw new IllegalArgumentException("plane must be 'island' or 'screen'.");
        }

        Set<String> validSet = new HashSet<>(Arrays.asList(PATTERNS));
        String[] selected = (patterns == null || patterns.length == 0) ? PATTERNS : patterns;
        List<String> deduped = new ArrayList<>();
        for (String p : selected) {
            if (p == null || !validSet.contains(p)) {
                throw new IllegalArgumentException("Unknown pattern: " + p);
            }
            if (!deduped.contains(p)) deduped.add(p);
        }

        List<BenchmarkPatternResult> results = new ArrayList<>(deduped.size());
        boolean allOk = true;
        boolean deterministicAll = true;
        int totalCollisions = 0;
        int totalSeedsReverted = 0;
        double meanSum = 0.0;
        double symSum = 0.0;

        for (String pat : deduped) {
            clearCaches();
            double[] roundMs = new double[rounds];
            OptimizationPlan basePlan = null;
            boolean deterministic = true;

            for (int r = 0; r < rounds; r++) {
                if (coldEveryRound && r > 0) clearCaches();
                long t0 = System.nanoTime();
                OptimizationPlan plan = optimizeLayout(items, pat, profile, symmetry, plane);
                roundMs[r] = (System.nanoTime() - t0) / 1_000_000.0;
                if (basePlan == null) {
                    basePlan = plan;
                } else {
                    if (plan.moves.size() != basePlan.moves.size()
                            || plan.cyclesBroken != basePlan.cyclesBroken
                            || plan.stashDetours != basePlan.stashDetours
                            || plan.seedsReverted != basePlan.seedsReverted
                            || plan.finalTargetsIsland.size() != basePlan.finalTargetsIsland.size()) {
                        deterministic = false;
                    } else {
                        for (int i = 0; i < plan.finalTargetsIsland.size(); i++) {
                            double[] a = plan.finalTargetsIsland.get(i);
                            double[] b = basePlan.finalTargetsIsland.get(i);
                            if (Math.abs(a[0] - b[0]) > 1e-6 || Math.abs(a[1] - b[1]) > 1e-6) {
                                deterministic = false;
                                break;
                            }
                        }
                    }
                }
            }

            int collisions = 0;
            int n = basePlan.finalTargetsIsland.size();
            boolean insideOk = true;
            for (int i = 0; i < n; i++) {
                double u = basePlan.finalTargetsIsland.get(i)[0];
                double v = basePlan.finalTargetsIsland.get(i)[1];
                double ri = basePlan.finalRadii.get(i);
                if (profile.superellipseNorm(u, v) > profile.islandRadius - ri + 2e-3) {
                    insideOk = false;
                }
                for (int j = i + 1; j < n; j++) {
                    double u2 = basePlan.finalTargetsIsland.get(j)[0];
                    double v2 = basePlan.finalTargetsIsland.get(j)[1];
                    double rj = basePlan.finalRadii.get(j);
                    if (Math.hypot(u - u2, v - v2) + 1e-3 < ri + rj) {
                        collisions++;
                    }
                }
            }

            double[] sorted = Arrays.copyOf(roundMs, rounds);
            Arrays.sort(sorted);
            double sum = 0.0;
            for (double v : roundMs) sum += v;
            double mean = sum / rounds;
            double median = (rounds % 2 == 1)
                    ? sorted[rounds / 2]
                    : 0.5 * (sorted[rounds / 2 - 1] + sorted[rounds / 2]);
            double coldMs = roundMs[0];
            double warmMean = Double.NaN;
            if (!coldEveryRound && rounds > 1) {
                double wSum = 0.0;
                for (int r = 1; r < rounds; r++) wSum += roundMs[r];
                warmMean = wSum / (rounds - 1);
            }

            boolean patOk = basePlan.seedsReverted == 0
                    && collisions == 0
                    && insideOk
                    && deterministic
                    && (Double.isInfinite(basePlan.minPairwiseClearance) || basePlan.minPairwiseClearance >= -0.001)
                    && (Double.isInfinite(basePlan.minHouseClearance) || basePlan.minHouseClearance >= -0.001)
                    && (Double.isInfinite(basePlan.minStashClearance) || basePlan.minStashClearance >= -0.001);

            if (!patOk) allOk = false;
            if (!deterministic) deterministicAll = false;
            totalCollisions += collisions;
            totalSeedsReverted += basePlan.seedsReverted;
            meanSum += mean;
            symSum += basePlan.symmetryScore;

            results.add(new BenchmarkPatternResult(
                    pat, patOk, deterministic, rounds,
                    coldMs, warmMean, sorted[0], median, mean, sorted[rounds - 1],
                    basePlan.moves.size(), basePlan.cyclesBroken, basePlan.stashDetours,
                    basePlan.seedsReverted, collisions,
                    basePlan.minPairwiseClearance, basePlan.minHouseClearance, basePlan.minStashClearance,
                    basePlan.symmetryScore
            ));
        }

        return new BenchmarkSummary(
                ENGINE_VERSION,
                allOk,
                deterministicAll,
                totalCollisions,
                totalSeedsReverted,
                meanSum / results.size(),
                symSum / results.size(),
                results
        );
    }

    /**
     * Plans collision-free geometric pattern continuation slots for extra multi-page drawer waves
     * without disturbing any already-arranged island ornamentals.
     * Each returned double[5] holds { screenX, screenY, u, v, effectiveRadius }.
     */
    public static List<double[]> planContinuationWaveSlots(
            List<double[]> fixedIsland,
            List<Double> fixedRadii,
            int addCount,
            String pattern,
            IslandProfile profile,
            int symmetry,
            String plane) {
        if (addCount <= 0) return Collections.emptyList();
        int existing = fixedIsland != null ? fixedIsland.size() : 0;
        int total = existing + addCount;
        List<ItemSpec> dummy = new ArrayList<>(total);
        for (int i = 0; i < existing; i++) {
            double r = (fixedRadii != null && i < fixedRadii.size()) ? fixedRadii.get(i) : 0.045;
            dummy.add(syntheticVisionItem(i + 1, "emerald", r, true));
        }
        for (int i = 0; i < addCount; i++) {
            dummy.add(syntheticVisionItem(existing + i + 1, "gold", 0.055, false));
        }
        double dScale = computeDensityScale(dummy);
        List<ItemSpec> scaledDummy = new ArrayList<>(total);
        for (ItemSpec it : dummy) {
            double sr = dScale < 0.999 ? Math.max(0.015, it.footprintRadius * dScale) : it.footprintRadius;
            scaledDummy.add(new ItemSpec(it.id, it.name, it.category, it.weatherPool, sr, it.heightTier, it.colorFamily, true));
        }

        List<PatternSlot> allSlots = generatePatternSlots(scaledDummy, pattern, profile, symmetry, plane);
        boolean[] taken = new boolean[allSlots.size()];
        for (int f = 0; f < existing; f++) {
            double fu = fixedIsland.get(f)[0], fv = fixedIsland.get(f)[1];
            int bestIdx = -1;
            double bestD = Double.POSITIVE_INFINITY;
            for (int s = 0; s < allSlots.size(); s++) {
                if (taken[s]) continue;
                double d = Math.hypot(allSlots.get(s).u - fu, allSlots.get(s).v - fv);
                if (d < bestD) {
                    bestD = d;
                    bestIdx = s;
                }
            }
            if (bestIdx >= 0) taken[bestIdx] = true;
        }

        double[][] newPts = new double[addCount][2];
        double[] newR = new double[addCount];
        int filled = 0;
        for (int s = 0; s < allSlots.size() && filled < addCount; s++) {
            if (!taken[s]) {
                newPts[filled][0] = allSlots.get(s).u;
                newPts[filled][1] = allSlots.get(s).v;
                newR[filled] = Math.max(0.015, 0.050 * dScale);
                filled++;
            }
        }
        while (filled < addCount) {
            double th = (existing + filled + 1) * GOLDEN_ANGLE;
            double[] cl = profile.clampToIsland(0.75 * Math.cos(th), 0.75 * Math.sin(th), 0.03, 0.006);
            newPts[filled][0] = cl[0];
            newPts[filled][1] = cl[1];
            newR[filled] = Math.max(0.015, 0.050 * dScale);
            filled++;
        }

        // Relax ONLY the new wave coordinates against immovable fixedIsland, House, Stash, & each other
        double margin = Math.max(0.0025, 0.009 * dScale);
        double edgePad = Math.max(0.004, margin);
        CircleObstacle[] obstacles = new CircleObstacle[] { profile.house, profile.stash };
        for (int it = 0; it < 260; it++) {
            for (int i = 0; i < addCount; i++) {
                // Push away from fixed existing items
                for (int f = 0; f < existing; f++) {
                    double fu = fixedIsland.get(f)[0], fv = fixedIsland.get(f)[1];
                    double fr = (fixedRadii != null && f < fixedRadii.size()) ? Math.min(fixedRadii.get(f), newR[i] * 1.35) : newR[i];
                    double dx = newPts[i][0] - fu;
                    double dy = newPts[i][1] - fv;
                    double d = Math.hypot(dx, dy);
                    double minD = newR[i] + fr + margin;
                    if (d < minD) {
                        double ux = d < 1e-9 ? Math.cos((i + f) * GOLDEN_ANGLE) : dx / d;
                        double uy = d < 1e-9 ? Math.sin((i + f) * GOLDEN_ANGLE) : dy / d;
                        newPts[i][0] = fu + ux * (minD + 0.001);
                        newPts[i][1] = fv + uy * (minD + 0.001);
                    }
                }
                // Push away from sibling new items
                for (int j = i + 1; j < addCount; j++) {
                    double dx = newPts[j][0] - newPts[i][0];
                    double dy = newPts[j][1] - newPts[i][1];
                    double d = Math.hypot(dx, dy);
                    double minD = newR[i] + newR[j] + margin;
                    if (d < minD) {
                        double ux = d < 1e-9 ? Math.cos((i * 19 + j) * 0.5) : dx / d;
                        double uy = d < 1e-9 ? Math.sin((i * 19 + j) * 0.5) : dy / d;
                        double push = (minD - d) * 0.54;
                        newPts[i][0] -= ux * push;
                        newPts[i][1] -= uy * push;
                        newPts[j][0] += ux * push;
                        newPts[j][1] += uy * push;
                    }
                }
                for (CircleObstacle obs : obstacles) {
                    double dx = newPts[i][0] - obs.u;
                    double dy = newPts[i][1] - obs.v;
                    double d = Math.hypot(dx, dy);
                    double minD = obs.effectiveR() + newR[i] + margin;
                    if (d < minD) {
                        double ux = d < 1e-9 ? Math.cos(i * GOLDEN_ANGLE) : dx / d;
                        double uy = d < 1e-9 ? Math.sin(i * GOLDEN_ANGLE) : dy / d;
                        newPts[i][0] = obs.u + ux * (minD + 0.001);
                        newPts[i][1] = obs.v + uy * (minD + 0.001);
                    }
                }
                double[] cl = profile.clampToIsland(newPts[i][0], newPts[i][1], newR[i], edgePad);
                newPts[i][0] = cl[0];
                newPts[i][1] = cl[1];
            }
        }

        List<double[]> out = new ArrayList<>(addCount);
        for (int i = 0; i < addCount; i++) {
            double[] sc = profile.islandToScreen(newPts[i][0], newPts[i][1]);
            double safeY = Math.min(sc[1], profile.bottomDrawerY - 38.0);
            out.add(new double[] { sc[0], safeY, newPts[i][0], newPts[i][1], newR[i] });
        }
        return out;
    }

    public static OptimizationPlan sequenceMovesDirect(
            List<PlacedItem> placedItems,
            List<double[]> exactTargets,
            IslandProfile profile) {
        int n = placedItems.size();
        double[][] targets = new double[n][2];
        double[][] livePos = new double[n][];
        double[] radii = new double[n];
        List<Double> finalRadii = new ArrayList<>(n);
        List<PatternSlot> dummySlots = new ArrayList<>(n);
        int[] assign = new int[n];
        for (int i = 0; i < n; i++) {
            PlacedItem pi = placedItems.get(i);
            targets[i][0] = exactTargets.get(i)[0];
            targets[i][1] = exactTargets.get(i)[1];
            radii[i] = pi.item.footprintRadius;
            finalRadii.add(radii[i]);
            livePos[i] = pi.placed ? new double[] { pi.startU, pi.startV } : null;
            dummySlots.add(new PatternSlot(i, targets[i][0], targets[i][1], targets[i][0], targets[i][1],
                    pi.item.heightTier, pi.item.category, pi.item.colorFamily, "Custom", 1, radii[i]));
            assign[i] = i;
        }
        return sequenceMoves(placedItems, dummySlots, assign, targets, livePos, radii, finalRadii, profile, 0.0, 0.0, 0.004);
    }

    private static OptimizationPlan sequenceMoves(
            List<PlacedItem> placedItems,
            List<PatternSlot> slots,
            int[] assign,
            double[][] targets,
            double[][] livePos,
            double[] radii,
            List<Double> finalRadii,
            IslandProfile profile,
            double naiveDragPx,
            double optimizedDirectPx,
            double liveMargin) {
        int n = placedItems.size();
        boolean[] isStaged = new boolean[n];
        Set<Integer> finished = new HashSet<>();
        List<MoveStep> noOps = new ArrayList<>();
        List<MoveStep> activeMoves = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            if (livePos[i] != null) {
                double tu = targets[i][0], tv = targets[i][1];
                if (Math.hypot(livePos[i][0] - tu, livePos[i][1] - tv) <= 0.015
                        && targetIsClear(i, targets, livePos, radii, liveMargin)) {
                    double fu = livePos[i][0], fv = livePos[i][1];
                    finished.add(i);
                    livePos[i] = new double[] { tu, tv };
                    double[] sc = profile.islandToScreen(tu, tv);
                    noOps.add(new MoveStep(
                            0, "NO_OP", placedItems.get(i).uid, placedItems.get(i).item.name,
                            slots.get(assign[i]).zoneLabel, true, fu, fv, tu, tv,
                            Collections.singletonList(new double[] { tu, tv }),
                            Collections.singletonList(sc),
                            0.0, false, false, true
                    ));
                }
            }
        }

        int stepNum = 0;
        int cyclesBroken = 0;
        int stashDetours = 0;
        int drawerPanWarnings = 0;
        double totalDragPx = 0.0;
        int maxIters = Math.max(40, n * 8 + 40);

        for (int iter = 0; iter < maxIters && finished.size() < n; iter++) {
            List<Integer> unfinished = new ArrayList<>();
            List<Integer> ready = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (!finished.contains(i)) {
                    unfinished.add(i);
                    if (targetIsClear(i, targets, livePos, radii, liveMargin)) {
                        ready.add(i);
                    }
                }
            }

            if (!ready.isEmpty()) {
                Map<Integer, Integer> unblockCount = new HashMap<>();
                for (int rIdx : ready) unblockCount.put(rIdx, 0);
                for (int uIdx : unfinished) {
                    for (int blk : blockersOf(uIdx, targets, livePos, radii, liveMargin)) {
                        if (unblockCount.containsKey(blk)) {
                            unblockCount.put(blk, unblockCount.get(blk) + 1);
                        }
                    }
                }

                int pick = ready.get(0);
                for (int cand : ready) {
                    if (compareReady(cand, pick, isStaged, unblockCount, livePos, targets) < 0) {
                        pick = cand;
                    }
                }

                PlacedItem rec = placedItems.get(pick);
                PatternSlot sl = slots.get(assign[pick]);
                double[] pos = livePos[pick];
                double[] dest = targets[pick];
                stepNum++;

                if (pos == null) {
                    double[] sc = profile.islandToScreen(dest[0], dest[1]);
                    boolean panWarn = profile.inBottomDrawerZone(dest[0], dest[1]);
                    if (panWarn) drawerPanWarnings++;
                    activeMoves.add(new MoveStep(
                            stepNum, "PLACE_FROM_INVENTORY", rec.uid, rec.item.name, sl.zoneLabel,
                            false, 0.0, 0.0, dest[0], dest[1],
                            Collections.singletonList(new double[] { dest[0], dest[1] }),
                            Collections.singletonList(sc),
                            0.0, false, panWarn, true
                    ));
                } else {
                    StashRoute route = routeAroundStash(pos, dest, radii[pick], profile);
                    List<double[]> wpScreen = new ArrayList<>(route.waypointsIsland.size());
                    for (double[] wp : route.waypointsIsland) {
                        wpScreen.add(profile.islandToScreen(wp[0], wp[1]));
                    }
                    double dragPx = pathLength(wpScreen);
                    totalDragPx += dragPx;
                    if (route.detoured) stashDetours++;
                    boolean panWarn = false;
                    for (double[] wp : route.waypointsIsland) {
                        if (profile.inBottomDrawerZone(wp[0], wp[1])) {
                            panWarn = true;
                            break;
                        }
                    }
                    if (panWarn) drawerPanWarnings++;
                    String action = isStaged[pick] ? "UNSTAGE" : "DIRECT";
                    activeMoves.add(new MoveStep(
                            stepNum, action, rec.uid, rec.item.name, sl.zoneLabel,
                            true, pos[0], pos[1], dest[0], dest[1],
                            route.waypointsIsland, wpScreen, dragPx, route.detoured, panWarn, true
                    ));
                }

                livePos[pick] = new double[] { dest[0], dest[1] };
                isStaged[pick] = false;
                finished.add(pick);
            } else {
                List<Integer> placedUnfinished = new ArrayList<>();
                for (int uIdx : unfinished) {
                    if (livePos[uIdx] != null) placedUnfinished.add(uIdx);
                }
                int mover;
                boolean allPlacedAlreadyStaged = false;
                if (placedUnfinished.isEmpty()) {
                    List<Integer> blockers = new ArrayList<>();
                    for (int uIdx : unfinished) {
                        for (int b : blockersOf(uIdx, targets, livePos, radii, liveMargin)) {
                            if (!blockers.contains(b)) blockers.add(b);
                        }
                    }
                    if (blockers.isEmpty()) {
                        mover = unfinished.get(0);
                        allPlacedAlreadyStaged = true;
                    } else {
                        mover = blockers.get(0);
                        finished.remove(mover);
                    }
                } else {
                    Map<Integer, Integer> blockScores = new HashMap<>();
                    for (int idx : placedUnfinished) blockScores.put(idx, 0);
                    for (int uIdx : unfinished) {
                        for (int b : blockersOf(uIdx, targets, livePos, radii, liveMargin)) {
                            if (blockScores.containsKey(b)) blockScores.put(b, blockScores.get(b) + 1);
                        }
                    }
                    List<Integer> pool = new ArrayList<>();
                    for (int idx : placedUnfinished) {
                        if (!isStaged[idx]) pool.add(idx);
                    }
                    if (pool.isEmpty()) {
                        pool = placedUnfinished;
                        allPlacedAlreadyStaged = true;
                    }

                    mover = pool.get(0);
                    for (int cand : pool) {
                        int scCand = blockScores.get(cand);
                        int scBest = blockScores.get(mover);
                        if (scCand > scBest || (scCand == scBest && radii[cand] < radii[mover])) {
                            mover = cand;
                        }
                    }
                }

                if (allPlacedAlreadyStaged || iter >= maxIters - n - 6) {
                    PlacedItem rec = placedItems.get(mover);
                    PatternSlot sl = slots.get(assign[mover]);
                    double[] pos = livePos[mover];
                    double[] dest = targets[mover];
                    stepNum++;
                    if (pos == null) {
                        double[] sc = profile.islandToScreen(dest[0], dest[1]);
                        boolean panWarn = profile.inBottomDrawerZone(dest[0], dest[1]);
                        if (panWarn) drawerPanWarnings++;
                        activeMoves.add(new MoveStep(
                                stepNum, "PLACE_FROM_INVENTORY", rec.uid, rec.item.name, sl.zoneLabel,
                                false, 0.0, 0.0, dest[0], dest[1],
                                Collections.singletonList(new double[] { dest[0], dest[1] }),
                                Collections.singletonList(sc),
                                0.0, false, panWarn, true
                        ));
                    } else {
                        StashRoute route = routeAroundStash(pos, dest, radii[mover], profile);
                        List<double[]> wpScreen = new ArrayList<>(route.waypointsIsland.size());
                        for (double[] wp : route.waypointsIsland) {
                            wpScreen.add(profile.islandToScreen(wp[0], wp[1]));
                        }
                        double dragPx = pathLength(wpScreen);
                        totalDragPx += dragPx;
                        if (route.detoured) stashDetours++;
                        boolean panWarn = false;
                        for (double[] wp : route.waypointsIsland) {
                            if (profile.inBottomDrawerZone(wp[0], wp[1])) {
                                panWarn = true;
                                break;
                            }
                        }
                        if (panWarn) drawerPanWarnings++;
                        String action = isStaged[mover] ? "UNSTAGE" : "DIRECT";
                        activeMoves.add(new MoveStep(
                                stepNum, action, rec.uid, rec.item.name, sl.zoneLabel,
                                true, pos[0], pos[1], dest[0], dest[1],
                                route.waypointsIsland, wpScreen, dragPx, route.detoured, panWarn, true
                        ));
                    }
                    livePos[mover] = new double[] { dest[0], dest[1] };
                    isStaged[mover] = false;
                    finished.add(mover);
                    continue;
                }

                List<double[]> avoidTargets = new ArrayList<>();
                for (int uIdx : unfinished) {
                    if (uIdx != mover) {
                        avoidTargets.add(new double[] { targets[uIdx][0], targets[uIdx][1], radii[uIdx] });
                    }
                }
                double[] stagingSpot = findStagingSpot(
                        mover, radii[mover], livePos, radii, avoidTargets, profile, Math.max(0.008, liveMargin * 2.0));
                double[] pos = livePos[mover];
                StashRoute route = routeAroundStash(pos, stagingSpot, radii[mover], profile);
                List<double[]> wpScreen = new ArrayList<>(route.waypointsIsland.size());
                for (double[] wp : route.waypointsIsland) {
                    wpScreen.add(profile.islandToScreen(wp[0], wp[1]));
                }
                double dragPx = pathLength(wpScreen);
                totalDragPx += dragPx;
                cyclesBroken++;
                if (route.detoured) stashDetours++;
                boolean panWarn = false;
                for (double[] wp : route.waypointsIsland) {
                    if (profile.inBottomDrawerZone(wp[0], wp[1])) {
                        panWarn = true;
                        break;
                    }
                }
                if (panWarn) drawerPanWarnings++;
                stepNum++;
                PlacedItem rec = placedItems.get(mover);
                activeMoves.add(new MoveStep(
                        stepNum, "STAGE", rec.uid, rec.item.name, "Temporary Nursery Spot",
                        true, pos[0], pos[1], stagingSpot[0], stagingSpot[1],
                        route.waypointsIsland, wpScreen, dragPx, route.detoured, panWarn, true
                ));
                livePos[mover] = stagingSpot;
                isStaged[mover] = true;
            }
        }

        if (finished.size() != n) {
            throw new IllegalStateException("Move sequencer did not converge (" + finished.size() + "/" + n + ")");
        }

        double pctSaved = naiveDragPx > 1.0 ? Math.round(1000.0 * (naiveDragPx - optimizedDirectPx) / naiveDragPx) / 10.0 : 0.0;
        List<double[]> finalTargets = new ArrayList<>(n);
        for (int i = 0; i < n; i++) finalTargets.add(new double[] { targets[i][0], targets[i][1] });

        return new OptimizationPlan(
                activeMoves, noOps, finalTargets, finalRadii,
                n, cyclesBroken, stashDetours, drawerPanWarnings,
                Math.round(totalDragPx * 10.0) / 10.0, pctSaved, 0
        );
    }

    private static int compareReady(
            int a, int b, boolean[] isStaged, Map<Integer, Integer> unblockCount,
            double[][] livePos, double[][] targets) {
        int sa = isStaged[a] ? 0 : 1;
        int sb = isStaged[b] ? 0 : 1;
        if (sa != sb) return Integer.compare(sa, sb);
        int ua = -unblockCount.getOrDefault(a, 0);
        int ub = -unblockCount.getOrDefault(b, 0);
        if (ua != ub) return Integer.compare(ua, ub);
        int pa = livePos[a] != null ? 0 : 1;
        int pb = livePos[b] != null ? 0 : 1;
        if (pa != pb) return Integer.compare(pa, pb);
        double da = livePos[a] != null ? Math.hypot(livePos[a][0] - targets[a][0], livePos[a][1] - targets[a][1]) : 0.0;
        double db = livePos[b] != null ? Math.hypot(livePos[b][0] - targets[b][0], livePos[b][1] - targets[b][1]) : 0.0;
        return Double.compare(da, db);
    }

    // -------------------------------------------------------------------------
    // Computer Vision Frame Scanner (Zero Android/Bitmap Dependencies)
    // -------------------------------------------------------------------------

    public static final class DetectedDrawerSlot {
        public final int slotIdx;
        public final double screenX;
        public final double screenY;
        public final String colorFamily;
        public final double confidence;

        public DetectedDrawerSlot(int slotIdx, double screenX, double screenY, String colorFamily, double confidence) {
            this.slotIdx = slotIdx;
            this.screenX = screenX;
            this.screenY = screenY;
            this.colorFamily = colorFamily;
            this.confidence = confidence;
        }
    }

    public static final class DetectedIslandItem {
        public final double screenX;
        public final double screenY;
        public final double grabX;
        public final double grabY;
        public final double u;
        public final double v;
        public final String colorFamily;
        public final double footprintRadius;
        public final int pixelArea;

        public DetectedIslandItem(
                double screenX, double screenY, double u, double v,
                String colorFamily, double footprintRadius, int pixelArea) {
            this(screenX, screenY, screenX, screenY, u, v, colorFamily, footprintRadius, pixelArea);
        }

        public DetectedIslandItem(
                double screenX, double screenY, double grabX, double grabY, double u, double v,
                String colorFamily, double footprintRadius, int pixelArea) {
            this.screenX = screenX;
            this.screenY = screenY;
            this.grabX = grabX;
            this.grabY = grabY;
            this.u = u;
            this.v = v;
            this.colorFamily = colorFamily;
            this.footprintRadius = footprintRadius;
            this.pixelArea = pixelArea;
        }
    }

    public static final class DetectedHarvestTarget {
        public final double screenX;
        public final double screenY;
        public final double u;
        public final double v;
        public final String kind; // "sparkle", "sun", "moon", "waterdrop", "snowflake"
        public final double confidence;
        public final int pixelArea;

        public DetectedHarvestTarget(
                double screenX, double screenY, double u, double v,
                String kind, double confidence, int pixelArea) {
            this.screenX = screenX;
            this.screenY = screenY;
            this.u = u;
            this.v = v;
            this.kind = kind;
            this.confidence = confidence;
            this.pixelArea = pixelArea;
        }
    }

    public static String classifyCurrencyTokenRgb(double r, double g, double b, double turfLuma) {
        double luma = 0.299 * r + 0.587 * g + 0.114 * b;
        double mx = Math.max(r, Math.max(g, b));
        double mn = Math.min(r, Math.min(g, b));
        if (r >= 215.0 && g >= 150.0 && b <= 115.0 && (r - b) >= 108.0 && r >= g - 8.0) {
            return "sun";
        }
        if (b >= 188.0 && g >= 118.0 && r <= 118.0 && (b - r) >= 85.0 && b >= g - 8.0) {
            return "waterdrop";
        }
        if (r >= 208.0 && g >= 220.0 && b >= 232.0 && (mx - mn) <= 38.0 && luma >= Math.max(210.0, turfLuma + 28.0)) {
            return "snowflake";
        }
        if (r >= 205.0 && g >= 192.0 && b >= 122.0 && b <= 226.0
                && Math.abs(r - g) <= 32.0 && (r - b) >= 18.0
                && luma >= Math.max(185.0, turfLuma + 42.0)) {
            return "moon";
        }
        return null;
    }

    public static List<DetectedHarvestTarget> detectCurrencyAndSparklesDownsampled(
            int[] frameA, int[] frameB, int dsW, int dsH, int ds, IslandProfile profile, int maxTargets) {
        if (frameA == null || frameA.length < dsW * dsH || maxTargets <= 0) return Collections.emptyList();
        boolean hasB = (frameB != null && frameB.length == frameA.length);
        int[] turf = estimateIslandTurfRgbDownsampled(frameA, dsW, dsH, ds, profile);
        int tr = turf != null ? turf[0] : 80;
        int tg = turf != null ? turf[1] : 150;
        int tb = turf != null ? turf[2] : 84;
        int turfArgb = (tr << 16) | (tg << 8) | tb;
        double turfLuma = 0.299 * tr + 0.587 * tg + 0.114 * tb;

        int x1 = Math.max(1, (int) ((profile.width * 0.06) / ds));
        int x2 = Math.min(dsW - 1, (int) ((profile.width * 0.94) / ds));
        int y1 = Math.max(1, (int) ((profile.topHeaderY + 20.0) / ds));
        int y2 = Math.min(dsH - 1, (int) (Math.min(profile.bottomDrawerY - 12.0, profile.height * 0.86) / ds));
        if (x2 <= x1 + 4 || y2 <= y1 + 4) return Collections.emptyList();

        boolean[] candMask = new boolean[dsW * dsH];
        boolean[] twinkleMask = new boolean[dsW * dsH];
        List<Integer> pts = new ArrayList<>();

        for (int dy = y1; dy < y2; dy++) {
            double sy = dy * ds;
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx++) {
                double sx = dx * ds;
                double[] uv = profile.screenToIsland(sx, sy);
                if (profile.superellipseNorm(uv[0], uv[1]) > profile.islandRadius * 0.98) continue;
                // Strictly keep clear of Stash (so tapping never opens merchant popup) & Mushroom House core
                if (profile.stashClearance(uv[0], uv[1], 0.02) < 0.0) continue;
                if (profile.houseClearance(uv[0], uv[1], -0.05) < 0.0) continue;

                int idx = row + dx;
                int cA = frameA[idx];
                int rA = (cA >> 16) & 0xFF, gA = (cA >> 8) & 0xFF, bA = cA & 0xFF;
                double lumaA = 0.299 * rA + 0.587 * gA + 0.114 * bA;
                double dTurfA = Math.sqrt(rgbDistSq(cA, turfArgb));
                String tokA = classifyCurrencyTokenRgb(rA, gA, bA, turfLuma);

                if (hasB) {
                    int cB = frameB[idx];
                    int rB = (cB >> 16) & 0xFF, gB = (cB >> 8) & 0xFF, bB = cB & 0xFF;
                    double lumaB = 0.299 * rB + 0.587 * gB + 0.114 * bB;
                    double tempDiff = Math.sqrt(rgbDistSq(cA, cB));
                    double maxLuma = Math.max(lumaA, lumaB);
                    int maxCh = Math.max(Math.max(rA, Math.max(gA, bA)), Math.max(rB, Math.max(gB, bB)));
                    boolean isTwinkle = tempDiff >= 20.0 && maxLuma >= Math.max(150.0, turfLuma + 30.0) && maxCh >= 180;
                    String tokB = classifyCurrencyTokenRgb(rB, gB, bB, turfLuma);
                    boolean isTok = (tokA != null && dTurfA >= 40.0)
                            || (tokB != null && Math.sqrt(rgbDistSq(cB, turfArgb)) >= 40.0);
                    if (isTwinkle) twinkleMask[idx] = true;
                    if (isTwinkle || isTok) {
                        candMask[idx] = true;
                        pts.add(idx);
                    }
                } else if (tokA != null && dTurfA >= 42.0) {
                    candMask[idx] = true;
                    pts.add(idx);
                }
            }
        }
        if (pts.isEmpty()) return Collections.emptyList();

        boolean[] visited = new boolean[dsW * dsH];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int dsArea = ds * ds;
        double maxArea = Math.pow(profile.width * 0.075, 2);
        double maxSpanW = profile.width * 0.078;
        double maxSpanH = profile.width * 0.082;
        int[][] dirs8 = new int[][] {
                { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 },
                { -1, -1 }, { 1, -1 }, { -1, 1 }, { 1, 1 }
        };

        List<DetectedHarvestTarget> rawHits = new ArrayList<>();
        for (int seed : pts) {
            if (visited[seed]) continue;
            visited[seed] = true;
            q.clear();
            q.add(seed);
            int cnt = 0;
            int twinkleCnt = 0;
            int bothTokenCnt = 0;
            double sumX = 0.0, sumY = 0.0;
            double sumR = 0.0, sumG = 0.0, sumB = 0.0;
            double maxTemp = 0.0, sumTemp = 0.0, maxLuma = 0.0;
            int minX = dsW, maxX = 0, minY = dsH, maxY = 0;
            Map<String, Integer> tokVotes = new HashMap<>();

            while (!q.isEmpty()) {
                int cur = q.poll();
                int cx = cur % dsW;
                int cy = cur / dsW;
                cnt++;
                sumX += cx;
                sumY += cy;
                if (cx < minX) minX = cx;
                if (cx > maxX) maxX = cx;
                if (cy < minY) minY = cy;
                if (cy > maxY) maxY = cy;

                int cA = frameA[cur];
                int cUse = cA;
                int rA = (cA >> 16) & 0xFF, gA = (cA >> 8) & 0xFF, bA = cA & 0xFF;
                double lA = 0.299 * rA + 0.587 * gA + 0.114 * bA;
                if (lA > maxLuma) maxLuma = lA;
                boolean tokInA = classifyCurrencyTokenRgb(rA, gA, bA, turfLuma) != null;
                if (hasB) {
                    int cB = frameB[cur];
                    int rB = (cB >> 16) & 0xFF, gB = (cB >> 8) & 0xFF, bB = cB & 0xFF;
                    double lB = 0.299 * rB + 0.587 * gB + 0.114 * bB;
                    if (lB > maxLuma) maxLuma = lB;
                    if (lB > lA) cUse = cB;
                    if (tokInA && classifyCurrencyTokenRgb(rB, gB, bB, turfLuma) != null) {
                        bothTokenCnt++;
                    }
                    double td = Math.sqrt(rgbDistSq(cA, cB));
                    if (td > maxTemp) maxTemp = td;
                    sumTemp += td;
                    if (twinkleMask[cur]) twinkleCnt++;
                } else if (tokInA) {
                    bothTokenCnt++;
                }
                int ru = (cUse >> 16) & 0xFF, gu = (cUse >> 8) & 0xFF, bu = cUse & 0xFF;
                sumR += ru;
                sumG += gu;
                sumB += bu;
                String tk = classifyCurrencyTokenRgb(ru, gu, bu, turfLuma);
                if (tk != null) {
                    tokVotes.put(tk, tokVotes.getOrDefault(tk, 0) + 1);
                }

                for (int[] d8 : dirs8) {
                    int nx = cx + d8[0], ny = cy + d8[1];
                    if (nx < x1 || nx >= x2 || ny < y1 || ny >= y2) continue;
                    int nIdx = ny * dsW + nx;
                    if (candMask[nIdx] && !visited[nIdx]) {
                        visited[nIdx] = true;
                        q.add(nIdx);
                    }
                }
            }

            int origArea = cnt * dsArea;
            double spanW = (maxX - minX + 1) * ds;
            double spanH = (maxY - minY + 1) * ds;
            if (origArea < 36 || origArea > maxArea) continue;
            if (spanW > maxSpanW || spanH > maxSpanH) continue;
            double aspect = spanW / Math.max(1.0, spanH);
            if (aspect < 0.38 || aspect > 2.50) continue;

            double meanR = sumR / cnt, meanG = sumG / cnt, meanB = sumB / cnt;
            double meanTemp = hasB ? (sumTemp / cnt) : 0.0;
            double fillRatio = origArea / Math.max(1.0, spanW * spanH);

            // Compute local exterior ring contrast (3 ds-px outside bounding box)
            double ringDiffSum = 0.0;
            int ringCnt = 0;
            int rx1 = Math.max(x1, minX - 3), rx2 = Math.min(x2 - 1, maxX + 3);
            int ry1 = Math.max(y1, minY - 3), ry2 = Math.min(y2 - 1, maxY + 3);
            int meanArgb = (((int) meanR) << 16) | (((int) meanG) << 8) | ((int) meanB);
            for (int rx = rx1; rx <= rx2; rx += 2) {
                ringDiffSum += Math.sqrt(rgbDistSq(frameA[ry1 * dsW + rx], meanArgb));
                ringDiffSum += Math.sqrt(rgbDistSq(frameA[ry2 * dsW + rx], meanArgb));
                ringCnt += 2;
            }
            for (int ry = ry1; ry <= ry2; ry += 2) {
                ringDiffSum += Math.sqrt(rgbDistSq(frameA[ry * dsW + rx1], meanArgb));
                ringDiffSum += Math.sqrt(rgbDistSq(frameA[ry * dsW + rx2], meanArgb));
                ringCnt += 2;
            }
            double ringContrast = ringCnt > 0 ? ringDiffSum / ringCnt : 0.0;

            String tokKind = null;
            int bestVotes = 0;
            for (Map.Entry<String, Integer> e : tokVotes.entrySet()) {
                if (e.getValue() > bestVotes) {
                    bestVotes = e.getValue();
                    tokKind = e.getKey();
                }
            }
            if (bestVotes < Math.max(2, cnt / 3)) {
                tokKind = classifyCurrencyTokenRgb(meanR, meanG, meanB, turfLuma);
            }

            if (hasB) {
                boolean animated = twinkleCnt >= 3 || maxTemp >= 20.0 || meanTemp >= 8.0;
                boolean brightBadge = tokKind != null && maxLuma >= 235.0 && fillRatio >= 0.42 && ringContrast >= 44.0;
                if (!animated && !brightBadge) continue;
            } else {
                if (tokKind == null || ringContrast < 42.0) continue;
            }

            double bothTokenFrac = (double) bothTokenCnt / cnt;
            String finalKind;
            if (tokKind != null && bothTokenFrac >= 0.35 && fillRatio >= 0.34) {
                finalKind = tokKind;
            } else if (hasB && (twinkleCnt >= 3 || maxTemp >= 22.0)) {
                finalKind = "sparkle";
            } else {
                finalKind = tokKind != null ? tokKind : "sparkle";
            }

            double cxPx = (sumX / cnt) * ds;
            double cyPx = (sumY / cnt) * ds;
            double[] uv = profile.screenToIsland(cxPx, cyPx);
            double conf = Math.min(1.0, (ringContrast / 110.0) * 0.5 + (hasB ? Math.min(0.5, maxTemp / 60.0) : 0.35));
            rawHits.add(new DetectedHarvestTarget(cxPx, cyPx, uv[0], uv[1], finalKind, conf, origArea));
        }

        // Prioritize magic sparkles first (since tapping them spawns currency icons), then high-confidence tokens
        rawHits.sort((a, b) -> {
            int pa = "sparkle".equals(a.kind) ? 0 : 1;
            int pb = "sparkle".equals(b.kind) ? 0 : 1;
            if (pa != pb) return Integer.compare(pa, pb);
            return Double.compare(b.confidence, a.confidence);
        });

        List<DetectedHarvestTarget> kept = new ArrayList<>();
        double minSepPx = Math.max(28.0, profile.width * 0.036);
        for (DetectedHarvestTarget h : rawHits) {
            boolean dup = false;
            for (DetectedHarvestTarget ex : kept) {
                if (Math.hypot(h.screenX - ex.screenX, h.screenY - ex.screenY) < minSepPx) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                kept.add(h);
                if (kept.size() >= maxTargets) break;
            }
        }
        return kept;
    }

    public static List<DetectedHarvestTarget> detectSpawnedCurrencyDownsampled(
            int[] preTapDs, int[] postTapDs, int dsW, int dsH, int ds, IslandProfile profile, int maxTargets) {
        if (preTapDs == null || postTapDs == null || preTapDs.length != postTapDs.length || maxTargets <= 0) {
            return Collections.emptyList();
        }
        int[] turf = estimateIslandTurfRgbDownsampled(postTapDs, dsW, dsH, ds, profile);
        int tr = turf != null ? turf[0] : 80;
        int tg = turf != null ? turf[1] : 150;
        int tb = turf != null ? turf[2] : 84;
        int turfArgb = (tr << 16) | (tg << 8) | tb;
        double turfLuma = 0.299 * tr + 0.587 * tg + 0.114 * tb;

        int x1 = Math.max(1, (int) ((profile.width * 0.06) / ds));
        int x2 = Math.min(dsW - 1, (int) ((profile.width * 0.94) / ds));
        int y1 = Math.max(1, (int) ((profile.topHeaderY + 20.0) / ds));
        int y2 = Math.min(dsH - 1, (int) (Math.min(profile.bottomDrawerY - 12.0, profile.height * 0.86) / ds));
        if (x2 <= x1 + 4 || y2 <= y1 + 4) return Collections.emptyList();

        boolean[] mask = new boolean[dsW * dsH];
        List<Integer> pts = new ArrayList<>();
        for (int dy = y1; dy < y2; dy++) {
            double sy = dy * ds;
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx++) {
                double sx = dx * ds;
                double[] uv = profile.screenToIsland(sx, sy);
                if (profile.superellipseNorm(uv[0], uv[1]) > profile.islandRadius * 0.98) continue;
                if (profile.stashClearance(uv[0], uv[1], 0.02) < 0.0) continue;
                int idx = row + dx;
                int cPost = postTapDs[idx];
                if (rgbDistSq(preTapDs[idx], cPost) >= 30 * 30 && rgbDistSq(cPost, turfArgb) >= 38 * 38) {
                    mask[idx] = true;
                    pts.add(idx);
                }
            }
        }
        if (pts.isEmpty()) return Collections.emptyList();

        boolean[] visited = new boolean[dsW * dsH];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int dsArea = ds * ds;
        double maxArea = Math.pow(profile.width * 0.082, 2);
        double maxSpan = profile.width * 0.085;
        int[][] dirs8 = new int[][] {
                { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 },
                { -1, -1 }, { 1, -1 }, { -1, 1 }, { 1, 1 }
        };

        List<DetectedHarvestTarget> hits = new ArrayList<>();
        for (int seed : pts) {
            if (visited[seed]) continue;
            visited[seed] = true;
            q.clear();
            q.add(seed);
            int cnt = 0;
            double sumX = 0.0, sumY = 0.0, sumR = 0.0, sumG = 0.0, sumB = 0.0;
            int minX = dsW, maxX = 0, minY = dsH, maxY = 0;
            Map<String, Integer> tokVotes = new HashMap<>();

            while (!q.isEmpty()) {
                int cur = q.poll();
                int cx = cur % dsW;
                int cy = cur / dsW;
                cnt++;
                sumX += cx;
                sumY += cy;
                if (cx < minX) minX = cx;
                if (cx > maxX) maxX = cx;
                if (cy < minY) minY = cy;
                if (cy > maxY) maxY = cy;
                int c = postTapDs[cur];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                sumR += r;
                sumG += g;
                sumB += b;
                String tk = classifyCurrencyTokenRgb(r, g, b, turfLuma);
                if (tk != null) tokVotes.put(tk, tokVotes.getOrDefault(tk, 0) + 1);

                for (int[] d8 : dirs8) {
                    int nx = cx + d8[0], ny = cy + d8[1];
                    if (nx < x1 || nx >= x2 || ny < y1 || ny >= y2) continue;
                    int nIdx = ny * dsW + nx;
                    if (mask[nIdx] && !visited[nIdx]) {
                        visited[nIdx] = true;
                        q.add(nIdx);
                    }
                }
            }

            int origArea = cnt * dsArea;
            double spanW = (maxX - minX + 1) * ds;
            double spanH = (maxY - minY + 1) * ds;
            if (origArea < 36 || origArea > maxArea || spanW > maxSpan || spanH > maxSpan) continue;
            String bestTok = null;
            int bestVotes = 0;
            for (Map.Entry<String, Integer> e : tokVotes.entrySet()) {
                if (e.getValue() > bestVotes) {
                    bestVotes = e.getValue();
                    bestTok = e.getKey();
                }
            }
            if (bestTok == null) {
                bestTok = classifyCurrencyTokenRgb(sumR / cnt, sumG / cnt, sumB / cnt, turfLuma);
            }
            String kind = bestTok != null ? bestTok : "sun";
            double cxPx = (sumX / cnt) * ds;
            double cyPx = (sumY / cnt) * ds;
            double[] uv = profile.screenToIsland(cxPx, cyPx);
            double conf = bestTok != null ? 0.95 : 0.65;
            hits.add(new DetectedHarvestTarget(cxPx, cyPx, uv[0], uv[1], kind, conf, origArea));
        }

        hits.sort((a, b) -> Double.compare(b.confidence, a.confidence));
        List<DetectedHarvestTarget> kept = new ArrayList<>();
        double minSepPx = Math.max(28.0, profile.width * 0.036);
        for (DetectedHarvestTarget h : hits) {
            boolean dup = false;
            for (DetectedHarvestTarget ex : kept) {
                if (Math.hypot(h.screenX - ex.screenX, h.screenY - ex.screenY) < minSepPx) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                kept.add(h);
                if (kept.size() >= maxTargets) break;
            }
        }
        return kept;
    }

    public static List<DetectedIslandItem> orderItemsForInventoryStacking(List<DetectedIslandItem> items) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        Map<String, Integer> freq = new HashMap<>();
        for (DetectedIslandItem it : items) {
            freq.put(it.colorFamily, freq.getOrDefault(it.colorFamily, 0) + 1);
        }
        List<DetectedIslandItem> ordered = new ArrayList<>(items);
        ordered.sort((a, b) -> {
            int fa = freq.getOrDefault(a.colorFamily, 0);
            int fb = freq.getOrDefault(b.colorFamily, 0);
            if (fa != fb) return Integer.compare(fb, fa);
            int cmpCol = a.colorFamily.compareTo(b.colorFamily);
            if (cmpCol != 0) return cmpCol;
            return Double.compare(Math.hypot(b.u, b.v), Math.hypot(a.u, a.v));
        });
        return ordered;
    }

    public static final class VisionScanResult {
        public final IslandProfile calibratedProfile;
        public final boolean houseCalibrated;
        public final List<DetectedIslandItem> islandItems;
        public final List<DetectedDrawerSlot> drawerSlots;

        public VisionScanResult(
                IslandProfile calibratedProfile, boolean houseCalibrated,
                List<DetectedIslandItem> islandItems, List<DetectedDrawerSlot> drawerSlots) {
            this.calibratedProfile = calibratedProfile;
            this.houseCalibrated = houseCalibrated;
            this.islandItems = islandItems;
            this.drawerSlots = drawerSlots;
        }
    }

    public static final class GreenBadgeHit {
        public final double screenX;
        public final double screenY;
        public final int clusterPixels;

        public GreenBadgeHit(double screenX, double screenY, int clusterPixels) {
            this.screenX = screenX;
            this.screenY = screenY;
            this.clusterPixels = clusterPixels;
        }
    }

    public static String classifyRgbFamily(double r, double g, double b) {
        double mx = Math.max(r, Math.max(g, b));
        double mn = Math.min(r, Math.min(g, b));
        double sat = (mx - mn) / Math.max(1.0, mx);
        if (mx > 205.0 && sat < 0.22) return "ivory";
        if (sat < 0.18) return "stone";
        if (r >= g && r >= b) {
            if (g > 175.0 && b < 110.0) return "gold";
            if (g > 110.0 && b < 95.0) return r > 185.0 ? "amber" : "wood";
            if (b > 120.0) return "violet";
            return "crimson";
        }
        if (g >= r && g >= b) {
            if (b > 145.0) return "cyan";
            return "emerald";
        }
        if (r > 125.0) return "violet";
        return "cyan";
    }

    public static int[] downsampleArgb(int[] fullArgb, int origW, int origH, int ds) {
        int step = Math.max(1, ds);
        int dsW = (origW + step - 1) / step;
        int dsH = (origH + step - 1) / step;
        int[] out = new int[dsW * dsH];
        int oy = 0;
        for (int y = 0; y < origH; y += step) {
            int ox = 0;
            int rowBase = y * origW;
            int outBase = oy * dsW;
            for (int x = 0; x < origW; x += step) {
                out[outBase + ox] = fullArgb[rowBase + x];
                ox++;
            }
            oy++;
        }
        return out;
    }

    public static GreenBadgeHit findGreenPlayBadge(int[] fullArgb, int origW, int origH, int ds) {
        int step = Math.max(1, ds);
        int dsW = (origW + step - 1) / step;
        int dsH = (origH + step - 1) / step;
        return findGreenPlayBadgeDownsampled(downsampleArgb(fullArgb, origW, origH, step), dsW, dsH, origW, origH, step);
    }

    public static GreenBadgeHit findGreenPlayBadgeDownsampled(
            int[] dsArgb, int dsW, int dsH, int origW, int origH, int ds) {
        int xMin = Math.max(0, (int) ((origW * 0.58) / ds));
        int xMax = Math.min(dsW, (int) ((origW * 0.96) / ds));
        int yMin = Math.max(0, (int) ((origH * 0.12) / ds));
        int yMax = Math.min(dsH, (int) ((origH * 0.65) / ds));

        boolean[] mask = new boolean[dsW * dsH];
        List<Integer> greenIdx = new ArrayList<>();
        for (int dy = yMin; dy < yMax; dy++) {
            int row = dy * dsW;
            for (int dx = xMin; dx < xMax; dx++) {
                int c = dsArgb[row + dx];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (g >= 145 && (g - r) >= 40 && (g - b) >= 35) {
                    int idx = row + dx;
                    mask[idx] = true;
                    greenIdx.add(idx);
                }
            }
        }
        if (greenIdx.size() < 6) return null;

        // 4-connected largest vibrant-green cluster to resist scattered green text
        boolean[] visited = new boolean[dsW * dsH];
        int bestCount = 0;
        double bestCx = 0.0, bestCy = 0.0;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (int seed : greenIdx) {
            if (visited[seed]) continue;
            visited[seed] = true;
            q.clear();
            q.add(seed);
            int cnt = 0;
            double sumX = 0.0, sumY = 0.0;
            while (!q.isEmpty()) {
                int cur = q.poll();
                int cx = cur % dsW;
                int cy = cur / dsW;
                cnt++;
                sumX += cx;
                sumY += cy;
                if (cx + 1 < xMax && mask[cur + 1] && !visited[cur + 1]) {
                    visited[cur + 1] = true;
                    q.add(cur + 1);
                }
                if (cx - 1 >= xMin && mask[cur - 1] && !visited[cur - 1]) {
                    visited[cur - 1] = true;
                    q.add(cur - 1);
                }
                if (cy + 1 < yMax && mask[cur + dsW] && !visited[cur + dsW]) {
                    visited[cur + dsW] = true;
                    q.add(cur + dsW);
                }
                if (cy - 1 >= yMin && mask[cur - dsW] && !visited[cur - dsW]) {
                    visited[cur - dsW] = true;
                    q.add(cur - dsW);
                }
            }
            if (cnt > bestCount) {
                bestCount = cnt;
                bestCx = (sumX / cnt) * ds;
                bestCy = (sumY / cnt) * ds;
            }
        }
        if (bestCount < 6) return null;
        return new GreenBadgeHit(bestCx, bestCy, bestCount);
    }

    public static double[] detectMushroomHouseDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile) {
        int xMin = Math.max(0, (int) ((profile.width * 0.18) / ds));
        int xMax = Math.min(dsW, (int) ((profile.width * 0.82) / ds));
        int yMin = Math.max(0, (int) (profile.topHeaderY / ds));
        int yMax = Math.min(dsH, (int) ((profile.bottomDrawerY * 0.85) / ds));

        boolean[] redMask = new boolean[dsW * dsH];
        List<Integer> redIdx = new ArrayList<>();
        for (int dy = yMin; dy < yMax; dy++) {
            int row = dy * dsW;
            double sy = dy * ds;
            for (int dx = xMin; dx < xMax; dx++) {
                int c = dsArgb[row + dx];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r >= 165 && (r - Math.max(g, b)) >= 58 && g < 120) {
                    double sx = dx * ds;
                    double[] uv = profile.screenToIsland(sx, sy);
                    if (profile.superellipseNorm(uv[0], uv[1]) <= profile.islandRadius) {
                        int idx = row + dx;
                        redMask[idx] = true;
                        redIdx.add(idx);
                    }
                }
            }
        }
        if (redIdx.size() < 8) return null;

        // Pick largest 4-connected red cluster so red flowers/lanterns across 100+ items never shift House centroid
        boolean[] visited = new boolean[dsW * dsH];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int bestCount = 0;
        double bestSumX = 0.0, bestSumY = 0.0;
        for (int seed : redIdx) {
            if (visited[seed]) continue;
            visited[seed] = true;
            q.clear();
            q.add(seed);
            int cnt = 0;
            double sumX = 0.0, sumY = 0.0;
            while (!q.isEmpty()) {
                int cur = q.poll();
                int cx = cur % dsW;
                int cy = cur / dsW;
                cnt++;
                sumX += cx;
                sumY += cy;
                if (cx + 1 < xMax && redMask[cur + 1] && !visited[cur + 1]) {
                    visited[cur + 1] = true;
                    q.add(cur + 1);
                }
                if (cx - 1 >= xMin && redMask[cur - 1] && !visited[cur - 1]) {
                    visited[cur - 1] = true;
                    q.add(cur - 1);
                }
                if (cy + 1 < yMax && redMask[cur + dsW] && !visited[cur + dsW]) {
                    visited[cur + dsW] = true;
                    q.add(cur + dsW);
                }
                if (cy - 1 >= yMin && redMask[cur - dsW] && !visited[cur - dsW]) {
                    visited[cur - dsW] = true;
                    q.add(cur - dsW);
                }
            }
            if (cnt > bestCount) {
                bestCount = cnt;
                bestSumX = sumX;
                bestSumY = sumY;
            }
        }
        if (bestCount < 8) return null;
        double cx = (bestSumX / bestCount) * ds;
        double cy = (bestSumY / bestCount) * ds;
        return profile.screenToIsland(cx, cy);
    }

    public static boolean isYellowGridPixel(int r, int g, int b) {
        if (r >= 185 && g >= 158 && b <= 120 && (r - b) >= 80 && Math.abs(r - g) <= 70) return true;
        return r >= 175 && g >= 175 && b <= 148 && (Math.min(r, g) - b) >= 46 && Math.abs(r - g) <= 58;
    }

    public static int findHorizontalDrawerTopRowDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile) {
        int x1 = Math.max(2, (int) ((profile.width * 0.22) / ds));
        int x2 = Math.min(dsW - 3, (int) ((profile.width * 0.78) / ds));
        int y1 = Math.max(3, (int) ((profile.height * 0.66) / ds));
        int y2 = Math.min(dsH - 5, (int) ((profile.height * 0.83) / ds));
        if (x2 <= x1 + 6 || y2 <= y1 + 2) return -1;

        int bestRow = -1;
        double bestRatio = 0.0;
        for (int dy = y1; dy <= y2; dy++) {
            int rowUp = (dy - 2) * dsW;
            int rowDn = (dy + 2) * dsW;
            int rowIn = (dy + 3) * dsW;
            int hits = 0;
            int total = 0;
            for (int dx = x1; dx < x2; dx += 2) {
                total++;
                if (rgbDistSq(dsArgb[rowDn + dx], dsArgb[rowUp + dx]) >= 28 * 28
                        && rgbDistSq(dsArgb[rowIn + dx + 1], dsArgb[rowIn + dx - 1]) <= 22 * 22) {
                    hits++;
                }
            }
            if (total > 0) {
                double ratio = (double) hits / total;
                if (ratio > bestRatio) {
                    bestRatio = ratio;
                    bestRow = dy;
                }
            }
        }
        return bestRatio >= 0.40 ? bestRow : -1;
    }

    public static boolean isInventoryDrawerOpenDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile) {
        // Require a crisp straight horizontal UI top border spanning the middle 56% of screen width
        // (natural sky/water gradients and curved island shorelines never form a horizontal UI edge).
        int borderRow = findHorizontalDrawerTopRowDownsampled(dsArgb, dsW, dsH, ds, profile);
        if (borderRow < 0) return false;

        // Sample upper & mid-lower side ocean to extrapolate vertical sky-to-water gradient cleanly
        int[] oceanTop = sampleUpperOceanRef(dsArgb, dsW, dsH, ds, profile, 0.26, 0.44);
        int[] oceanMid = sampleUpperOceanRef(dsArgb, dsW, dsH, ds, profile, 0.52, 0.70);
        if (oceanMid == null) oceanMid = oceanTop;
        if (oceanMid == null) return false;
        int oceanMidR = oceanMid[0], oceanMidG = oceanMid[1], oceanMidB = oceanMid[2];
        int oceanBotR = oceanMidR, oceanBotG = oceanMidG, oceanBotB = oceanMidB;
        if (oceanTop != null) {
            oceanBotR = Math.max(0, Math.min(255, (int) Math.round(oceanMidR + (oceanMidR - oceanTop[0]) * 0.95)));
            oceanBotG = Math.max(0, Math.min(255, (int) Math.round(oceanMidG + (oceanMidG - oceanTop[1]) * 0.95)));
            oceanBotB = Math.max(0, Math.min(255, (int) Math.round(oceanMidB + (oceanMidB - oceanTop[2]) * 0.95)));
        }
        int[] turf = estimateIslandTurfRgbDownsampled(dsArgb, dsW, dsH, ds, profile);

        int bx1 = Math.max(1, (int) ((profile.width * 0.18) / ds));
        int bx2 = Math.min(dsW - 1, (int) ((profile.width * 0.82) / ds));
        int by2 = Math.min(dsH - 1, (int) ((profile.height * 0.885) / ds));
        int by1 = Math.max(borderRow + 4, (int) ((profile.height * 0.78) / ds));
        if (by1 >= by2 - 2) by1 = Math.max(1, Math.min(by2 - 4, borderRow + 3));
        if (bx2 <= bx1 + 2 || by2 <= by1 + 2) return false;

        // Detect any coherent UI drawer surface (Light Mode, Dark Mode, full-width, or floating card tray)
        // whose smooth background pixels differ from mid ocean, gradient-predicted bottom water, AND turf.
        int[] uiHist = new int[512];
        int totalSmooth = 0;
        int uiSmoothCnt = 0;
        for (int dy = by1; dy < by2; dy += 2) {
            int row = dy * dsW;
            for (int dx = bx1; dx < bx2; dx += 2) {
                int idx = row + dx;
                int cL = dsArgb[idx - 1], cR = dsArgb[idx + 1];
                int cU = dsArgb[idx - dsW], cD = dsArgb[idx + dsW];
                int grad = Math.abs(((cR >> 16) & 0xFF) - ((cL >> 16) & 0xFF))
                        + Math.abs(((cR >> 8) & 0xFF) - ((cL >> 8) & 0xFF))
                        + Math.abs((cR & 0xFF) - (cL & 0xFF))
                        + Math.abs(((cD >> 16) & 0xFF) - ((cU >> 16) & 0xFF))
                        + Math.abs(((cD >> 8) & 0xFF) - ((cU >> 8) & 0xFF))
                        + Math.abs((cD & 0xFF) - (cU & 0xFF));
                if (grad >= 36) continue;
                totalSmooth++;

                int c = dsArgb[idx];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                double dMid = Math.sqrt((r - oceanMidR) * (r - oceanMidR)
                        + (g - oceanMidG) * (g - oceanMidG) + (b - oceanMidB) * (b - oceanMidB));
                if (dMid <= 38.0) continue;
                double dBot = Math.sqrt((r - oceanBotR) * (r - oceanBotR)
                        + (g - oceanBotG) * (g - oceanBotG) + (b - oceanBotB) * (b - oceanBotB));
                if (dBot <= 38.0) continue;
                if (turf != null) {
                    double dTurf = Math.sqrt((r - turf[0]) * (r - turf[0])
                            + (g - turf[1]) * (g - turf[1])
                            + (b - turf[2]) * (b - turf[2]));
                    if (dTurf <= 38.0) continue;
                }
                uiSmoothCnt++;
                int bin = ((r >> 5) << 6) | ((g >> 5) << 3) | (b >> 5);
                uiHist[bin]++;
            }
        }
        if (totalSmooth < 16) return false;
        double uiRatio = (double) uiSmoothCnt / totalSmooth;
        if (uiRatio < 0.48) return false;

        int bestBin = 0, bestBinCnt = -1;
        for (int b = 0; b < 512; b++) {
            if (uiHist[b] > bestBinCnt) {
                bestBinCnt = uiHist[b];
                bestBin = b;
            }
        }
        int brBest = (bestBin >> 6) & 7;
        int bgBest = (bestBin >> 3) & 7;
        int bbBest = bestBin & 7;
        int coherentUiCnt = 0;
        for (int b = 0; b < 512; b++) {
            if (uiHist[b] == 0) continue;
            int br = (b >> 6) & 7, bg = (b >> 3) & 7, bb = b & 7;
            if (Math.abs(br - brBest) <= 1 && Math.abs(bg - bgBest) <= 1 && Math.abs(bb - bbBest) <= 1) {
                coherentUiCnt += uiHist[b];
            }
        }
        return ((double) coherentUiCnt / totalSmooth) >= 0.36;
    }

    private static int[] sampleUpperOceanRef(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile, double y1Frac, double y2Frac) {
        int yRef1 = Math.max(0, (int) ((profile.height * y1Frac) / ds));
        int yRef2 = Math.min(dsH, (int) ((profile.height * y2Frac) / ds));
        int lx1 = Math.max(0, (int) ((profile.width * 0.02) / ds));
        int lx2 = Math.min(dsW, (int) ((profile.width * 0.10) / ds));
        int rx1 = Math.max(0, (int) ((profile.width * 0.90) / ds));
        int rx2 = Math.min(dsW, (int) ((profile.width * 0.98) / ds));
        if (yRef2 <= yRef1 + 1 || (lx2 <= lx1 && rx2 <= rx1)) return null;

        int maxRef = Math.max(32, (yRef2 - yRef1) * (Math.max(0, lx2 - lx1) + Math.max(0, rx2 - rx1)) + 16);
        int[] rr = new int[maxRef];
        int[] rg = new int[maxRef];
        int[] rb = new int[maxRef];
        int refN = 0;

        for (int dy = yRef1; dy < yRef2; dy += 2) {
            int row = dy * dsW;
            for (int dx = lx1; dx < lx2 && refN < maxRef; dx += 2) {
                int c = dsArgb[row + dx];
                rr[refN] = (c >> 16) & 0xFF;
                rg[refN] = (c >> 8) & 0xFF;
                rb[refN] = c & 0xFF;
                refN++;
            }
            for (int dx = rx1; dx < rx2 && refN < maxRef; dx += 2) {
                int c = dsArgb[row + dx];
                rr[refN] = (c >> 16) & 0xFF;
                rg[refN] = (c >> 8) & 0xFF;
                rb[refN] = c & 0xFF;
                refN++;
            }
        }
        if (refN < 10) return null;
        Arrays.sort(rr, 0, refN);
        Arrays.sort(rg, 0, refN);
        Arrays.sort(rb, 0, refN);
        int mid = refN / 2;
        return new int[] { rr[mid], rg[mid], rb[mid] };
    }

    private static double[] measureBottomBandZone(
            int[] dsArgb, int dsW, int ds, double x1Px, double x2Px, int by1, int by2,
            int oceanR, int oceanG, int oceanB) {
        int bx1 = Math.max(0, (int) (x1Px / ds));
        int bx2 = Math.min(dsW, (int) (x2Px / ds));
        if (bx2 <= bx1 + 1 || by2 <= by1 + 1) return null;
        int cap = Math.max(16, (bx2 - bx1) * (by2 - by1) + 16);
        int[] mr = new int[cap];
        int[] mg = new int[cap];
        int[] mb = new int[cap];
        int diffCnt = 0;
        int total = 0;
        double lumaSum = 0.0;
        for (int dy = by1; dy < by2; dy += 2) {
            int row = dy * dsW;
            for (int dx = bx1; dx < bx2 && total < cap; dx += 2) {
                int c = dsArgb[row + dx];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                double d = Math.sqrt((r - oceanR) * (r - oceanR) + (g - oceanG) * (g - oceanG) + (b - oceanB) * (b - oceanB));
                if (d > 36.0) diffCnt++;
                lumaSum += 0.299 * r + 0.587 * g + 0.114 * b;
                mr[total] = r;
                mg[total] = g;
                mb[total] = b;
                total++;
            }
        }
        if (total < 6) return null;
        Arrays.sort(mr, 0, total);
        Arrays.sort(mg, 0, total);
        Arrays.sort(mb, 0, total);
        int mid = total / 2;
        return new double[] { (double) diffCnt / total, lumaSum / total, mr[mid], mg[mid], mb[mid] };
    }

    public static boolean hasYellowPlacementGridDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile) {
        int x1 = Math.max(0, (int) ((profile.width * 0.14) / ds));
        int x2 = Math.min(dsW, (int) ((profile.width * 0.86) / ds));
        int y1 = Math.max(0, (int) (profile.topHeaderY / ds));
        int y2 = Math.min(dsH, (int) ((profile.bottomDrawerY - 24.0) / ds));
        if (x2 <= x1 + 4 || y2 <= y1 + 4) return false;

        boolean[] yMask = new boolean[dsW * dsH];
        for (int dy = y1; dy < y2; dy++) {
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx++) {
                int c = dsArgb[row + dx];
                if (isYellowGridPixel((c >> 16) & 0xFF, (c >> 8) & 0xFF, c & 0xFF)) {
                    yMask[row + dx] = true;
                }
            }
        }

        // Mask out solid yellow blobs (sunflowers, gold lanterns, sand) whose interior has >= 7 yellow 8-neighbors
        boolean[] nearSolidBlob = new boolean[dsW * dsH];
        for (int dy = y1 + 1; dy < y2 - 1; dy++) {
            int row = dy * dsW;
            for (int dx = x1 + 1; dx < x2 - 1; dx++) {
                int idx = row + dx;
                if (!yMask[idx]) continue;
                int nb = 0;
                if (yMask[idx - 1]) nb++;
                if (yMask[idx + 1]) nb++;
                if (yMask[idx - dsW]) nb++;
                if (yMask[idx + dsW]) nb++;
                if (yMask[idx - dsW - 1]) nb++;
                if (yMask[idx - dsW + 1]) nb++;
                if (yMask[idx + dsW - 1]) nb++;
                if (yMask[idx + dsW + 1]) nb++;
                if (nb >= 7) {
                    for (int oy = -2; oy <= 2; oy++) {
                        int ny = dy + oy;
                        if (ny < y1 || ny >= y2) continue;
                        int nRow = ny * dsW;
                        for (int ox = -2; ox <= 2; ox++) {
                            int nx = dx + ox;
                            if (nx >= x1 && nx < x2) nearSolidBlob[nRow + nx] = true;
                        }
                    }
                }
            }
        }

        int thinLineCnt = 0;
        int totalYellowCnt = 0;
        int minX = dsW, maxX = 0, minY = dsH, maxY = 0;
        for (int dy = y1 + 1; dy < y2 - 1; dy++) {
            int row = dy * dsW;
            for (int dx = x1 + 1; dx < x2 - 1; dx++) {
                int idx = row + dx;
                if (!yMask[idx]) continue;
                totalYellowCnt++;
                if (nearSolidBlob[idx]) continue;
                int nb = 0;
                if (yMask[idx - 1]) nb++;
                if (yMask[idx + 1]) nb++;
                if (yMask[idx - dsW]) nb++;
                if (yMask[idx + dsW]) nb++;
                if (yMask[idx - dsW - 1]) nb++;
                if (yMask[idx - dsW + 1]) nb++;
                if (yMask[idx + dsW - 1]) nb++;
                if (yMask[idx + dsW + 1]) nb++;
                if (nb >= 1 && nb <= 5) {
                    thinLineCnt++;
                    if (dx < minX) minX = dx;
                    if (dx > maxX) maxX = dx;
                    if (dy < minY) minY = dy;
                    if (dy > maxY) maxY = dy;
                }
            }
        }
        if (thinLineCnt < 180 || totalYellowCnt == 0) return false;
        if (thinLineCnt * 100 < totalYellowCnt * 42) return false;
        double spanX = (maxX - minX) * ds;
        double spanY = (maxY - minY) * ds;
        return spanX >= profile.width * 0.28 && spanY >= profile.height * 0.16;
    }

    public static final class DrawerToggleCheck {
        public final boolean opened;
        public final boolean accidentallyClosed;
        public final double drawerChangedFrac;
        public final double drawerMeanDiff;
        public final int newYellowPixels;
        public final int lostYellowPixels;
        public final double detectedDrawerTopY;

        public DrawerToggleCheck(
                boolean opened, boolean accidentallyClosed,
                double drawerChangedFrac, double drawerMeanDiff,
                int newYellowPixels, int lostYellowPixels, double detectedDrawerTopY) {
            this.opened = opened;
            this.accidentallyClosed = accidentallyClosed;
            this.drawerChangedFrac = drawerChangedFrac;
            this.drawerMeanDiff = drawerMeanDiff;
            this.newYellowPixels = newYellowPixels;
            this.lostYellowPixels = lostYellowPixels;
            this.detectedDrawerTopY = detectedDrawerTopY;
        }
    }

    public static DrawerToggleCheck verifyDrawerOpenedTransitionDownsampled(
            int[] beforeDs, int[] afterDs, int dsW, int dsH, int ds, IslandProfile profile) {
        if (beforeDs == null || afterDs == null || beforeDs.length != afterDs.length) {
            return new DrawerToggleCheck(false, false, 0.0, 0.0, 0, 0, profile.bottomDrawerY);
        }
        int bx1 = Math.max(0, (int) ((profile.width * 0.18) / ds));
        int bx2 = Math.min(dsW, (int) ((profile.width * 0.82) / ds));
        int by1 = Math.max(0, (int) ((profile.height * 0.77) / ds));
        int by2 = Math.min(dsH, (int) ((profile.height * 0.885) / ds));
        int changed = 0;
        int total = 0;
        double diffSum = 0.0;
        for (int dy = by1; dy < by2; dy += 2) {
            int row = dy * dsW;
            for (int dx = bx1; dx < bx2; dx += 2) {
                double d = Math.sqrt(rgbDistSq(beforeDs[row + dx], afterDs[row + dx]));
                diffSum += d;
                if (d >= 40.0) changed++;
                total++;
            }
        }
        double changedFrac = total > 0 ? (double) changed / total : 0.0;
        double meanDiff = total > 0 ? diffSum / total : 0.0;

        // Count newly appeared vs disappeared yellow grid pixels across the island body
        int ix1 = Math.max(0, (int) ((profile.width * 0.16) / ds));
        int ix2 = Math.min(dsW, (int) ((profile.width * 0.84) / ds));
        int iy1 = Math.max(0, (int) ((profile.height * 0.22) / ds));
        int iy2 = Math.min(dsH, (int) ((profile.height * 0.70) / ds));
        int newY = 0;
        int lostY = 0;
        for (int dy = iy1; dy < iy2; dy++) {
            int row = dy * dsW;
            for (int dx = ix1; dx < ix2; dx++) {
                int ca = beforeDs[row + dx];
                int cb = afterDs[row + dx];
                boolean ya = isYellowGridPixel((ca >> 16) & 0xFF, (ca >> 8) & 0xFF, ca & 0xFF);
                boolean yb = isYellowGridPixel((cb >> 16) & 0xFF, (cb >> 8) & 0xFF, cb & 0xFF);
                if (!ya && yb) newY++;
                else if (ya && !yb) lostY++;
            }
        }

        // Locate actual top edge of the opened drawer from row-wise transition diff
        double detectedTopY = profile.bottomDrawerY;
        int tx1 = Math.max(0, (int) ((profile.width * 0.20) / ds));
        int tx2 = Math.min(dsW, (int) ((profile.width * 0.80) / ds));
        int ty1 = Math.max(0, (int) ((profile.height * 0.65) / ds));
        int ty2 = Math.min(dsH, (int) ((profile.height * 0.84) / ds));
        boolean foundTop = false;
        for (int dy = ty1; dy < ty2; dy++) {
            int row = dy * dsW;
            int rChg = 0, rTot = 0;
            for (int dx = tx1; dx < tx2; dx += 2) {
                if (rgbDistSq(beforeDs[row + dx], afterDs[row + dx]) >= 38 * 38) rChg++;
                rTot++;
            }
            if (rTot > 0 && ((double) rChg / rTot) >= 0.36) {
                detectedTopY = dy * ds;
                foundTop = true;
                break;
            }
        }
        if (!foundTop) {
            int hRow = findHorizontalDrawerTopRowDownsampled(afterDs, dsW, dsH, ds, profile);
            if (hRow >= 0) detectedTopY = hRow * ds;
        }

        boolean afterDrawerOpen = isInventoryDrawerOpenDownsampled(afterDs, dsW, dsH, ds, profile);
        boolean opened = afterDrawerOpen
                || (changedFrac >= 0.34 && meanDiff >= 25.0 && lostY <= newY + 60)
                || (newY >= 160 && meanDiff >= 16.0);
        boolean accidentallyClosed = !afterDrawerOpen
                && changedFrac >= 0.32 && lostY >= newY + 120;
        return new DrawerToggleCheck(opened, accidentallyClosed, changedFrac, meanDiff, newY, lostY, detectedTopY);
    }

    public static IslandProfile calibrateFromGridDiffDownsampled(
            int[] closedDs, int[] openDs, int dsW, int dsH, int ds, IslandProfile base) {
        if (closedDs != null && openDs != null && closedDs.length == openDs.length) {
            int x1 = Math.max(0, (int) ((base.width * 0.03) / ds));
            int x2 = Math.min(dsW, (int) ((base.width * 0.97) / ds));
            int y1 = Math.max(0, (int) (Math.max(base.topHeaderY, base.height * 0.11) / ds));
            int y2 = Math.min(dsH, (int) (Math.min(base.bottomDrawerY - 20.0, base.height * 0.78) / ds));
            if (x2 > x1 + 4 && y2 > y1 + 4) {
                boolean[] diffY = new boolean[dsW * dsH];
                for (int dy = y1; dy < y2; dy++) {
                    int row = dy * dsW;
                    for (int dx = x1; dx < x2; dx++) {
                        int idx = row + dx;
                        int ca = closedDs[idx], cb = openDs[idx];
                        if (!isYellowGridPixel((ca >> 16) & 0xFF, (ca >> 8) & 0xFF, ca & 0xFF)
                                && isYellowGridPixel((cb >> 16) & 0xFF, (cb >> 8) & 0xFF, cb & 0xFF)) {
                            diffY[idx] = true;
                        }
                    }
                }
                List<Integer> xs = new ArrayList<>();
                List<Integer> ys = new ArrayList<>();
                for (int dy = y1 + 1; dy < y2 - 1; dy++) {
                    int row = dy * dsW;
                    for (int dx = x1 + 1; dx < x2 - 1; dx++) {
                        int idx = row + dx;
                        if (!diffY[idx]) continue;
                        if (diffY[idx - 1] || diffY[idx + 1] || diffY[idx - dsW] || diffY[idx + dsW]
                                || diffY[idx - dsW - 1] || diffY[idx - dsW + 1]
                                || diffY[idx + dsW - 1] || diffY[idx + dsW + 1]) {
                            xs.add(dx * ds);
                            ys.add(dy * ds);
                        }
                    }
                }
                if (xs.size() >= 48) {
                    Collections.sort(xs);
                    Collections.sort(ys);
                    int n = xs.size();
                    double xLo = xs.get((int) (n * 0.002));
                    double xHi = xs.get(Math.min(n - 1, (int) (n * 0.998)));
                    double yLo = ys.get((int) (n * 0.002));
                    double yHi = ys.get(Math.min(n - 1, (int) (n * 0.998)));
                    if ((xHi - xLo) > base.sx * 2.88 || (yHi - yLo) > base.sy * 2.88) {
                        return buildCalibratedProfileFromSpan(base, xLo, xHi, yLo, yHi, 2.64);
                    }
                    return base;
                }
            }
        }
        return autoCalibrateIslandBoundsDownsampled(openDs, dsW, dsH, ds, base);
    }

    public static double[] estimateCameraShiftDownsampled(
            int[] refDs, int[] curDs, int dsW, int dsH, int ds,
            double centerScreenX, double centerScreenY, int maxShiftPx) {
        if (refDs == null || curDs == null || refDs.length != curDs.length) {
            return new double[] { 0.0, 0.0, 999.0 };
        }
        int cx = (int) Math.round(centerScreenX / ds);
        int cy = (int) Math.round(centerScreenY / ds);
        int half = 18; // 36x36 downsampled patch (~72x72 full px)
        int maxS = Math.max(8, maxShiftPx / Math.max(1, ds));
        if (cx - half < 0 || cx + half >= dsW || cy - half < 0 || cy + half >= dsH) {
            return new double[] { 0.0, 0.0, 999.0 };
        }

        int bestDx = 0, bestDy = 0;
        double bestMad = Double.POSITIVE_INFINITY;
        // Coarse pass (step 4 ds-px, subsample patch by 2)
        for (int sdy = -maxS; sdy <= maxS; sdy += 4) {
            if (cy + sdy - half < 0 || cy + sdy + half >= dsH) continue;
            for (int sdx = -maxS; sdx <= maxS; sdx += 4) {
                if (cx + sdx - half < 0 || cx + sdx + half >= dsW) continue;
                long sum = 0L;
                int cnt = 0;
                for (int py = -half; py <= half; py += 2) {
                    int rRow = (cy + py) * dsW;
                    int cRow = (cy + sdy + py) * dsW;
                    for (int px = -half; px <= half; px += 2) {
                        int ca = refDs[rRow + cx + px];
                        int cb = curDs[cRow + cx + sdx + px];
                        sum += Math.abs(((ca >> 16) & 0xFF) - ((cb >> 16) & 0xFF))
                                + Math.abs(((ca >> 8) & 0xFF) - ((cb >> 8) & 0xFF))
                                + Math.abs((ca & 0xFF) - (cb & 0xFF));
                        cnt++;
                    }
                }
                double mad = cnt > 0 ? (double) sum / (cnt * 3.0) : 999.0;
                if (mad < bestMad) {
                    bestMad = mad;
                    bestDx = sdx;
                    bestDy = sdy;
                }
            }
        }

        // Fine refinement (+/-4 ds-px, step 1 ds-px)
        int fCenterX = bestDx, fCenterY = bestDy;
        for (int sdy = fCenterY - 4; sdy <= fCenterY + 4; sdy++) {
            if (Math.abs(sdy) > maxS || cy + sdy - half < 0 || cy + sdy + half >= dsH) continue;
            for (int sdx = fCenterX - 4; sdx <= fCenterX + 4; sdx++) {
                if (Math.abs(sdx) > maxS || cx + sdx - half < 0 || cx + sdx + half >= dsW) continue;
                long sum = 0L;
                int cnt = 0;
                for (int py = -half; py <= half; py += 2) {
                    int rRow = (cy + py) * dsW;
                    int cRow = (cy + sdy + py) * dsW;
                    for (int px = -half; px <= half; px += 2) {
                        int ca = refDs[rRow + cx + px];
                        int cb = curDs[cRow + cx + sdx + px];
                        sum += Math.abs(((ca >> 16) & 0xFF) - ((cb >> 16) & 0xFF))
                                + Math.abs(((ca >> 8) & 0xFF) - ((cb >> 8) & 0xFF))
                                + Math.abs((ca & 0xFF) - (cb & 0xFF));
                        cnt++;
                    }
                }
                double mad = cnt > 0 ? (double) sum / (cnt * 3.0) : 999.0;
                if (mad < bestMad) {
                    bestMad = mad;
                    bestDx = sdx;
                    bestDy = sdy;
                }
            }
        }
        return new double[] { bestDx * (double) ds, bestDy * (double) ds, bestMad };
    }

    public static double[] findBottomLeftEditButtonDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile) {
        int x1 = Math.max(0, (int) ((profile.width * 0.03) / ds));
        int x2 = Math.min(dsW, (int) ((profile.width * 0.22) / ds));
        int y1 = Math.max(0, (int) ((profile.height * 0.845) / ds));
        int y2 = Math.min(dsH, (int) ((profile.height * 0.95) / ds));
        if (x2 <= x1 + 4 || y2 <= y1 + 4) return null;

        int maxS = Math.max(32, (x2 - x1) * (y2 - y1) + 16);
        int[] br = new int[maxS];
        int[] bg = new int[maxS];
        int[] bb = new int[maxS];
        int sCnt = 0;
        for (int dy = y1; dy < y2; dy += 2) {
            int row = dy * dsW;
            for (int dx = x1; dx < x2 && sCnt < maxS; dx += 2) {
                int c = dsArgb[row + dx];
                br[sCnt] = (c >> 16) & 0xFF;
                bg[sCnt] = (c >> 8) & 0xFF;
                bb[sCnt] = c & 0xFF;
                sCnt++;
            }
        }
        if (sCnt < 12) return null;
        Arrays.sort(br, 0, sCnt);
        Arrays.sort(bg, 0, sCnt);
        Arrays.sort(bb, 0, sCnt);
        int bgR = br[sCnt / 2], bgG = bg[sCnt / 2], bgB = bb[sCnt / 2];

        boolean[] mask = new boolean[dsW * dsH];
        List<Integer> pts = new ArrayList<>();
        for (int dy = y1; dy < y2; dy++) {
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx++) {
                int c = dsArgb[row + dx];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                double d = Math.sqrt((r - bgR) * (r - bgR) + (g - bgG) * (g - bgG) + (b - bgB) * (b - bgB));
                if (d > 38.0) {
                    int idx = row + dx;
                    mask[idx] = true;
                    pts.add(idx);
                }
            }
        }
        if (pts.size() < 12) return null;

        boolean[] visited = new boolean[dsW * dsH];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int dsArea = ds * ds;
        double minArea = Math.pow(profile.width * 0.028, 2);
        double maxArea = Math.pow(profile.width * 0.14, 2);
        double bestScore = -1.0;
        double bestX = 0.0, bestY = 0.0;

        for (int seed : pts) {
            if (visited[seed]) continue;
            visited[seed] = true;
            q.clear();
            q.add(seed);
            int cnt = 0;
            double sx = 0.0, sy = 0.0;
            int minX = dsW, maxX = 0, minY = dsH, maxY = 0;
            while (!q.isEmpty()) {
                int cur = q.poll();
                int cx = cur % dsW;
                int cy = cur / dsW;
                cnt++;
                sx += cx;
                sy += cy;
                if (cx < minX) minX = cx;
                if (cx > maxX) maxX = cx;
                if (cy < minY) minY = cy;
                if (cy > maxY) maxY = cy;
                if (cx + 1 < x2 && mask[cur + 1] && !visited[cur + 1]) {
                    visited[cur + 1] = true;
                    q.add(cur + 1);
                }
                if (cx - 1 >= x1 && mask[cur - 1] && !visited[cur - 1]) {
                    visited[cur - 1] = true;
                    q.add(cur - 1);
                }
                if (cy + 1 < y2 && mask[cur + dsW] && !visited[cur + dsW]) {
                    visited[cur + dsW] = true;
                    q.add(cur + dsW);
                }
                if (cy - 1 >= y1 && mask[cur - dsW] && !visited[cur - dsW]) {
                    visited[cur - dsW] = true;
                    q.add(cur - dsW);
                }
            }
            double origArea = cnt * dsArea;
            if (origArea < minArea || origArea > maxArea) continue;
            double bw = (maxX - minX + 1) * ds;
            double bh = (maxY - minY + 1) * ds;
            double aspect = bw / Math.max(1.0, bh);
            if (aspect < 0.55 || aspect > 1.75) continue;
            double cxPx = (sx / cnt) * ds;
            double cyPx = (sy / cnt) * ds;
            // Prefer compact circular/square icon buttons closer to lower-left (0.11*W, 0.90*H)
            double distHint = Math.hypot((cxPx - profile.width * 0.11) / profile.width,
                    (cyPx - profile.height * 0.90) / profile.height);
            double score = origArea / (1.0 + 4.0 * distHint);
            if (score > bestScore) {
                bestScore = score;
                bestX = cxPx;
                bestY = cyPx;
            }
        }
        return bestScore > 0.0 ? new double[] { bestX, bestY } : null;
    }

    public static double meanLocalPatchDiffDownsampled(
            int[] a, int[] b, int dsW, int dsH, int ds, double screenX, double screenY, double radiusPx) {
        if (a == null || b == null || a.length != b.length) return 0.0;
        int cx = (int) Math.round(screenX / ds);
        int cy = (int) Math.round(screenY / ds);
        int rad = Math.max(2, (int) Math.round(radiusPx / ds));
        int x1 = Math.max(0, cx - rad);
        int x2 = Math.min(dsW - 1, cx + rad);
        int y1 = Math.max(0, cy - rad);
        int y2 = Math.min(dsH - 1, cy + rad);
        double sum = 0.0;
        int cnt = 0;
        for (int dy = y1; dy <= y2; dy++) {
            int row = dy * dsW;
            for (int dx = x1; dx <= x2; dx++) {
                int ca = a[row + dx];
                int cb = b[row + dx];
                int dr = ((ca >> 16) & 0xFF) - ((cb >> 16) & 0xFF);
                int dg = ((ca >> 8) & 0xFF) - ((cb >> 8) & 0xFF);
                int db = (ca & 0xFF) - (cb & 0xFF);
                sum += Math.sqrt(dr * dr + dg * dg + db * db);
                cnt++;
            }
        }
        return cnt > 0 ? sum / cnt : 0.0;
    }

    public static double meanRegionDiffDownsampled(
            int[] a, int[] b, int dsW, int dsH,
            double x1Frac, double y1Frac, double x2Frac, double y2Frac) {
        if (a == null || b == null || a.length != b.length) return 0.0;
        int x1 = Math.max(0, (int) (dsW * x1Frac));
        int x2 = Math.min(dsW, (int) (dsW * x2Frac));
        int y1 = Math.max(0, (int) (dsH * y1Frac));
        int y2 = Math.min(dsH, (int) (dsH * y2Frac));
        double sum = 0.0;
        int cnt = 0;
        for (int dy = y1; dy < y2; dy += 2) {
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx += 2) {
                int ca = a[row + dx];
                int cb = b[row + dx];
                int dr = ((ca >> 16) & 0xFF) - ((cb >> 16) & 0xFF);
                int dg = ((ca >> 8) & 0xFF) - ((cb >> 8) & 0xFF);
                int db = (ca & 0xFF) - (cb & 0xFF);
                sum += Math.sqrt(dr * dr + dg * dg + db * db);
                cnt++;
            }
        }
        return cnt > 0 ? sum / cnt : 0.0;
    }

    public static List<DetectedDrawerSlot> detectDrawerSlotsDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile, int numCols) {
        int drawerTop = (int) profile.bottomDrawerY;
        int drawerH = Math.max(120, profile.height - drawerTop);
        int y1 = Math.max(0, (int) ((drawerTop + drawerH * 0.06) / ds));
        int y2 = Math.min(dsH, Math.min((int) ((profile.height * 0.888) / ds), (int) ((drawerTop + drawerH * 0.82) / ds)));
        int x1 = Math.max(0, (int) ((profile.width * 0.06) / ds));
        int x2 = Math.min(dsW, (int) ((profile.width * 0.94) / ds));
        if (x2 <= x1 + 4 || y2 <= y1 + 4) return Collections.emptyList();

        // 1. Estimate median tray/card background RGB across entire drawer strip
        int maxSamples = Math.max(32, ((x2 - x1) * (y2 - y1)) / 2 + 32);
        int[] br = new int[maxSamples];
        int[] bg = new int[maxSamples];
        int[] bb = new int[maxSamples];
        int sCnt = 0;
        for (int y = y1; y < y2; y++) {
            int row = y * dsW;
            for (int x = x1; x < x2; x++) {
                if (((x + y) & 1) == 0 && sCnt < maxSamples) {
                    int c = dsArgb[row + x];
                    br[sCnt] = (c >> 16) & 0xFF;
                    bg[sCnt] = (c >> 8) & 0xFF;
                    bb[sCnt] = c & 0xFF;
                    sCnt++;
                }
            }
        }
        if (sCnt < 16) return Collections.emptyList();
        Arrays.sort(br, 0, sCnt);
        Arrays.sort(bg, 0, sCnt);
        Arrays.sort(bb, 0, sCnt);
        int mid = sCnt / 2;
        int bgR = br[mid], bgG = bg[mid], bgB = bb[mid];

        // 2. Threshold foreground icon pixels and strip thin 1px card outline borders
        boolean[] rawFg = new boolean[dsW * dsH];
        for (int y = y1; y < y2; y++) {
            int row = y * dsW;
            for (int x = x1; x < x2; x++) {
                int c = dsArgb[row + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                double d = Math.sqrt((r - bgR) * (r - bgR) + (g - bgG) * (g - bgG) + (b - bgB) * (b - bgB));
                if (d > 30.0) {
                    rawFg[row + x] = true;
                }
            }
        }

        boolean[] fgMask = new boolean[dsW * dsH];
        List<Integer> fgPts = new ArrayList<>();
        for (int y = y1 + 1; y < y2 - 1; y++) {
            int row = y * dsW;
            for (int x = x1 + 1; x < x2 - 1; x++) {
                int idx = row + x;
                if (!rawFg[idx]) continue;
                int nb = 0;
                if (rawFg[idx - 1]) nb++;
                if (rawFg[idx + 1]) nb++;
                if (rawFg[idx - dsW]) nb++;
                if (rawFg[idx + dsW]) nb++;
                if (rawFg[idx - dsW - 1]) nb++;
                if (rawFg[idx - dsW + 1]) nb++;
                if (rawFg[idx + dsW - 1]) nb++;
                if (rawFg[idx + dsW + 1]) nb++;
                if (nb >= 3) {
                    fgMask[idx] = true;
                    fgPts.add(idx);
                }
            }
        }

        // 3. 4-connected BFS sprite components
        boolean[] visited = new boolean[dsW * dsH];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        // [sumX, sumY, sumR, sumG, sumB, count, minX, maxX, minY, maxY]
        List<double[]> comps = new ArrayList<>();
        int dsArea = ds * ds;
        double maxIconW = profile.width * 0.30;

        for (int seed : fgPts) {
            if (visited[seed]) continue;
            visited[seed] = true;
            q.clear();
            q.add(seed);
            int cnt = 0;
            double sx = 0.0, sy = 0.0, sr = 0.0, sg = 0.0, sb = 0.0;
            int minX = dsW, maxX = 0, minY = dsH, maxY = 0;
            while (!q.isEmpty()) {
                int cur = q.poll();
                int cx = cur % dsW;
                int cy = cur / dsW;
                int c = dsArgb[cur];
                cnt++;
                sx += cx;
                sy += cy;
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
                if (cx < minX) minX = cx;
                if (cx > maxX) maxX = cx;
                if (cy < minY) minY = cy;
                if (cy > maxY) maxY = cy;

                if (cx + 1 < x2 && fgMask[cur + 1] && !visited[cur + 1]) {
                    visited[cur + 1] = true;
                    q.add(cur + 1);
                }
                if (cx - 1 >= x1 && fgMask[cur - 1] && !visited[cur - 1]) {
                    visited[cur - 1] = true;
                    q.add(cur - 1);
                }
                if (cy + 1 < y2 && fgMask[cur + dsW] && !visited[cur + dsW]) {
                    visited[cur + dsW] = true;
                    q.add(cur + dsW);
                }
                if (cy - 1 >= y1 && fgMask[cur - dsW] && !visited[cur - dsW]) {
                    visited[cur - dsW] = true;
                    q.add(cur - dsW);
                }
            }
            int origArea = cnt * dsArea;
            double bwPx = (maxX - minX + 1) * ds;
            if (origArea < 120 || bwPx >= maxIconW) continue;
            comps.add(new double[] { sx, sy, sr, sg, sb, cnt, minX, maxX, minY, maxY });
        }

        // 4. Agglomeratively merge nearby sprite parts within the same card (keeps multi-row 12-slot rows distinct)
        double mergeDistPx = Math.max(34.0, Math.min(56.0, profile.width * 0.044));
        boolean mergedAny = true;
        while (mergedAny) {
            mergedAny = false;
            for (int i = 0; i < comps.size(); i++) {
                double[] a = comps.get(i);
                double ax = (a[0] / a[5]) * ds;
                double ay = (a[1] / a[5]) * ds;
                for (int j = i + 1; j < comps.size(); j++) {
                    double[] b = comps.get(j);
                    double bx = (b[0] / b[5]) * ds;
                    double by = (b[1] / b[5]) * ds;
                    if (Math.hypot(ax - bx, ay - by) <= mergeDistPx) {
                        double newMinX = Math.min(a[6], b[6]);
                        double newMaxX = Math.max(a[7], b[7]);
                        if ((newMaxX - newMinX + 1) * ds < profile.width * 0.28) {
                            a[0] += b[0];
                            a[1] += b[1];
                            a[2] += b[2];
                            a[3] += b[3];
                            a[4] += b[4];
                            a[5] += b[5];
                            a[6] = newMinX;
                            a[7] = newMaxX;
                            a[8] = Math.min(a[8], b[8]);
                            a[9] = Math.max(a[9], b[9]);
                            comps.remove(j);
                            mergedAny = true;
                            break;
                        }
                    }
                }
                if (mergedAny) break;
            }
        }

        // 5. Filter valid icon clusters, deduplicate in 2D (supports both 1-row and 12-slot 6x2/4x3 grids),
        // and sort top-to-bottom row-banded, left-to-right.
        comps.sort((a, b) -> Double.compare(b[5], a[5]));
        List<double[]> kept = new ArrayList<>();
        double minSep2D = Math.max(48.0, profile.width * 0.060);
        for (double[] cl : comps) {
            double origArea = cl[5] * dsArea;
            double bwPx = (cl[7] - cl[6] + 1) * ds;
            double bhPx = (cl[9] - cl[8] + 1) * ds;
            if (origArea < 160.0 || bwPx < 14.0 || bhPx < 16.0) continue;
            double cxPx = (cl[0] / cl[5]) * ds;
            double cyPx = (cl[1] / cl[5]) * ds;
            boolean tooClose = false;
            for (double[] ex : kept) {
                double exX = (ex[0] / ex[5]) * ds;
                double exY = (ex[1] / ex[5]) * ds;
                if (Math.hypot(cxPx - exX, cyPx - exY) < minSep2D) {
                    tooClose = true;
                    break;
                }
            }
            if (!tooClose) kept.add(cl);
        }

        final double rowBandH = Math.max(46.0, drawerH * 0.22);
        kept.sort((a, b) -> {
            int rowA = (int) Math.round((((a[1] / a[5]) * ds) - drawerTop) / rowBandH);
            int rowB = (int) Math.round((((b[1] / b[5]) * ds) - drawerTop) / rowBandH);
            if (rowA != rowB) return Integer.compare(rowA, rowB);
            return Double.compare((a[0] / a[5]) * ds, (b[0] / b[5]) * ds);
        });
        List<DetectedDrawerSlot> slots = new ArrayList<>(kept.size());
        for (int idx = 0; idx < kept.size(); idx++) {
            double[] cl = kept.get(idx);
            double cnt = cl[5];
            double sx = (cl[0] / cnt) * ds;
            double sy = (cl[1] / cnt) * ds;
            String colFam = classifyRgbFamily(cl[2] / cnt, cl[3] / cnt, cl[4] / cnt);
            double conf = Math.min(1.0, (cnt * dsArea) / 1400.0);
            slots.add(new DetectedDrawerSlot(idx, sx, sy, colFam, conf));
        }
        return slots;
    }

    public static IslandProfile autoCalibrateIslandBoundsDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile base) {
        int x1 = Math.max(0, (int) ((base.width * 0.03) / ds));
        int x2 = Math.min(dsW, (int) ((base.width * 0.97) / ds));
        int y1 = Math.max(0, (int) (Math.max(base.topHeaderY, base.height * 0.11) / ds));
        int y2 = Math.min(dsH, (int) (Math.min(base.bottomDrawerY - 24.0, base.height * 0.74) / ds));
        if (x2 <= x1 + 4 || y2 <= y1 + 4) return base;

        boolean[] yMask = new boolean[dsW * dsH];
        for (int dy = y1; dy < y2; dy++) {
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx++) {
                int c = dsArgb[row + dx];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (isYellowGridPixel(r, g, b)) {
                    yMask[row + dx] = true;
                }
            }
        }

        List<Integer> xs = new ArrayList<>();
        List<Integer> ys = new ArrayList<>();
        for (int dy = y1 + 1; dy < y2 - 1; dy++) {
            int row = dy * dsW;
            for (int dx = x1 + 1; dx < x2 - 1; dx++) {
                int idx = row + dx;
                if (!yMask[idx]) continue;
                boolean hasNb = yMask[idx - 1] || yMask[idx + 1]
                        || yMask[idx - dsW] || yMask[idx + dsW]
                        || yMask[idx - dsW - 1] || yMask[idx - dsW + 1]
                        || yMask[idx + dsW - 1] || yMask[idx + dsW + 1];
                if (hasNb) {
                    xs.add(dx * ds);
                    ys.add(dy * ds);
                }
            }
        }
        if (xs.size() >= 48) {
            Collections.sort(xs);
            Collections.sort(ys);
            int n = xs.size();
            // Isometric diamond tips taper quadratically (0.5*t^2 area), so 0.2%..99.8% spans ~2.64 * sx
            double xLo = xs.get((int) (n * 0.002));
            double xHi = xs.get(Math.min(n - 1, (int) (n * 0.998)));
            double yLo = ys.get((int) (n * 0.002));
            double yHi = ys.get(Math.min(n - 1, (int) (n * 0.998)));
            double spanX = xHi - xLo;
            double spanY = yHi - yLo;

            if (spanX > base.sx * 2.88 || spanY > base.sy * 2.88) {
                return buildCalibratedProfileFromSpan(base, xLo, xHi, yLo, yHi, 2.64);
            }
            return base;
        }

        // Fallback: calibrate directly from non-ocean island landmass silhouette (works even with 0 yellow grid lines!)
        int[] ocean = sampleUpperOceanRef(dsArgb, dsW, dsH, ds, base, 0.20, 0.38);
        if (ocean == null) {
            ocean = sampleUpperOceanRef(dsArgb, dsW, dsH, ds, base, 0.42, 0.58);
        }
        if (ocean == null) return base;
        int oceanArgb = (ocean[0] << 16) | (ocean[1] << 8) | ocean[2];

        int lx1 = Math.max(1, (int) ((base.width * 0.06) / ds));
        int lx2 = Math.min(dsW - 1, (int) ((base.width * 0.94) / ds));
        int ly1 = Math.max(1, (int) (Math.max(base.topHeaderY, base.height * 0.12) / ds));
        int ly2 = Math.min(dsH - 1, (int) (Math.min(base.bottomDrawerY - 28.0, base.height * 0.73) / ds));
        if (lx2 <= lx1 + 4 || ly2 <= ly1 + 4) return base;

        List<Integer> landXs = new ArrayList<>();
        List<Integer> landYs = new ArrayList<>();
        final int landThreshSq = 38 * 38;
        for (int dy = ly1; dy < ly2; dy += 2) {
            int row = dy * dsW;
            for (int dx = lx1; dx < lx2; dx += 2) {
                int idx = row + dx;
                if (rgbDistSq(dsArgb[idx], oceanArgb) <= landThreshSq) continue;
                int nb = 0;
                if (rgbDistSq(dsArgb[idx - 1], oceanArgb) > landThreshSq) nb++;
                if (rgbDistSq(dsArgb[idx + 1], oceanArgb) > landThreshSq) nb++;
                if (rgbDistSq(dsArgb[idx - dsW], oceanArgb) > landThreshSq) nb++;
                if (rgbDistSq(dsArgb[idx + dsW], oceanArgb) > landThreshSq) nb++;
                if (nb >= 3) {
                    landXs.add(dx * ds);
                    landYs.add(dy * ds);
                }
            }
        }
        if (landXs.size() < 200) return base;
        Collections.sort(landXs);
        Collections.sort(landYs);
        int ln = landXs.size();
        double xLo = landXs.get((int) (ln * 0.015));
        double xHi = landXs.get(Math.min(ln - 1, (int) (ln * 0.985)));
        double yLo = landYs.get((int) (ln * 0.015));
        double yHi = landYs.get(Math.min(ln - 1, (int) (ln * 0.985)));
        double spanX = xHi - xLo;
        double spanY = yHi - yLo;
        if (spanX > base.sx * 2.92 || spanY > base.sy * 2.92) {
            return buildCalibratedProfileFromSpan(base, xLo, xHi, yLo, yHi, 2.52);
        }
        return base;
    }

    private static IslandProfile buildCalibratedProfileFromSpan(
            IslandProfile base, double xLo, double xHi, double yLo, double yHi, double spanDivisor) {
        double spanX = xHi - xLo;
        double spanY = yHi - yLo;
        double newCx = 0.5 * (xLo + xHi);
        double maxSafeSx = Math.max(base.sx, base.width * 0.345);
        double safeTop = Math.max(base.topHeaderY + base.height * 0.012, base.height * 0.11);
        double safeBot = base.bottomDrawerY - Math.max(24.0, base.height * 0.018);
        double maxSafeSy = Math.max(base.sy, (safeBot - safeTop) / 2.817);
        double newSx = Math.max(base.sx, Math.min(maxSafeSx, spanX / spanDivisor));
        double newSy = Math.max(base.sy, Math.min(maxSafeSy, spanY / spanDivisor));
        double minSafeCy = safeTop + newSy * 1.36;
        double maxSafeCy = safeBot - newSy * 1.41;
        double newCy = (minSafeCy <= maxSafeCy)
                ? Math.max(minSafeCy, Math.min(maxSafeCy, 0.5 * (yLo + yHi)))
                : 0.5 * (safeTop + safeBot);
        return base.withBounds(newCx, newCy, newSx, newSy);
    }

    private static int rgbDistSq(int c1, int c2) {
        int dr = ((c1 >> 16) & 0xFF) - ((c2 >> 16) & 0xFF);
        int dg = ((c1 >> 8) & 0xFF) - ((c2 >> 8) & 0xFF);
        int db = (c1 & 0xFF) - (c2 & 0xFF);
        return dr * dr + dg * dg + db * db;
    }

    public static List<DetectedIslandItem> detectPlacedIslandBlobsDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile, int maxItems) {
        int x1 = Math.max(0, (int) ((profile.cx - profile.sx * 1.42) / ds));
        int x2 = Math.min(dsW, (int) ((profile.cx + profile.sx * 1.42) / ds));
        int y1 = Math.max(0, (int) ((profile.cy - profile.sy * 1.42) / ds));
        int y2 = Math.min(dsH, (int) (Math.min(profile.bottomDrawerY - 8.0, profile.cy + profile.sy * 1.42) / ds));
        if (x2 <= x1 + 4 || y2 <= y1 + 4) return Collections.emptyList();

        boolean[] validMask = new boolean[dsW * dsH];
        boolean[] outsideIsland = new boolean[dsW * dsH];
        int maxS = Math.max(32, (x2 - x1) * (y2 - y1) / 2 + 32);
        int[] rSamples = new int[maxS];
        int[] gSamples = new int[maxS];
        int[] bSamples = new int[maxS];
        int sampleCount = 0;

        // Quantized 8x8x8 RGB histogram on locally smooth non-yellow pixels to recover true ground turf
        // Prefer inner 84% island core so any slight shoreline overshoot never corrupts modal turf RGB!
        int[] innerHist = new int[512];
        int[] innerSmoothR = new int[maxS];
        int[] innerSmoothG = new int[maxS];
        int[] innerSmoothB = new int[maxS];
        int[] innerSmoothBin = new int[maxS];
        int innerSmoothCount = 0;

        int[] hist = new int[512];
        int[] smoothR = new int[maxS];
        int[] smoothG = new int[maxS];
        int[] smoothB = new int[maxS];
        int[] smoothBin = new int[maxS];
        int smoothCount = 0;

        for (int dy = y1; dy < y2; dy++) {
            double sy = dy * ds;
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx++) {
                double sx = dx * ds;
                double[] uv = profile.screenToIsland(sx, sy);
                int idx = row + dx;
                double seNorm = profile.superellipseNorm(uv[0], uv[1]);
                if (seNorm > profile.islandRadius * 1.02) {
                    outsideIsland[idx] = true;
                }
                if (!profile.isValidSpot(uv[0], uv[1], 0.026, 0.014)) continue;
                validMask[idx] = true;
                if (((dx + dy) & 1) == 0 && sampleCount < maxS) {
                    int c = dsArgb[idx];
                    int r = (c >> 16) & 0xFF;
                    int g = (c >> 8) & 0xFF;
                    int b = c & 0xFF;
                    if (!isYellowGridPixel(r, g, b)) {
                        rSamples[sampleCount] = r;
                        gSamples[sampleCount] = g;
                        bSamples[sampleCount] = b;
                        sampleCount++;
                        if (dx > x1 && dx + 1 < x2 && dy > y1 && dy + 1 < y2 && smoothCount < maxS) {
                            int cL = dsArgb[idx - 1], cR = dsArgb[idx + 1];
                            int cU = dsArgb[idx - dsW], cD = dsArgb[idx + dsW];
                            int grad = Math.abs(((cR >> 16) & 0xFF) - ((cL >> 16) & 0xFF))
                                    + Math.abs(((cR >> 8) & 0xFF) - ((cL >> 8) & 0xFF))
                                    + Math.abs((cR & 0xFF) - (cL & 0xFF))
                                    + Math.abs(((cD >> 16) & 0xFF) - ((cU >> 16) & 0xFF))
                                    + Math.abs(((cD >> 8) & 0xFF) - ((cU >> 8) & 0xFF))
                                    + Math.abs((cD & 0xFF) - (cU & 0xFF));
                            if (grad < 48) {
                                int bin = ((r >> 5) << 6) | ((g >> 5) << 3) | (b >> 5);
                                hist[bin]++;
                                smoothR[smoothCount] = r;
                                smoothG[smoothCount] = g;
                                smoothB[smoothCount] = b;
                                smoothBin[smoothCount] = bin;
                                smoothCount++;
                                if (seNorm <= profile.islandRadius * 0.84 && innerSmoothCount < maxS) {
                                    innerHist[bin]++;
                                    innerSmoothR[innerSmoothCount] = r;
                                    innerSmoothG[innerSmoothCount] = g;
                                    innerSmoothB[innerSmoothCount] = b;
                                    innerSmoothBin[innerSmoothCount] = bin;
                                    innerSmoothCount++;
                                }
                            }
                        }
                    }
                }
            }
        }
        if (sampleCount < 20) return Collections.emptyList();

        int[] useHist = innerSmoothCount >= 24 ? innerHist : hist;
        int[] useSR = innerSmoothCount >= 24 ? innerSmoothR : smoothR;
        int[] useSG = innerSmoothCount >= 24 ? innerSmoothG : smoothG;
        int[] useSB = innerSmoothCount >= 24 ? innerSmoothB : smoothB;
        int[] useSBin = innerSmoothCount >= 24 ? innerSmoothBin : smoothBin;
        int useSCount = innerSmoothCount >= 24 ? innerSmoothCount : smoothCount;

        int gr, gg, gb;
        if (useSCount >= 24) {
            int bestBin = 0, bestCount = -1;
            for (int b = 0; b < 512; b++) {
                if (useHist[b] > bestCount) {
                    bestCount = useHist[b];
                    bestBin = b;
                }
            }
            int brBest = (bestBin >> 6) & 7;
            int bgBest = (bestBin >> 3) & 7;
            int bbBest = bestBin & 7;
            int[] mr = new int[useSCount];
            int[] mg = new int[useSCount];
            int[] mb = new int[useSCount];
            int mCnt = 0;
            for (int i = 0; i < useSCount; i++) {
                int bn = useSBin[i];
                int br = (bn >> 6) & 7, bg = (bn >> 3) & 7, bb = bn & 7;
                if (Math.abs(br - brBest) <= 1 && Math.abs(bg - bgBest) <= 1 && Math.abs(bb - bbBest) <= 1) {
                    mr[mCnt] = useSR[i];
                    mg[mCnt] = useSG[i];
                    mb[mCnt] = useSB[i];
                    mCnt++;
                }
            }
            if (mCnt >= 20) {
                Arrays.sort(mr, 0, mCnt);
                Arrays.sort(mg, 0, mCnt);
                Arrays.sort(mb, 0, mCnt);
                gr = mr[mCnt / 2];
                gg = mg[mCnt / 2];
                gb = mb[mCnt / 2];
            } else {
                Arrays.sort(rSamples, 0, sampleCount);
                Arrays.sort(gSamples, 0, sampleCount);
                Arrays.sort(bSamples, 0, sampleCount);
                gr = rSamples[sampleCount / 2];
                gg = gSamples[sampleCount / 2];
                gb = bSamples[sampleCount / 2];
            }
        } else {
            Arrays.sort(rSamples, 0, sampleCount);
            Arrays.sort(gSamples, 0, sampleCount);
            Arrays.sort(bSamples, 0, sampleCount);
            gr = rSamples[sampleCount / 2];
            gg = gSamples[sampleCount / 2];
            gb = bSamples[sampleCount / 2];
        }

        // 0. Exterior ocean/sky backdrop flood-fill: strips any water/sky pixels that entered validMask
        // if calibration slightly exceeds the shoreline, while leaving interior blue/cyan items untouched.
        boolean[] extBackdrop = new boolean[dsW * dsH];
        int[] extSeedArgb = new int[dsW * dsH];
        ArrayDeque<Integer> extQ = new ArrayDeque<>();
        int turfArgb = (gr << 16) | (gg << 8) | gb;
        for (int dy = y1; dy < y2; dy++) {
            int row = dy * dsW;
            boolean onYBorder = (dy == y1 || dy == y2 - 1);
            for (int dx = x1; dx < x2; dx++) {
                int idx = row + dx;
                boolean isSeedPos = onYBorder || dx == x1 || dx == x2 - 1 || (!validMask[idx] && outsideIsland[idx]);
                if (!isSeedPos) continue;
                int c = dsArgb[idx];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (rgbDistSq(c, turfArgb) > 42 * 42 && !isYellowGridPixel(r, g, b)) {
                    extBackdrop[idx] = true;
                    extSeedArgb[idx] = c;
                    extQ.add(idx);
                }
            }
        }
        int[][] extDirs = new int[][] { { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 } };
        while (!extQ.isEmpty()) {
            int cur = extQ.poll();
            int cx = cur % dsW;
            int cy = cur / dsW;
            int curC = dsArgb[cur];
            int seedC = extSeedArgb[cur];
            for (int[] dir : extDirs) {
                int nx = cx + dir[0];
                int ny = cy + dir[1];
                if (nx < x1 || nx >= x2 || ny < y1 || ny >= y2) continue;
                int nIdx = ny * dsW + nx;
                if (extBackdrop[nIdx]) continue;
                int nc = dsArgb[nIdx];
                int nr = (nc >> 16) & 0xFF;
                int ng = (nc >> 8) & 0xFF;
                int nb = nc & 0xFF;
                if (!isYellowGridPixel(nr, ng, nb)) {
                    if (rgbDistSq(nc, turfArgb) > 38 * 38
                            && rgbDistSq(curC, nc) <= 18 * 18
                            && rgbDistSq(seedC, nc) <= 34 * 34) {
                        extBackdrop[nIdx] = true;
                        extSeedArgb[nIdx] = seedC;
                        extQ.add(nIdx);
                    }
                } else {
                    for (int jump = 2; jump <= 3; jump++) {
                        int jx = cx + dir[0] * jump;
                        int jy = cy + dir[1] * jump;
                        if (jx < x1 || jx >= x2 || jy < y1 || jy >= y2) break;
                        int jIdx = jy * dsW + jx;
                        if (extBackdrop[jIdx]) continue;
                        int jc = dsArgb[jIdx];
                        int jr = (jc >> 16) & 0xFF;
                        int jg = (jc >> 8) & 0xFF;
                        int jb = jc & 0xFF;
                        if (!isYellowGridPixel(jr, jg, jb)
                                && rgbDistSq(jc, turfArgb) > 40 * 40
                                && rgbDistSq(seedC, jc) <= 26 * 26) {
                            extBackdrop[jIdx] = true;
                            extSeedArgb[jIdx] = seedC;
                            extQ.add(jIdx);
                            break;
                        }
                    }
                }
            }
        }
        for (int dy = y1; dy < y2; dy++) {
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx++) {
                int idx = row + dx;
                if (extBackdrop[idx]) {
                    validMask[idx] = false;
                }
            }
        }

        // 1. Raw salient foreground threshold (36.0 captures pastel flowers, lanterns, bushes, & statues)
        boolean[] rawFg = new boolean[dsW * dsH];
        boolean[] isYellow = new boolean[dsW * dsH];
        for (int dy = y1; dy < y2; dy++) {
            int row = dy * dsW;
            for (int dx = x1; dx < x2; dx++) {
                int idx = row + dx;
                if (!validMask[idx]) continue;
                int c = dsArgb[idx];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                double d = Math.sqrt((r - gr) * (r - gr) + (g - gg) * (g - gg) + (b - gb) * (b - gb));
                if (d > 36.0) {
                    rawFg[idx] = true;
                    if (isYellowGridPixel(r, g, b)) {
                        isYellow[idx] = true;
                    }
                }
            }
        }

        // 2. 1-pass 3x3 morphological opening: erases thin 1-4px yellow placement-grid lines
        boolean[] eroded = new boolean[dsW * dsH];
        for (int dy = y1 + 1; dy < y2 - 1; dy++) {
            int row = dy * dsW;
            for (int dx = x1 + 1; dx < x2 - 1; dx++) {
                int idx = row + dx;
                if (!rawFg[idx]) continue;
                int nb = 0;
                if (rawFg[idx - 1]) nb++;
                if (rawFg[idx + 1]) nb++;
                if (rawFg[idx - dsW]) nb++;
                if (rawFg[idx + dsW]) nb++;
                if (rawFg[idx - dsW - 1]) nb++;
                if (rawFg[idx - dsW + 1]) nb++;
                if (rawFg[idx + dsW - 1]) nb++;
                if (rawFg[idx + dsW + 1]) nb++;
                int req = isYellow[idx] ? 7 : 5;
                if (nb >= req) {
                    eroded[idx] = true;
                }
            }
        }

        boolean[] fgMask = new boolean[dsW * dsH];
        List<Integer> fgPts = new ArrayList<>();
        for (int dy = y1 + 1; dy < y2 - 1; dy++) {
            int row = dy * dsW;
            for (int dx = x1 + 1; dx < x2 - 1; dx++) {
                int idx = row + dx;
                if (!rawFg[idx]) continue;
                boolean keep = eroded[idx];
                if (!keep && !isYellow[idx]) {
                    keep = eroded[idx - 1] || eroded[idx + 1] || eroded[idx - dsW] || eroded[idx + dsW];
                } else if (!keep) {
                    keep = (eroded[idx - 1] && isYellow[idx - 1])
                            || (eroded[idx + 1] && isYellow[idx + 1])
                            || (eroded[idx - dsW] && isYellow[idx - dsW])
                            || (eroded[idx + dsW] && isYellow[idx + dsW]);
                }
                if (keep) {
                    fgMask[idx] = true;
                    fgPts.add(idx);
                }
            }
        }

        // 3. Color-coherent 4-connected superpixel BFS + whole-sprite isometric tile subdivision + (u, v) NMS
        boolean[] visited = new boolean[dsW * dsH];
        List<DetectedIslandItem> candidates = new ArrayList<>();
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int dsArea = ds * ds;
        int minCompOrigArea = 84;
        int minYellowCompOrigArea = 128;
        final int colorStepMaxSq = 44 * 44;
        double cellW = Math.max(36.0, profile.width * 0.048);
        double cellH = Math.max(28.0, cellW * 0.76);

        for (int seed : fgPts) {
            if (visited[seed]) continue;
            visited[seed] = true;
            q.clear();
            q.add(seed);
            List<Integer> compIdx = new ArrayList<>();
            int minX = dsW, maxX = 0, minY = dsH, maxY = 0;
            while (!q.isEmpty()) {
                int cur = q.poll();
                int cx = cur % dsW;
                int cy = cur / dsW;
                int curColor = dsArgb[cur];
                compIdx.add(cur);
                if (cx < minX) minX = cx;
                if (cx > maxX) maxX = cx;
                if (cy < minY) minY = cy;
                if (cy > maxY) maxY = cy;

                if (cx + 1 < x2 && fgMask[cur + 1] && !visited[cur + 1]
                        && rgbDistSq(curColor, dsArgb[cur + 1]) <= colorStepMaxSq) {
                    visited[cur + 1] = true;
                    q.add(cur + 1);
                }
                if (cx - 1 >= x1 && fgMask[cur - 1] && !visited[cur - 1]
                        && rgbDistSq(curColor, dsArgb[cur - 1]) <= colorStepMaxSq) {
                    visited[cur - 1] = true;
                    q.add(cur - 1);
                }
                if (cy + 1 < y2 && fgMask[cur + dsW] && !visited[cur + dsW]
                        && rgbDistSq(curColor, dsArgb[cur + dsW]) <= colorStepMaxSq) {
                    visited[cur + dsW] = true;
                    q.add(cur + dsW);
                }
                if (cy - 1 >= y1 && fgMask[cur - dsW] && !visited[cur - dsW]
                        && rgbDistSq(curColor, dsArgb[cur - dsW]) <= colorStepMaxSq) {
                    visited[cur - dsW] = true;
                    q.add(cur - dsW);
                }
            }

            int compCount = compIdx.size();
            int origArea = compCount * dsArea;
            if (origArea < minCompOrigArea) continue;
            int yCompCnt = 0;
            for (int pxIdx : compIdx) {
                if (isYellow[pxIdx]) yCompCnt++;
            }
            if (yCompCnt * 10 >= compCount * 8 && origArea < minYellowCompOrigArea) continue;

            double spanW = (maxX - minX + 1) * ds;
            double spanH = (maxY - minY + 1) * ds;

            if ((spanW > cellW * 1.48 || (spanH > cellH * 1.85 && spanW > cellW * 1.15)) && origArea > cellW * cellH * 0.60) {
                Map<Long, List<Integer>> cells = new LinkedHashMap<>();
                for (int pxIdx : compIdx) {
                    int gx = (int) (((pxIdx % dsW) * ds) / cellW);
                    int gy = (int) (((pxIdx / dsW) * ds) / cellH);
                    long key = (((long) gx) << 32) | (gy & 0xFFFFFFFFL);
                    cells.computeIfAbsent(key, k -> new ArrayList<>()).add(pxIdx);
                }
                int minSubPx = Math.max(3, 36 / dsArea);
                for (List<Integer> sub : cells.values()) {
                    if (sub.size() < minSubPx) continue;
                    addIslandBlobFromPixels(sub, dsArgb, dsW, ds, profile, candidates);
                }
            } else {
                addIslandBlobFromPixels(compIdx, dsArgb, dsW, ds, profile, candidates);
            }
        }

        // Greedy Non-Maximum Suppression in island (u, v) space: merges sub-parts of same sprite
        // while cleanly keeping 100-250+ densely packed neighbor items distinct!
        candidates.sort((a, b) -> Integer.compare(b.pixelArea, a.pixelArea));
        List<DetectedIslandItem> blobs = new ArrayList<>();
        double minUvSep = 0.052;
        for (DetectedIslandItem cand : candidates) {
            boolean dup = false;
            for (DetectedIslandItem ex : blobs) {
                if (Math.hypot(cand.u - ex.u, cand.v - ex.v) < minUvSep) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                blobs.add(cand);
                if (blobs.size() >= maxItems) break;
            }
        }
        return blobs;
    }

    private static void addIslandBlobFromPixels(
            List<Integer> pixels, int[] dsArgb, int dsW, int ds,
            IslandProfile profile, List<DetectedIslandItem> out) {
        int cnt = pixels.size();
        double sumX = 0.0, sumY = 0.0, sumR = 0.0, sumG = 0.0, sumB = 0.0;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (int idx : pixels) {
            int cx = idx % dsW;
            int cy = idx / dsW;
            int c = dsArgb[idx];
            sumX += cx;
            sumY += cy;
            sumR += (c >> 16) & 0xFF;
            sumG += (c >> 8) & 0xFF;
            sumB += c & 0xFF;
            if (cx < minX) minX = cx;
            if (cx > maxX) maxX = cx;
            if (cy < minY) minY = cy;
            if (cy > maxY) maxY = cy;
        }
        double meanX = (sumX / cnt) * ds;
        double meanY = (sumY / cnt) * ds;
        double grabX = meanX;
        double grabY = meanY;

        // Shift grab point to the isometric base band (48%..88% from top) for medium/tall 2.5D sprites
        // (bushes, telescopes, lanterns, statues, trees) and snap onto a solid sprite pixel.
        double spanH = (maxY - minY + 1) * ds;
        if (spanH >= Math.max(32.0, profile.width * 0.028)) {
            int baseYLo = minY + (int) Math.round((maxY - minY) * 0.48);
            int baseYHi = minY + (int) Math.round((maxY - minY) * 0.88);
            double bSumX = 0.0, bSumY = 0.0;
            int bCnt = 0;
            for (int idx : pixels) {
                int cy = idx / dsW;
                if (cy >= baseYLo && cy <= baseYHi) {
                    bSumX += (idx % dsW);
                    bSumY += cy;
                    bCnt++;
                }
            }
            if (bCnt > 0) {
                double targetBx = bSumX / bCnt;
                double targetBy = bSumY / bCnt;
                double bestD2 = Double.POSITIVE_INFINITY;
                int bestIdx = -1;
                for (int idx : pixels) {
                    double dx = (idx % dsW) - targetBx;
                    double dy = (idx / dsW) - targetBy;
                    double d2 = dx * dx + dy * dy;
                    if (d2 < bestD2) {
                        bestD2 = d2;
                        bestIdx = idx;
                    }
                }
                if (bestIdx >= 0) {
                    grabX = (bestIdx % dsW) * ds;
                    grabY = (bestIdx / dsW) * ds;
                }
            }
        }

        double[] uv = profile.screenToIsland(grabX, grabY);
        if (!profile.isValidSpot(uv[0], uv[1], 0.015, 0.005)) return;
        String colFam = classifyRgbFamily(sumR / cnt, sumG / cnt, sumB / cnt);
        double origAreaPx = (double) cnt * ds * ds;
        double islandUnitPxArea = Math.max(12000.0, 2.0 * profile.sx * profile.sy);
        double rawUvR = Math.sqrt(origAreaPx / (Math.PI * islandUnitPxArea));
        double estRad = Math.max(0.044, Math.min(0.078, 0.030 + rawUvR * 0.65));
        out.add(new DetectedIslandItem(meanX, meanY, grabX, grabY, uv[0], uv[1], colFam, estRad, cnt * ds * ds));
    }

    public static int[] estimateIslandTurfRgbDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile) {
        int x1 = Math.max(0, (int) ((profile.cx - profile.sx * 1.35) / ds));
        int x2 = Math.min(dsW, (int) ((profile.cx + profile.sx * 1.35) / ds));
        int y1 = Math.max(0, (int) ((profile.cy - profile.sy * 1.35) / ds));
        int y2 = Math.min(dsH, (int) (Math.min(profile.bottomDrawerY - 12.0, profile.cy + profile.sy * 1.35) / ds));
        if (x2 <= x1 + 4 || y2 <= y1 + 4) return null;

        int maxS = Math.max(32, (x2 - x1) * (y2 - y1) / 2 + 32);
        int[] rAll = new int[maxS], gAll = new int[maxS], bAll = new int[maxS];
        int allCnt = 0;
        int[] hist = new int[512];
        int[] sr = new int[maxS], sg = new int[maxS], sb = new int[maxS], sBin = new int[maxS];
        int sCnt = 0;

        for (int dy = y1 + 1; dy < y2 - 1; dy++) {
            double sy = dy * ds;
            int row = dy * dsW;
            for (int dx = x1 + 1; dx < x2 - 1; dx++) {
                if (((dx + dy) & 1) != 0) continue;
                double sx = dx * ds;
                double[] uv = profile.screenToIsland(sx, sy);
                if (!profile.isValidSpot(uv[0], uv[1], 0.026, 0.012)) continue;
                if (profile.superellipseNorm(uv[0], uv[1]) > profile.islandRadius * 0.86) continue;
                int idx = row + dx;
                int c = dsArgb[idx];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                if (isYellowGridPixel(r, g, b)) continue;
                if (allCnt < maxS) {
                    rAll[allCnt] = r;
                    gAll[allCnt] = g;
                    bAll[allCnt] = b;
                    allCnt++;
                }
                int cL = dsArgb[idx - 1], cR = dsArgb[idx + 1];
                int cU = dsArgb[idx - dsW], cD = dsArgb[idx + dsW];
                int grad = Math.abs(((cR >> 16) & 0xFF) - ((cL >> 16) & 0xFF))
                        + Math.abs(((cR >> 8) & 0xFF) - ((cL >> 8) & 0xFF))
                        + Math.abs((cR & 0xFF) - (cL & 0xFF))
                        + Math.abs(((cD >> 16) & 0xFF) - ((cU >> 16) & 0xFF))
                        + Math.abs(((cD >> 8) & 0xFF) - ((cU >> 8) & 0xFF))
                        + Math.abs((cD & 0xFF) - (cU & 0xFF));
                if (grad < 48 && sCnt < maxS) {
                    int bin = ((r >> 5) << 6) | ((g >> 5) << 3) | (b >> 5);
                    hist[bin]++;
                    sr[sCnt] = r;
                    sg[sCnt] = g;
                    sb[sCnt] = b;
                    sBin[sCnt] = bin;
                    sCnt++;
                }
            }
        }
        if (allCnt < 20) return null;
        if (sCnt >= 24) {
            int bestBin = 0, bestCount = -1;
            for (int b = 0; b < 512; b++) {
                if (hist[b] > bestCount) {
                    bestCount = hist[b];
                    bestBin = b;
                }
            }
            int brBest = (bestBin >> 6) & 7, bgBest = (bestBin >> 3) & 7, bbBest = bestBin & 7;
            int[] mr = new int[sCnt], mg = new int[sCnt], mb = new int[sCnt];
            int mCnt = 0;
            for (int i = 0; i < sCnt; i++) {
                int bn = sBin[i];
                int br = (bn >> 6) & 7, bg = (bn >> 3) & 7, bb = bn & 7;
                if (Math.abs(br - brBest) <= 1 && Math.abs(bg - bgBest) <= 1 && Math.abs(bb - bbBest) <= 1) {
                    mr[mCnt] = sr[i];
                    mg[mCnt] = sg[i];
                    mb[mCnt] = sb[i];
                    mCnt++;
                }
            }
            if (mCnt >= 20) {
                Arrays.sort(mr, 0, mCnt);
                Arrays.sort(mg, 0, mCnt);
                Arrays.sort(mb, 0, mCnt);
                return new int[] { mr[mCnt / 2], mg[mCnt / 2], mb[mCnt / 2] };
            }
        }
        Arrays.sort(rAll, 0, allCnt);
        Arrays.sort(gAll, 0, allCnt);
        Arrays.sort(bAll, 0, allCnt);
        return new int[] { rAll[allCnt / 2], gAll[allCnt / 2], bAll[allCnt / 2] };
    }

    public static boolean isEmptyTurfPatchDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile, int[] turfRgb,
            double cxPx, double cyPx, List<double[]> recentlyPlacedScreen, double minSepPx,
            double safeLeftX, double safeRightX, double safeTopY, double safeBottomY) {
        if (cxPx < safeLeftX || cxPx > safeRightX || cyPx < safeTopY || cyPx > safeBottomY) return false;
        double[] uv = profile.screenToIsland(cxPx, cyPx);
        if (!profile.isValidSpot(uv[0], uv[1], 0.026, 0.008)) return false;
        if (recentlyPlacedScreen != null) {
            for (double[] pt : recentlyPlacedScreen) {
                if (Math.hypot(cxPx - pt[0], cyPx - pt[1]) < minSepPx) return false;
            }
        }
        if (turfRgb == null || dsArgb == null) return true;
        int cx = (int) Math.round(cxPx / ds);
        int cy = (int) Math.round(cyPx / ds);
        int rad = Math.max(3, (int) Math.round(7.0 * (2.0 / ds)));
        int x1 = Math.max(0, cx - rad);
        int x2 = Math.min(dsW - 1, cx + rad);
        int y1 = Math.max(0, cy - rad);
        int y2 = Math.min(dsH - 1, cy + rad);
        int gr = turfRgb[0], gg = turfRgb[1], gb = turfRgb[2];
        int turfOk = 0, total = 0;
        for (int dy = y1; dy <= y2; dy++) {
            int row = dy * dsW;
            for (int dx = x1; dx <= x2; dx++) {
                int c = dsArgb[row + dx];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                double d = Math.sqrt((r - gr) * (r - gr) + (g - gg) * (g - gg) + (b - gb) * (b - gb));
                if (d <= 40.0 || isYellowGridPixel(r, g, b)) turfOk++;
                total++;
            }
        }
        return total > 0 && ((double) turfOk / total) >= 0.72;
    }

    public static double[] findNearestEmptyTurfSpotDownsampled(
            int[] dsArgb, int dsW, int dsH, int ds, IslandProfile profile, int[] turfRgb,
            double targetX, double targetY, List<double[]> recentlyPlacedScreen, double minSepPx,
            double safeLeftX, double safeRightX, double safeTopY, double safeBottomY) {
        double clampedX = Math.max(safeLeftX, Math.min(safeRightX, targetX));
        double clampedY = Math.max(safeTopY, Math.min(safeBottomY, targetY));
        if (isEmptyTurfPatchDownsampled(dsArgb, dsW, dsH, ds, profile, turfRgb, clampedX, clampedY,
                recentlyPlacedScreen, minSepPx, safeLeftX, safeRightX, safeTopY, safeBottomY)) {
            return new double[] { clampedX, clampedY };
        }
        double[] radii = new double[] { 28.0, 52.0, 76.0, 102.0, 128.0 };
        for (double rad : radii) {
            for (int k = 0; k < 12; k++) {
                double ang = (2.0 * Math.PI * k) / 12.0;
                double cx = clampedX + rad * Math.cos(ang);
                double cy = clampedY + rad * Math.sin(ang);
                if (isEmptyTurfPatchDownsampled(dsArgb, dsW, dsH, ds, profile, turfRgb, cx, cy,
                        recentlyPlacedScreen, minSepPx, safeLeftX, safeRightX, safeTopY, safeBottomY)) {
                    return new double[] { cx, cy };
                }
            }
        }
        return new double[] { clampedX, clampedY };
    }

    public static VisionScanResult scanDownsampledArgb(
            int[] dsArgb, int dsW, int dsH, int ds,
            IslandProfile baseProfile, boolean scanIsland, boolean scanDrawer) {
        IslandProfile calibrated = autoCalibrateIslandBoundsDownsampled(dsArgb, dsW, dsH, ds, baseProfile.copy());
        double[] houseUv = detectMushroomHouseDownsampled(dsArgb, dsW, dsH, ds, calibrated);
        boolean houseCal = false;
        if (houseUv != null) {
            calibrated.house = new CircleObstacle(houseUv[0], houseUv[1], calibrated.house.r, calibrated.house.buffer);
            houseCal = true;
        }
        List<DetectedIslandItem> island = scanIsland
                ? detectPlacedIslandBlobsDownsampled(dsArgb, dsW, dsH, ds, calibrated, 250)
                : Collections.emptyList();
        List<DetectedDrawerSlot> drawer = scanDrawer
                ? detectDrawerSlotsDownsampled(dsArgb, dsW, dsH, ds, calibrated, 5)
                : Collections.emptyList();
        return new VisionScanResult(calibrated, houseCal, island, drawer);
    }

    public static VisionScanResult scanArgbFrame(
            int[] fullArgb, int origW, int origH, int ds,
            IslandProfile baseProfile, boolean scanIsland, boolean scanDrawer) {
        int step = Math.max(1, ds);
        int dsW = (origW + step - 1) / step;
        int dsH = (origH + step - 1) / step;
        int[] dsBuf = downsampleArgb(fullArgb, origW, origH, step);
        return scanDownsampledArgb(dsBuf, dsW, dsH, step, baseProfile, scanIsland, scanDrawer);
    }

    public static ItemSpec syntheticVisionItem(int idx, String colorFamily, double footprintRadius, boolean isPlaced) {
        return new ItemSpec(
                "owned_" + (isPlaced ? "island_" : "drawer_") + idx,
                "Owned " + colorFamily + " #" + idx,
                isPlaced ? "day_flora" : "statue",
                "day",
                footprintRadius,
                footprintRadius >= 0.08 ? 2 : 1,
                colorFamily,
                true // Conservatively protect every owned item from seed reversion
        );
    }
}
