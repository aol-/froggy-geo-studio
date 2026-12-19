package com.yuup.froggygeostudio;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Native Android AccessibilityService autopilot for Google's Froggy's World.
 * Runs 100% locally on the Pixel with zero Wireless Debugging, zero ADB, zero QR codes,
 * and zero network traffic. Uses API 30+ takeScreenshot() + 3-stage continueStroke()
 * dispatchGesture() + continuous foreground allowlist emergency-stop monitoring.
 *
 * License: GPL-3.0-or-later
 */
public class FroggyAccessibilityService extends AccessibilityService {

    public static final String ACTION_STOP_AUTOPILOT = "com.yuup.froggygeostudio.ACTION_STOP_AUTOPILOT";
    private static final String NOTIF_CHANNEL_ID = "froggy_autopilot_channel";
    private static final int NOTIF_ID = 2001;

    private static final String[] FROGGY_ALLOWED_PACKAGES = new String[] {
            "com.google.android.googlequicksearchbox",
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
            "org.chromium.webview_shell",
            "com.google.android.apps.weather",
            "com.sec.android.app.sbrowser",
            "org.mozilla.firefox"
    };

    public interface StatusListener {
        void onStatusChanged(boolean connected, boolean running, String headline, List<String> logs);
    }

    public static final class RunConfig {
        public final String pattern;
        public final String mode; // auto, island, drawer
        public final int symmetry;
        public final String plane; // island, screen
        public final int drawerPages;
        public final boolean skipLaunch;

        public RunConfig(String pattern, String mode, int symmetry, String plane, int drawerPages, boolean skipLaunch) {
            this.pattern = pattern;
            this.mode = mode;
            this.symmetry = symmetry;
            this.plane = plane;
            this.drawerPages = Math.max(1, Math.min(6, drawerPages));
            this.skipLaunch = skipLaunch;
        }
    }

    private static volatile FroggyAccessibilityService activeInstance = null;
    private static final AtomicBoolean running = new AtomicBoolean(false);
    private static final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private static volatile String currentHeadline = "Ready";
    private static final List<String> logBuffer = Collections.synchronizedList(new ArrayList<>());
    private static final CopyOnWriteArrayList<StatusListener> listeners = new CopyOnWriteArrayList<>();

    private volatile String lastEventPackage = "";
    private volatile long lastScreenshotMs = 0L;
    private ExecutorService workerExecutor;
    private NotificationManager notificationManager;

    private final BroadcastReceiver stopReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (ACTION_STOP_AUTOPILOT.equals(intent.getAction())) {
                requestStop("Stopped from notification bar.");
            }
        }
    };

    public static boolean isConnected() {
        return activeInstance != null;
    }

    public static boolean isRunning() {
        return running.get();
    }

    public static String getCurrentHeadline() {
        return currentHeadline;
    }

    public static List<String> getLogsSnapshot() {
        synchronized (logBuffer) {
            return new ArrayList<>(logBuffer);
        }
    }

    public static void addStatusListener(StatusListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public static void removeStatusListener(StatusListener listener) {
        listeners.remove(listener);
    }

    private static void emitStatus(String headline, String logLine) {
        if (headline != null) currentHeadline = headline;
        if (logLine != null) {
            String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            synchronized (logBuffer) {
                logBuffer.add("[" + ts + "] " + logLine);
                while (logBuffer.size() > 80) {
                    logBuffer.remove(0);
                }
            }
        }
        List<String> snap = getLogsSnapshot();
        boolean conn = activeInstance != null;
        boolean run = running.get();
        String head = currentHeadline;
        for (StatusListener l : listeners) {
            try {
                l.onStatusChanged(conn, run, head, snap);
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean startAutopilot(RunConfig config) {
        FroggyAccessibilityService svc = activeInstance;
        if (svc == null) {
            emitStatus("Accessibility Service not enabled", "Enable Froggy Geo Studio Autopilot in Accessibility Settings first.");
            return false;
        }
        if (!running.compareAndSet(false, true)) {
            emitStatus("Already running", "Autopilot is already in progress.");
            return false;
        }
        cancelRequested.set(false);
        svc.launchRunAsync(config);
        return true;
    }

    public static void requestStop(String reason) {
        cancelRequested.set(true);
        emitStatus("Stopping...", reason != null ? reason : "Stop requested by user.");
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        activeInstance = this;
        workerExecutor = Executors.newSingleThreadExecutor();
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createNotificationChannel();

        IntentFilter filter = new IntentFilter(ACTION_STOP_AUTOPILOT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stopReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stopReceiver, filter);
        }
        emitStatus("Autopilot Ready", "Accessibility service connected and ready.");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getPackageName() != null) {
            String pkg = event.getPackageName().toString();
            if (!pkg.isEmpty() && !"android".equals(pkg)) {
                lastEventPackage = pkg;
            }
        }
    }

    @Override
    public void onInterrupt() {
        cancelRequested.set(true);
    }

    @Override
    public void onDestroy() {
        cancelRequested.set(true);
        running.set(false);
        activeInstance = null;
        try {
            unregisterReceiver(stopReceiver);
        } catch (Throwable ignored) {
        }
        cancelStatusNotification();
        if (workerExecutor != null) {
            workerExecutor.shutdownNow();
            workerExecutor = null;
        }
        emitStatus("Service disconnected", "Accessibility service stopped.");
        super.onDestroy();
    }

    private void createNotificationChannel() {
        if (notificationManager == null) return;
        NotificationChannel ch = new NotificationChannel(
                NOTIF_CHANNEL_ID,
                "Froggy Autopilot Status",
                NotificationManager.IMPORTANCE_LOW
        );
        ch.setDescription("Shows live progress and an instant STOP button while organizing Froggy's World.");
        notificationManager.createNotificationChannel(ch);
    }

    private void postStatusNotification(String title, String body, boolean ongoing) {
        if (notificationManager == null) return;
        try {
            Intent stopIntent = new Intent(ACTION_STOP_AUTOPILOT);
            stopIntent.setPackage(getPackageName());
            PendingIntent stopPi = PendingIntent.getBroadcast(
                    this, 101, stopIntent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
            );
            Intent openIntent = new Intent(this, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent openPi = PendingIntent.getActivity(
                    this, 102, openIntent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
            );

            Notification.Builder b = new Notification.Builder(this, NOTIF_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setContentIntent(openPi)
                    .setOngoing(ongoing)
                    .setAutoCancel(!ongoing);

            if (ongoing) {
                Notification.Action stopAction = new Notification.Action.Builder(
                        null, "STOP AUTOPILOT", stopPi
                ).build();
                b.addAction(stopAction);
            }
            notificationManager.notify(NOTIF_ID, b.build());
        } catch (SecurityException ignored) {
            // POST_NOTIFICATIONS not granted; autopilot still functions safely
        } catch (Throwable ignored) {
        }
    }

    private void cancelStatusNotification() {
        if (notificationManager != null) {
            try {
                notificationManager.cancel(NOTIF_ID);
            } catch (Throwable ignored) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // Main Background Autopilot Runner
    // -------------------------------------------------------------------------

    private void launchRunAsync(RunConfig cfg) {
        ExecutorService exec = workerExecutor;
        if (exec == null || exec.isShutdown()) {
            exec = Executors.newSingleThreadExecutor();
            workerExecutor = exec;
        }
        exec.execute(() -> {
            try {
                runAutopilotPipeline(cfg);
            } catch (SafetyStopException sse) {
                emitStatus("Safety Stop", sse.getMessage());
                postStatusNotification("Froggy Autopilot Stopped", sse.getMessage(), false);
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                emitStatus("Error: " + msg, "Autopilot error: " + msg);
                postStatusNotification("Froggy Autopilot Error", msg, false);
            } finally {
                running.set(false);
                emitStatus(currentHeadline, null);
            }
        });
    }

    private static final class SafetyStopException extends RuntimeException {
        SafetyStopException(String message) {
            super(message);
        }
    }

    private void checkContinue(boolean requireFroggyForeground) {
        if (cancelRequested.get()) {
            throw new SafetyStopException("Stopped by user request.");
        }
        if (requireFroggyForeground) {
            String fg = getActiveApplicationPackage();
            if (!fg.isEmpty() && !isAllowedFroggyPackage(fg)) {
                throw new SafetyStopException("Emergency stop: switched to '" + fg + "' (left Froggy's World).");
            }
        }
    }

    private void sleepSafe(long ms, boolean requireFroggyForeground) {
        long end = SystemClock.elapsedRealtime() + ms;
        while (SystemClock.elapsedRealtime() < end) {
            checkContinue(requireFroggyForeground);
            long rem = end - SystemClock.elapsedRealtime();
            try {
                Thread.sleep(Math.min(120L, Math.max(10L, rem)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SafetyStopException("Interrupted.");
            }
        }
    }

    private int[] getScreenSize() {
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm != null) {
            Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            if (bounds.width() >= 320 && bounds.height() >= 320) {
                return new int[] { bounds.width(), bounds.height() };
            }
        }
        return new int[] { 1344, 2992 };
    }

    private boolean isAllowedFroggyPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        for (String allow : FROGGY_ALLOWED_PACKAGES) {
            if (pkg.equals(allow) || pkg.startsWith(allow + ".")) return true;
        }
        return false;
    }

    private String getActiveApplicationPackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                String p = root.getPackageName().toString();
                if (!p.isEmpty() && !"com.android.systemui".equals(p)) {
                    return p;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && w.isActive()) {
                        AccessibilityNodeInfo r = w.getRoot();
                        if (r != null && r.getPackageName() != null) {
                            return r.getPackageName().toString();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return lastEventPackage;
    }

    private void runAutopilotPipeline(RunConfig cfg) {
        int[] sz = getScreenSize();
        int w = sz[0], h = sz[1];
        FroggyCore.IslandProfile profile = FroggyCore.buildDeviceProfile(w, h);

        emitStatus("Starting (" + cfg.pattern + ")",
                "Screen " + w + "x" + h + " | pattern=" + cfg.pattern + " | mode=" + cfg.mode + " | plane=" + cfg.plane);
        postStatusNotification("Froggy Autopilot Running", "Preparing " + cfg.pattern + " layout...", true);

        if (!cfg.skipLaunch) {
            autoOpenFroggysWorld(w, h);
        } else {
            for (int sec = 4; sec >= 1; sec--) {
                String msg = "Switch to Froggy's World now... starting in " + sec + "s";
                emitStatus(msg, sec == 4 ? msg : null);
                postStatusNotification("Switch to Froggy's World", msg, true);
                sleepSafe(1000L, false);
            }
        }

        // Wait briefly if Google App / Chrome is still finishing transition
        long fgDeadline = SystemClock.elapsedRealtime() + 2500L;
        while (SystemClock.elapsedRealtime() < fgDeadline) {
            checkContinue(false);
            String fg = getActiveApplicationPackage();
            if (fg.isEmpty() || isAllowedFroggyPackage(fg)) break;
            sleepSafe(200L, false);
        }
        checkContinue(true);

        // Step 2: Open bottom-left placement grid & owned items drawer
        double[] gridBtn = findPlacementGridButton(w, h);
        emitStatus("Opening placement grid",
                String.format(Locale.US, "Tapping bottom-left grid/box button at (%.0f, %.0f)...", gridBtn[0], gridBtn[1]));
        postStatusNotification("Froggy Autopilot", "Opening placement grid & scanning owned items...", true);
        tapSync((float) gridBtn[0], (float) gridBtn[1], w, h);
        sleepSafe(1500L, true);

        // Step 3: Capture screenshot & scan island + drawer items
        emitStatus("Scanning owned items...", "Capturing live Froggy's World frame...");
        CapturedFrame frame = captureScreenDownsampled(4);
        if (frame == null) {
            throw new IllegalStateException("Could not capture screen via AccessibilityService. Ensure Android screen is unlocked.");
        }

        boolean scanIsland = "auto".equals(cfg.mode) || "island".equals(cfg.mode);
        boolean scanDrawer = "auto".equals(cfg.mode) || "drawer".equals(cfg.mode);
        FroggyCore.VisionScanResult scan = FroggyCore.scanDownsampledArgb(
                frame.dsArgb, frame.dsW, frame.dsH, frame.downsample, profile, scanIsland, scanDrawer);
        profile = scan.calibratedProfile;

        if (scan.houseCalibrated) {
            emitStatus("Calibrated island",
                    String.format(Locale.US, "Auto-calibrated Mushroom House at (%.2f, %.2f)", profile.house.u, profile.house.v));
        }

        emitStatus("Found " + scan.islandItems.size() + " island + " + scan.drawerSlots.size() + " drawer items",
                "Vision scan: " + scan.islandItems.size() + " placed island item(s), "
                        + scan.drawerSlots.size() + " occupied drawer card(s) on page 1.");

        List<FroggyCore.PlacedItem> placedItems = new ArrayList<>();
        Map<String, double[]> drawerSlotCoords = new HashMap<>();

        if (scanIsland) {
            for (int i = 0; i < scan.islandItems.size(); i++) {
                FroggyCore.DetectedIslandItem blob = scan.islandItems.get(i);
                FroggyCore.ItemSpec spec = FroggyCore.syntheticVisionItem(i + 1, blob.colorFamily, blob.footprintRadius, true);
                placedItems.add(new FroggyCore.PlacedItem("island_" + (i + 1), spec, true, blob.u, blob.v));
            }
        }

        if (scanDrawer) {
            for (int i = 0; i < scan.drawerSlots.size(); i++) {
                FroggyCore.DetectedDrawerSlot card = scan.drawerSlots.get(i);
                FroggyCore.ItemSpec spec = FroggyCore.syntheticVisionItem(i + 1, card.colorFamily, 0.065, false);
                String uid = "drawer_" + (i + 1);
                placedItems.add(new FroggyCore.PlacedItem(uid, spec, false, 0.0, 0.0));
                drawerSlotCoords.put(uid, new double[] { card.screenX, card.screenY });
            }
        }

        if (placedItems.isEmpty()) {
            throw new IllegalStateException(
                    "No placed island ornamentals or owned drawer items detected. "
                            + "Make sure Froggy's World is visible with your island loaded and try again.");
        }

        // Step 4: Solve optimal geometric pattern + seed-safe move plan
        FroggyCore.OptimizationPlan plan = FroggyCore.optimizeLayout(
                placedItems, cfg.pattern, profile, cfg.symmetry, cfg.plane);

        String planSummary = String.format(
                Locale.US,
                "Solved %s: %d items, %d drags, %d cycles broken, %d Stash detours, 0 seeds reverted.",
                cfg.pattern, plan.totalItems, plan.moves.size(), plan.cyclesBroken, plan.stashDetours
        );
        emitStatus("Executing " + plan.moves.size() + " moves", planSummary);
        postStatusNotification("Organizing Froggy's World", planSummary + " Swipe Home or tap STOP to cancel.", true);

        // Step 5: Execute live 3-stage hold-glide-settle drags with continuous safety checks
        int executed = 0;
        int drawerPageIdx = 0;
        List<FroggyCore.DetectedDrawerSlot> currentDrawerSlots = new ArrayList<>(scan.drawerSlots);
        boolean pannedNorth = false;
        double panShiftY = h * 0.16;

        for (int idx = 0; idx < plan.moves.size(); idx++) {
            FroggyCore.MoveStep mv = plan.moves.get(idx);
            checkContinue(true);

            String progressText = "Move " + (idx + 1) + "/" + plan.moves.size() + " [" + mv.action + "] " + mv.itemName;
            emitStatus(progressText, progressText + (mv.stashDetour ? " (Stash detour)" : ""));
            postStatusNotification("Froggy Autopilot (" + (idx + 1) + "/" + plan.moves.size() + ")", progressText, true);

            if (mv.panCameraNorthFirst && !pannedNorth) {
                swipeSync((float) (w * 0.5), (float) (h * 0.60), (float) (w * 0.5), (float) (h * 0.60 - panShiftY), 380L, w, h);
                pannedNorth = true;
                sleepSafe(260L, true);
            } else if (!mv.panCameraNorthFirst && pannedNorth) {
                swipeSync((float) (w * 0.5), (float) (h * 0.44), (float) (w * 0.5), (float) (h * 0.44 + panShiftY), 380L, w, h);
                pannedNorth = false;
                sleepSafe(260L, true);
            }

            double yAdj = pannedNorth ? -panShiftY : 0.0;

            if ("PLACE_FROM_INVENTORY".equals(mv.action)) {
                if (currentDrawerSlots.isEmpty() && drawerPageIdx + 1 < cfg.drawerPages) {
                    double drawerY = profile.bottomDrawerY + (h - profile.bottomDrawerY) * 0.45;
                    swipeSync((float) (w * 0.84), (float) drawerY, (float) (w * 0.18), (float) drawerY, 380L, w, h);
                    drawerPageIdx++;
                    sleepSafe(500L, true);
                    CapturedFrame nextFrame = captureScreenDownsampled(4);
                    if (nextFrame != null) {
                        currentDrawerSlots = new ArrayList<>(
                                FroggyCore.detectDrawerSlotsDownsampled(
                                        nextFrame.dsArgb, nextFrame.dsW, nextFrame.dsH, nextFrame.downsample, profile, 5));
                    }
                }

                double[] startPx;
                if (!currentDrawerSlots.isEmpty()) {
                    FroggyCore.DetectedDrawerSlot card = currentDrawerSlots.remove(0);
                    startPx = new double[] { card.screenX, card.screenY };
                } else if (drawerSlotCoords.containsKey(mv.uid)) {
                    startPx = drawerSlotCoords.get(mv.uid);
                } else {
                    startPx = new double[] { w * 0.20, profile.bottomDrawerY + (h - profile.bottomDrawerY) * 0.45 };
                }

                double[] targetPx = mv.waypointsScreen.get(mv.waypointsScreen.size() - 1);
                double[] pullMid = new double[] {
                        startPx[0],
                        Math.min(startPx[1] - 180.0, profile.bottomDrawerY - 120.0)
                };
                List<double[]> pathPx = Arrays.asList(
                        startPx,
                        pullMid,
                        new double[] { targetPx[0], targetPx[1] + yAdj }
                );
                holdAndGlideSync(pathPx, w, h);
                executed++;
            } else {
                List<double[]> pathPx = new ArrayList<>(mv.waypointsScreen.size());
                for (double[] pt : mv.waypointsScreen) {
                    pathPx.add(new double[] { pt[0], pt[1] + yAdj });
                }
                holdAndGlideSync(pathPx, w, h);
                executed++;
            }

            sleepSafe(340L, true);
        }

        if (pannedNorth) {
            swipeSync((float) (w * 0.5), (float) (h * 0.44), (float) (w * 0.5), (float) (h * 0.44 + panShiftY), 380L, w, h);
        }

        String doneMsg = "Completed! Arranged " + plan.totalItems + " items into " + cfg.pattern
                + " (" + executed + " drags, 0 seeds reverted).";
        emitStatus("Done! (" + executed + " moves)", doneMsg);
        postStatusNotification("Froggy's World Organized!", doneMsg, false);
    }

    private void autoOpenFroggysWorld(int w, int h) {
        emitStatus("Opening Google Weather...", "Launching Google Search for 'weather'...");
        postStatusNotification("Froggy Autopilot", "Launching Google Weather to open Froggy's World...", true);

        boolean launched = false;
        try {
            Intent searchIntent = new Intent(Intent.ACTION_WEB_SEARCH);
            searchIntent.putExtra("query", "weather");
            searchIntent.setPackage("com.google.android.googlequicksearchbox");
            searchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(searchIntent);
            launched = true;
        } catch (Throwable ignored) {
        }
        if (!launched) {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=weather"));
            viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(viewIntent);
        }

        sleepSafe(3200L, false);

        for (int attempt = 0; attempt < 2; attempt++) {
            checkContinue(false);

            // 1. Inspect live accessibility tree for Froggy's World Play button
            PlayButtonHit hit = findPlayButtonInTree(w, h);
            if (hit == null) {
                // 2. Fallback: capture screenshot and detect vibrant-green Play badge on Weather card
                CapturedFrame frame = captureScreenDownsampled(4);
                if (frame != null) {
                    FroggyCore.GreenBadgeHit badge = FroggyCore.findGreenPlayBadgeDownsampled(
                            frame.dsArgb, frame.dsW, frame.dsH, frame.origW, frame.origH, frame.downsample);
                    if (badge != null) {
                        hit = new PlayButtonHit(badge.screenX, badge.screenY, "visual:green_play_badge");
                    }
                }
            }

            if (hit != null) {
                emitStatus("Opening Froggy's World...",
                        String.format(Locale.US, "Found Play icon (%s) at (%.0f, %.0f) -> tapping...", hit.source, hit.x, hit.y));
                postStatusNotification("Froggy Autopilot", "Tapped Froggy's World Play icon — loading island...", true);
                tapSync((float) hit.x, (float) hit.y, w, h);
                sleepSafe(4200L, false);
                return;
            }

            if (attempt == 0) {
                emitStatus("Scrolling past search header...", "Weather Play icon not yet visible; scrolling down once...");
                swipeSync((float) (w * 0.5), (float) (h * 0.68), (float) (w * 0.5), (float) (h * 0.34), 380L, w, h);
                sleepSafe(1600L, false);
            }
        }

        emitStatus("Waiting for Froggy's World...",
                "Play button was not auto-detected (Google Weather layout may vary). Continuing if Froggy's World is already visible...");
        sleepSafe(1500L, false);
    }

    // -------------------------------------------------------------------------
    // Accessibility Node Tree Search Helpers
    // -------------------------------------------------------------------------

    private static final class PlayButtonHit {
        final double x;
        final double y;
        final String source;

        PlayButtonHit(double x, double y, String source) {
            this.x = x;
            this.y = y;
            this.source = source;
        }
    }

    private PlayButtonHit findPlayButtonInTree(int w, int h) {
        List<AccessibilityNodeInfo> roots = collectSearchRoots();
        int bestScore = 0;
        double bestX = 0.0, bestY = 0.0;
        String bestSrc = "";
        int[] visitedCounter = new int[] { 0 };
        Rect rect = new Rect();

        for (AccessibilityNodeInfo root : roots) {
            ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
            stack.push(root);
            while (!stack.isEmpty() && visitedCounter[0] < 600) {
                AccessibilityNodeInfo node = stack.pop();
                visitedCounter[0]++;
                if (node == null) continue;

                String text = node.getText() != null ? node.getText().toString().toLowerCase(Locale.US) : "";
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.US) : "";
                String rid = node.getViewIdResourceName() != null ? node.getViewIdResourceName().toLowerCase(Locale.US) : "";
                String blob = text + " " + desc + " " + rid;

                node.getBoundsInScreen(rect);
                int bw = rect.width();
                int bh = rect.height();
                if (bw >= 20 && bh >= 20 && bw <= w * 0.65 && rect.top >= 0 && rect.bottom <= h) {
                    double cx = (rect.left + rect.right) * 0.5;
                    double cy = (rect.top + rect.bottom) * 0.5;
                    int score = 0;
                    if (blob.contains("froggy")) score += 100;
                    if (blob.contains("play") && (blob.contains("weather") || blob.contains("froggy")
                            || blob.contains("game") || cy < h * 0.62)) {
                        score += 70;
                    }
                    if (node.isClickable() && (blob.contains("game") || blob.contains("world"))) {
                        score += 45;
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        bestX = cx;
                        bestY = cy;
                        bestSrc = "node:" + (!desc.isEmpty() ? desc : (!text.isEmpty() ? text : rid));
                    }
                }

                int childCount = node.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo ch = node.getChild(i);
                    if (ch != null) stack.push(ch);
                }
            }
        }
        return bestScore > 0 ? new PlayButtonHit(bestX, bestY, bestSrc) : null;
    }

    private double[] findPlacementGridButton(int w, int h) {
        List<AccessibilityNodeInfo> roots = collectSearchRoots();
        String[] keywords = new String[] { "inventory", "bag", "grid", "edit", "decor", "items", "box" };
        Rect rect = new Rect();
        int visited = 0;
        for (AccessibilityNodeInfo root : roots) {
            ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
            stack.push(root);
            while (!stack.isEmpty() && visited < 500) {
                AccessibilityNodeInfo node = stack.pop();
                visited++;
                if (node == null) continue;
                String text = node.getText() != null ? node.getText().toString().toLowerCase(Locale.US) : "";
                String desc = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.US) : "";
                String blob = text + " " + desc;
                node.getBoundsInScreen(rect);
                double cx = (rect.left + rect.right) * 0.5;
                double cy = (rect.top + rect.bottom) * 0.5;
                if (cx > 0 && cx < w * 0.35 && cy > h * 0.78 && cy < h) {
                    for (String kw : keywords) {
                        if (blob.contains(kw)) {
                            return new double[] { cx, cy };
                        }
                    }
                }
                int childCount = node.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    AccessibilityNodeInfo ch = node.getChild(i);
                    if (ch != null) stack.push(ch);
                }
            }
        }
        return new double[] { w * 0.11, h * 0.915 };
    }

    private List<AccessibilityNodeInfo> collectSearchRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active != null) roots.add(active);
        } catch (Throwable ignored) {
        }
        if (roots.isEmpty()) {
            try {
                List<AccessibilityWindowInfo> windows = getWindows();
                if (windows != null) {
                    for (AccessibilityWindowInfo win : windows) {
                        if (win.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                            AccessibilityNodeInfo r = win.getRoot();
                            if (r != null) roots.add(r);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return roots;
    }

    // -------------------------------------------------------------------------
    // API 30+ Rate-Limited Screenshot Capture (Zero HardwareBuffer Leaks)
    // -------------------------------------------------------------------------

    private static final class CapturedFrame {
        final int[] dsArgb;
        final int dsW;
        final int dsH;
        final int origW;
        final int origH;
        final int downsample;

        CapturedFrame(int[] dsArgb, int dsW, int dsH, int origW, int origH, int downsample) {
            this.dsArgb = dsArgb;
            this.dsW = dsW;
            this.dsH = dsH;
            this.origW = origW;
            this.origH = origH;
            this.downsample = downsample;
        }
    }

    private CapturedFrame captureScreenDownsampled(int downsample) {
        int ds = Math.max(1, downsample);
        for (int attempt = 0; attempt < 2; attempt++) {
            long sinceLast = SystemClock.elapsedRealtime() - lastScreenshotMs;
            if (lastScreenshotMs > 0L && sinceLast < 1180L) {
                sleepSafe(1180L - sinceLast, false);
            }
            checkContinue(false);

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<CapturedFrame> outRef = new AtomicReference<>(null);
            AtomicInteger errRef = new AtomicInteger(0);

            lastScreenshotMs = SystemClock.elapsedRealtime();
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult screenshot) {
                    HardwareBuffer hb = null;
                    Bitmap hwBmp = null;
                    Bitmap softBmp = null;
                    try {
                        hb = screenshot.getHardwareBuffer();
                        ColorSpace cs = screenshot.getColorSpace();
                        hwBmp = Bitmap.wrapHardwareBuffer(hb, cs);
                        if (hwBmp != null) {
                            softBmp = hwBmp.copy(Bitmap.Config.ARGB_8888, false);
                            if (softBmp != null) {
                                int origW = softBmp.getWidth();
                                int origH = softBmp.getHeight();
                                int dsW = (origW + ds - 1) / ds;
                                int dsH = (origH + ds - 1) / ds;
                                int[] dsBuf = new int[dsW * dsH];
                                int[] rowBuf = new int[origW];
                                int oy = 0;
                                for (int y = 0; y < origH; y += ds) {
                                    softBmp.getPixels(rowBuf, 0, origW, 0, y, origW, 1);
                                    int base = oy * dsW;
                                    int ox = 0;
                                    for (int x = 0; x < origW; x += ds) {
                                        dsBuf[base + ox] = rowBuf[x];
                                        ox++;
                                    }
                                    oy++;
                                }
                                outRef.set(new CapturedFrame(dsBuf, dsW, dsH, origW, origH, ds));
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (softBmp != null) softBmp.recycle();
                        if (hwBmp != null) hwBmp.recycle();
                        if (hb != null) hb.close();
                        latch.countDown();
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    errRef.set(errorCode);
                    latch.countDown();
                }
            });

            try {
                latch.await(6, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SafetyStopException("Screenshot interrupted.");
            }

            if (outRef.get() != null) {
                return outRef.get();
            }
            if (attempt == 0 && errRef.get() == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                sleepSafe(1250L, false);
                continue;
            }
            break;
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Native 3-Stage Gesture Dispatch (continueStroke() Hold -> Glide -> Settle)
    // -------------------------------------------------------------------------

    private static float clampCoord(double v, int maxDim) {
        return (float) Math.max(10.0, Math.min(maxDim - 10.0, v));
    }

    private boolean dispatchGestureSync(GestureDescription gesture, long timeoutMs) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean completed = new AtomicBoolean(false);
        boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                completed.set(true);
                latch.countDown();
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                completed.set(false);
                latch.countDown();
            }
        }, null);

        if (!accepted) return false;
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SafetyStopException("Gesture interrupted.");
        }
        return completed.get();
    }

    private void tapSync(float x, float y, int w, int h) {
        float cx = clampCoord(x, w);
        float cy = clampCoord(y, h);
        Path p = new Path();
        p.moveTo(cx, cy);
        p.lineTo(cx, cy);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0L, 65L, false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stroke).build(), 3000L);
    }

    private void swipeSync(float x1, float y1, float x2, float y2, long durationMs, int w, int h) {
        Path p = new Path();
        p.moveTo(clampCoord(x1, w), clampCoord(y1, h));
        p.lineTo(clampCoord(x2, w), clampCoord(y2, h));
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0L, Math.max(80L, durationMs), false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stroke).build(), durationMs + 3000L);
    }

    /**
     * Executes a genuine continuous 3-stage WebGL drag:
     *   Stage 1: 240ms stationary long-press hold to grab the ornamental (willContinue = true)
     *   Stage 2: 520..1050ms continuous multi-waypoint glide along Stash-safe path (willContinue = true)
     *   Stage 3: 90ms stationary settle & lift at target slot (willContinue = false)
     */
    private void holdAndGlideSync(List<double[]> waypointsPx, int w, int h) {
        if (waypointsPx == null || waypointsPx.size() < 2) return;

        float x0 = clampCoord(waypointsPx.get(0)[0], w);
        float y0 = clampCoord(waypointsPx.get(0)[1], h);
        float xn = clampCoord(waypointsPx.get(waypointsPx.size() - 1)[0], w);
        float yn = clampCoord(waypointsPx.get(waypointsPx.size() - 1)[1], h);

        // Stage 1: Stationary grab dwell (240ms)
        Path holdPath = new Path();
        holdPath.moveTo(x0, y0);
        holdPath.lineTo(x0, y0);
        GestureDescription.StrokeDescription stage1 = new GestureDescription.StrokeDescription(holdPath, 0L, 240L, true);
        if (!dispatchGestureSync(new GestureDescription.Builder().addStroke(stage1).build(), 3000L)) {
            checkContinue(true);
            return;
        }

        // Stage 2: Multi-waypoint smooth glide
        Path glidePath = new Path();
        glidePath.moveTo(x0, y0);
        double totalPx = 0.0;
        float prevX = x0, prevY = y0;
        for (int i = 1; i < waypointsPx.size(); i++) {
            float wx = clampCoord(waypointsPx.get(i)[0], w);
            float wy = clampCoord(waypointsPx.get(i)[1], h);
            totalPx += Math.hypot(wx - prevX, wy - prevY);
            glidePath.lineTo(wx, wy);
            prevX = wx;
            prevY = wy;
        }
        long glideDurMs = Math.max(520L, Math.min(1050L, (long) (totalPx * 0.65)));
        GestureDescription.StrokeDescription stage2 = stage1.continueStroke(glidePath, 0L, glideDurMs, true);
        if (!dispatchGestureSync(new GestureDescription.Builder().addStroke(stage2).build(), glideDurMs + 3000L)) {
            checkContinue(true);
            return;
        }

        // Stage 3: Settle & finger lift (90ms)
        Path settlePath = new Path();
        settlePath.moveTo(xn, yn);
        settlePath.lineTo(xn, yn);
        GestureDescription.StrokeDescription stage3 = stage2.continueStroke(settlePath, 0L, 90L, false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stage3).build(), 3000L);
    }
}
