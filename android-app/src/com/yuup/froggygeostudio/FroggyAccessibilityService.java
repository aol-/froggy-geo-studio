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
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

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
 * Native Android AccessibilityService autopilot for Google's Froggy's World (v2.1.0).
 * - Zero Wireless Debugging, zero ADB, zero QR codes, zero network traffic.
 * - Off-main-thread API 30+ takeScreenshot() at downsample=2 (no main-thread ANR).
 * - Compact TYPE_ACCESSIBILITY_OVERLAY Floating Live HUD with FLAG_KEEP_SCREEN_ON
 *   + timed PARTIAL_WAKE_LOCK while organizing (releases automatically when done).
 * - Smart already-open inventory detection + grid-immune island & drawer vision.
 * - Non-zero-length 3-stage continueStroke() WebGL drags with single-stroke fallback.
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
        public final int maxDrawerItems;
        public final boolean skipLaunch;

        public RunConfig(
                String pattern, String mode, int symmetry, String plane,
                int drawerPages, int maxDrawerItems, boolean skipLaunch) {
            this.pattern = pattern;
            this.mode = mode;
            this.symmetry = symmetry;
            this.plane = plane;
            this.drawerPages = Math.max(1, Math.min(60, drawerPages));
            this.maxDrawerItems = Math.max(0, Math.min(250, maxDrawerItems));
            this.skipLaunch = skipLaunch;
        }

        public RunConfig withSkipLaunch(boolean skip) {
            return new RunConfig(pattern, mode, symmetry, plane, drawerPages, maxDrawerItems, skip);
        }
    }

    private static volatile FroggyAccessibilityService activeInstance = null;
    private static final AtomicBoolean running = new AtomicBoolean(false);
    private static final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private static volatile String currentHeadline = "Ready";
    private static volatile boolean showFloatingHudPref = true;
    private static volatile boolean hudDismissedByUser = false;
    private static volatile RunConfig defaultRunConfig = new RunConfig("concentric", "auto", 6, "island", 45, 180, false);

    private static final List<String> logBuffer = Collections.synchronizedList(new ArrayList<>());
    private static final CopyOnWriteArrayList<StatusListener> listeners = new CopyOnWriteArrayList<>();

    private volatile String lastEventPackage = "";
    private volatile long lastScreenshotMs = 0L;
    private ExecutorService workerExecutor;
    private ExecutorService screenshotExecutor;
    private NotificationManager notificationManager;
    private WindowManager windowManager;
    private Handler mainHandler;

    // Floating HUD Overlay (TYPE_ACCESSIBILITY_OVERLAY + FLAG_KEEP_SCREEN_ON while running)
    private LinearLayout hudView;
    private TextView hudStatusText;
    private Button hudActionBtn;
    private WindowManager.LayoutParams hudParams;
    private boolean hudAttached = false;
    private boolean hudKeepScreenOn = false;
    private Runnable clearKeepScreenOnTask;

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

    public static boolean isShowFloatingHudEnabled() {
        return showFloatingHudPref;
    }

    public static void setShowFloatingHudEnabled(boolean enabled) {
        showFloatingHudPref = enabled;
        if (enabled) hudDismissedByUser = false;
        FroggyAccessibilityService svc = activeInstance;
        if (svc != null) svc.refreshHudOnMainThread();
    }

    public static void setDefaultRunConfig(RunConfig cfg) {
        if (cfg != null) defaultRunConfig = cfg;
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
        FroggyAccessibilityService svc = activeInstance;
        if (svc != null) svc.refreshHudOnMainThread();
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
        if (config != null) defaultRunConfig = config;
        hudDismissedByUser = false;
        cancelRequested.set(false);
        svc.launchRunAsync(config != null ? config : defaultRunConfig);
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
        mainHandler = new Handler(Looper.getMainLooper());
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        workerExecutor = Executors.newSingleThreadExecutor();
        screenshotExecutor = Executors.newSingleThreadExecutor();
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createNotificationChannel();

        IntentFilter filter = new IntentFilter(ACTION_STOP_AUTOPILOT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stopReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stopReceiver, filter);
        }

        mainHandler.post(this::ensureHudAttached);
        emitStatus("Autopilot Ready", "Accessibility service connected (v2.2.0).");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getPackageName() != null) {
            String pkg = event.getPackageName().toString();
            if (!pkg.isEmpty() && !"android".equals(pkg) && !"com.android.systemui".equals(pkg)) {
                boolean changed = !pkg.equals(lastEventPackage);
                lastEventPackage = pkg;
                if (changed) {
                    refreshHudOnMainThread();
                }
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
        if (mainHandler != null) {
            mainHandler.post(this::detachHud);
        }
        FroggyKeepAliveService.stopSafely(this);
        cancelStatusNotification();
        if (workerExecutor != null) {
            workerExecutor.shutdownNow();
            workerExecutor = null;
        }
        if (screenshotExecutor != null) {
            screenshotExecutor.shutdownNow();
            screenshotExecutor = null;
        }
        emitStatus("Service disconnected", "Accessibility service stopped.");
        super.onDestroy();
    }

    // -------------------------------------------------------------------------
    // Floating Live HUD Overlay (TYPE_ACCESSIBILITY_OVERLAY + FLAG_KEEP_SCREEN_ON)
    // -------------------------------------------------------------------------

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private GradientDrawable pillDrawable(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    private void ensureHudAttached() {
        if (hudAttached || windowManager == null) return;
        try {
            hudView = new LinearLayout(this);
            hudView.setOrientation(LinearLayout.HORIZONTAL);
            hudView.setGravity(Gravity.CENTER_VERTICAL);
            hudView.setBackground(pillDrawable(Color.parseColor("#E6071D17"), Color.parseColor("#10B981"), 22));
            hudView.setPadding(dp(12), dp(6), dp(8), dp(6));

            hudStatusText = new TextView(this);
            hudStatusText.setText("🐸 Froggy Ready");
            hudStatusText.setTextColor(Color.parseColor("#ECFDF5"));
            hudStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            hudStatusText.setTypeface(Typeface.DEFAULT_BOLD);
            hudStatusText.setMaxLines(1);
            hudStatusText.setMaxWidth(dp(185));
            hudView.addView(hudStatusText);

            hudActionBtn = new Button(this);
            hudActionBtn.setText("▶ Run");
            hudActionBtn.setAllCaps(false);
            hudActionBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            hudActionBtn.setTypeface(Typeface.DEFAULT_BOLD);
            hudActionBtn.setTextColor(Color.parseColor("#04231A"));
            hudActionBtn.setBackground(pillDrawable(Color.parseColor("#10B981"), 0, 14));
            hudActionBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
            hudActionBtn.setMinHeight(dp(30));
            hudActionBtn.setMinimumHeight(dp(30));
            hudActionBtn.setMinWidth(dp(56));
            hudActionBtn.setMinimumWidth(dp(56));
            LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            actLp.leftMargin = dp(8);
            hudActionBtn.setLayoutParams(actLp);
            hudActionBtn.setOnClickListener(v -> {
                if (running.get()) {
                    requestStop("Stopped from floating bar.");
                } else {
                    String fg = getActiveApplicationPackage();
                    boolean inGame = isAllowedFroggyPackage(fg);
                    RunConfig cfg = defaultRunConfig.withSkipLaunch(inGame);
                    startAutopilot(cfg);
                }
            });
            hudView.addView(hudActionBtn);

            Button hideBtn = new Button(this);
            hideBtn.setText("✕");
            hideBtn.setAllCaps(false);
            hideBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            hideBtn.setTextColor(Color.parseColor("#9CA3AF"));
            hideBtn.setBackground(pillDrawable(Color.parseColor("#18362E"), 0, 14));
            hideBtn.setPadding(dp(7), dp(4), dp(7), dp(4));
            hideBtn.setMinHeight(dp(30));
            hideBtn.setMinimumHeight(dp(30));
            hideBtn.setMinWidth(dp(30));
            hideBtn.setMinimumWidth(dp(30));
            LinearLayout.LayoutParams hideLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            hideLp.leftMargin = dp(6);
            hideBtn.setLayoutParams(hideLp);
            hideBtn.setOnClickListener(v -> {
                hudDismissedByUser = true;
                refreshHudOnMainThread();
            });
            hudView.addView(hideBtn);

            hudParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT
            );
            hudParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            hudParams.y = dp(42);
            hudView.setVisibility(View.GONE);
            windowManager.addView(hudView, hudParams);
            hudAttached = true;
            refreshHudNow();
        } catch (Throwable ignored) {
            hudAttached = false;
        }
    }

    private void detachHud() {
        if (!hudAttached || windowManager == null || hudView == null) return;
        try {
            windowManager.removeViewImmediate(hudView);
        } catch (Throwable ignored) {
        }
        hudAttached = false;
        hudView = null;
        hudParams = null;
    }

    private void refreshHudOnMainThread() {
        if (mainHandler != null) {
            mainHandler.post(this::refreshHudNow);
        }
    }

    private void refreshHudNow() {
        if (!hudAttached || hudView == null || hudParams == null || windowManager == null) return;
        boolean isRun = running.get();
        String fg = lastEventPackage;
        boolean inFroggy = isAllowedFroggyPackage(fg);
        boolean shouldShow = isRun || (showFloatingHudPref && !hudDismissedByUser && inFroggy);

        hudView.setVisibility(shouldShow ? View.VISIBLE : View.GONE);

        String shortHead = currentHeadline != null ? currentHeadline : "Ready";
        if (shortHead.length() > 26) shortHead = shortHead.substring(0, 25) + "…";
        hudStatusText.setText((isRun ? "⚡ " : "🐸 ") + shortHead);

        if (isRun) {
            hudActionBtn.setText("■ Stop");
            hudActionBtn.setTextColor(Color.WHITE);
            hudActionBtn.setBackground(pillDrawable(Color.parseColor("#EF4444"), 0, 14));
        } else {
            hudActionBtn.setText("▶ Run");
            hudActionBtn.setTextColor(Color.parseColor("#04231A"));
            hudActionBtn.setBackground(pillDrawable(Color.parseColor("#10B981"), 0, 14));
        }

        if (isRun && clearKeepScreenOnTask != null && mainHandler != null) {
            mainHandler.removeCallbacks(clearKeepScreenOnTask);
            clearKeepScreenOnTask = null;
        }
        updateKeepScreenOnFlag(isRun || hudKeepScreenOn);
    }

    private void updateKeepScreenOnFlag(boolean keepOn) {
        if (!hudAttached || hudView == null || hudParams == null || windowManager == null) return;
        int desiredFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | (keepOn ? WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON : 0);
        if (hudParams.flags != desiredFlags) {
            hudParams.flags = desiredFlags;
            try {
                windowManager.updateViewLayout(hudView, hudParams);
            } catch (Throwable ignored) {
            }
        }
    }

    private void setHudHiddenForScreenshot(boolean hidden) {
        if (!hudAttached || hudView == null || mainHandler == null) return;
        CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                if (hudView != null) {
                    if (hidden) {
                        hudView.setVisibility(View.INVISIBLE);
                    } else {
                        refreshHudNow();
                    }
                }
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(400, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // -------------------------------------------------------------------------
    // Notifications
    // -------------------------------------------------------------------------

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
            PowerManager.WakeLock wakeLock = null;
            hudKeepScreenOn = true;
            refreshHudOnMainThread();
            FroggyKeepAliveService.startSafely(this, "Organizing " + cfg.pattern + " layout (screen awake)...");

            try {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FroggyGeoStudio:AutopilotWake");
                    wakeLock.acquire(30 * 60 * 1000L); // 30 min safety cap for 100-250+ item runs
                }
            } catch (Throwable ignored) {
            }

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
                if (wakeLock != null && wakeLock.isHeld()) {
                    try {
                        wakeLock.release();
                    } catch (Throwable ignored) {
                    }
                }
                FroggyKeepAliveService.stopSafely(this);
                // Keep screen awake 15s so user can read final status pill, then release FLAG_KEEP_SCREEN_ON
                if (mainHandler != null) {
                    clearKeepScreenOnTask = () -> {
                        hudKeepScreenOn = false;
                        updateKeepScreenOnFlag(running.get());
                    };
                    mainHandler.postDelayed(clearKeepScreenOnTask, 15000L);
                } else {
                    hudKeepScreenOn = false;
                }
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
                if (!p.isEmpty() && !"com.android.systemui".equals(p) && !getPackageName().equals(p)) {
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
                            String p = r.getPackageName().toString();
                            if (!getPackageName().equals(p)) return p;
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

        emitStatus("Starting " + cfg.pattern,
                "Screen " + w + "x" + h + " | pattern=" + cfg.pattern + " | mode=" + cfg.mode
                        + " | maxDrawer=" + cfg.maxDrawerItems);
        postStatusNotification("Froggy Autopilot Running", "Preparing " + cfg.pattern + " layout (screen stays awake)...", true);

        if (!cfg.skipLaunch) {
            autoOpenFroggysWorld(w, h);
        } else {
            // If triggered from Floating HUD already inside Froggy's World, no 4s wait needed!
            String fgNow = getActiveApplicationPackage();
            if (!isAllowedFroggyPackage(fgNow)) {
                for (int sec = 4; sec >= 1; sec--) {
                    String msg = "Switch to Froggy's World... " + sec + "s";
                    emitStatus(msg, sec == 4 ? msg : null);
                    postStatusNotification("Switch to Froggy's World", msg, true);
                    sleepSafe(1000L, false);
                }
            } else {
                sleepSafe(400L, true);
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

        // Step 2: Capture initial frame BEFORE touching grid button to check if drawer is already open!
        emitStatus("Scanning island...", "Capturing high-res frame (ds=2) before toggling grid...");
        CapturedFrame frame1 = captureScreenDownsampled(2);
        if (frame1 == null) {
            throw new IllegalStateException("Could not capture screen. Ensure phone is unlocked.");
        }

        boolean scanIsland = "auto".equals(cfg.mode) || "island".equals(cfg.mode);
        boolean scanDrawer = "auto".equals(cfg.mode) || "drawer".equals(cfg.mode);

        boolean drawerAlreadyOpen = FroggyCore.isInventoryDrawerOpenDownsampled(
                frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile);

        List<FroggyCore.DetectedIslandItem> detectedIsland;
        List<FroggyCore.DetectedDrawerSlot> detectedDrawer;
        CapturedFrame lastDrawerFrame;

        if (!drawerAlreadyOpen) {
            // Open edit mode + yellow placement grid first so we calibrate the EXACT full-screen
            // island playfield bounds, while still scanning placed items on grid-free frame1!
            double[] gridBtn = findPlacementGridButton(w, h);
            emitStatus("Opening inventory...",
                    String.format(Locale.US, "Tapping placement grid button at (%.0f, %.0f)...", gridBtn[0], gridBtn[1]));
            tapSync((float) gridBtn[0], (float) gridBtn[1], w, h);
            sleepSafe(1500L, true);

            CapturedFrame frame2 = captureScreenDownsampled(2);
            if (frame2 == null) frame2 = frame1;

            boolean opened = FroggyCore.isInventoryDrawerOpenDownsampled(
                    frame2.dsArgb, frame2.dsW, frame2.dsH, frame2.downsample, profile)
                    || FroggyCore.meanRegionDiffDownsampled(
                    frame1.dsArgb, frame2.dsArgb, frame1.dsW, frame1.dsH, 0.12, 0.74, 0.88, 0.92) > 10.0;

            if (!opened) {
                emitStatus("Retrying grid button...", "Trying alternate bottom-left box position above nav bar...");
                tapSync((float) (w * 0.11), (float) (h * 0.875), w, h);
                sleepSafe(1400L, true);
                CapturedFrame retryFrame = captureScreenDownsampled(2);
                if (retryFrame != null) frame2 = retryFrame;
            }

            // Auto-calibrate full-screen island bounds from frame2's yellow placement grid
            profile = FroggyCore.autoCalibrateIslandBoundsDownsampled(
                    frame2.dsArgb, frame2.dsW, frame2.dsH, frame2.downsample, profile);
            double[] houseUv = FroggyCore.detectMushroomHouseDownsampled(
                    frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile);
            if (houseUv == null) {
                houseUv = FroggyCore.detectMushroomHouseDownsampled(
                        frame2.dsArgb, frame2.dsW, frame2.dsH, frame2.downsample, profile);
            }
            if (houseUv != null) {
                profile.house = new FroggyCore.CircleObstacle(houseUv[0], houseUv[1], profile.house.r, profile.house.buffer);
                emitStatus("Calibrated House",
                        String.format(Locale.US, "Calibrated full playfield (sx=%.0f, sy=%.0f) & House (%.2f, %.2f)",
                                profile.sx, profile.sy, profile.house.u, profile.house.v));
            }

            // Detect ALL placed island ornamentals (up to 250) on grid-free frame1!
            detectedIsland = scanIsland
                    ? FroggyCore.detectPlacedIslandBlobsDownsampled(
                    frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile, 250)
                    : Collections.emptyList();

            lastDrawerFrame = frame2;
            detectedDrawer = scanDrawer
                    ? FroggyCore.detectDrawerSlotsDownsampled(
                    frame2.dsArgb, frame2.dsW, frame2.dsH, frame2.downsample, profile, 5)
                    : Collections.emptyList();
        } else {
            // Inventory drawer is ALREADY open — do NOT tap grid button (which would close it)!
            emitStatus("Inventory already open", "Drawer detected open — calibrating full playfield & scanning up to 250 items...");
            FroggyCore.VisionScanResult openScan = FroggyCore.scanDownsampledArgb(
                    frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile, scanIsland, scanDrawer);
            profile = openScan.calibratedProfile;
            detectedIsland = openScan.islandItems;
            detectedDrawer = openScan.drawerSlots;
            lastDrawerFrame = frame1;
            if (openScan.houseCalibrated) {
                emitStatus("Calibrated House",
                        String.format(Locale.US, "Calibrated full playfield (sx=%.0f, sy=%.0f) & House (%.2f, %.2f)",
                                profile.sx, profile.sy, profile.house.u, profile.house.v));
            }
        }

        emitStatus("Found " + detectedIsland.size() + " island + " + detectedDrawer.size() + " drawer",
                "Vision scan: " + detectedIsland.size() + " placed island item(s), "
                        + detectedDrawer.size() + " owned drawer card(s) visible on page 1.");

        // Phase 1: Build exact gap-free pattern for ALL confirmed placed island items + Page-1 drawer cards
        List<FroggyCore.PlacedItem> placedItems = new ArrayList<>();
        if (scanIsland) {
            for (int i = 0; i < detectedIsland.size(); i++) {
                FroggyCore.DetectedIslandItem blob = detectedIsland.get(i);
                FroggyCore.ItemSpec spec = FroggyCore.syntheticVisionItem(i + 1, blob.colorFamily, blob.footprintRadius, true);
                placedItems.add(new FroggyCore.PlacedItem("island_" + (i + 1), spec, true, blob.u, blob.v));
            }
        }

        int page1DrawerTake = scanDrawer
                ? Math.min(detectedDrawer.size(), cfg.maxDrawerItems > 0 ? cfg.maxDrawerItems : detectedDrawer.size())
                : 0;
        for (int i = 0; i < page1DrawerTake; i++) {
            FroggyCore.DetectedDrawerSlot card = detectedDrawer.get(i);
            FroggyCore.ItemSpec spec = FroggyCore.syntheticVisionItem(i + 1, card.colorFamily, 0.060, false);
            placedItems.add(new FroggyCore.PlacedItem("drawer_" + (i + 1), spec, false, 0.0, 0.0));
        }

        if (placedItems.isEmpty()) {
            throw new IllegalStateException(
                    "No placed island ornamentals or owned drawer items detected. "
                            + "Make sure Froggy's World is visible with your island loaded and try again.");
        }

        // Step 4: Solve optimal geometric pattern + seed-safe move plan (auto-scales density for 100-250+ items!)
        FroggyCore.OptimizationPlan plan = FroggyCore.optimizeLayout(
                placedItems, cfg.pattern, profile, cfg.symmetry, cfg.plane);

        String planSummary = String.format(
                Locale.US,
                "Solved %s: %d items, %d drags, %d cycles broken, %d Stash detours, 0 seeds reverted.",
                cfg.pattern, plan.totalItems, plan.moves.size(), plan.cyclesBroken, plan.stashDetours
        );
        emitStatus("Moving " + plan.moves.size() + " items", planSummary);
        postStatusNotification("Organizing Froggy's World", planSummary + " Swipe Home or tap STOP to cancel.", true);

        // Step 5: Execute Phase 1 drags (all placed island items + Page 1 drawer items)
        int executed = 0;
        int drawerPlacedCount = 0;
        int drawerPageIdx = 0;
        boolean briskPacing = plan.moves.size() >= 45 || cfg.maxDrawerItems >= 45;
        long interMoveSleepMs = briskPacing ? 210L : 330L;
        List<FroggyCore.DetectedDrawerSlot> currentDrawerSlots = new ArrayList<>(detectedDrawer.subList(0, page1DrawerTake));
        boolean pannedNorth = false;
        double panShiftY = h * 0.16;
        double safeDropMaxY = profile.bottomDrawerY - 38.0;

        for (int idx = 0; idx < plan.moves.size(); idx++) {
            FroggyCore.MoveStep mv = plan.moves.get(idx);
            checkContinue(true);

            String progressText = (idx + 1) + "/" + plan.moves.size() + " " + cfg.pattern;
            String logDetail = "Move " + (idx + 1) + "/" + plan.moves.size() + " [" + mv.action + "] " + mv.itemName;
            emitStatus(progressText, logDetail + (mv.stashDetour ? " (Stash detour)" : ""));
            if (idx % 3 == 0 || idx == plan.moves.size() - 1) {
                postStatusNotification("Froggy Autopilot (" + (idx + 1) + "/" + plan.moves.size() + ")", logDetail, true);
            }

            if (mv.panCameraNorthFirst && !pannedNorth) {
                // Start camera pan in left ocean margin so it never grabs a centered ornamental!
                swipeSync((float) (w * 0.06), (float) (h * 0.56), (float) (w * 0.06), (float) (h * 0.56 - panShiftY), 380L, w, h);
                pannedNorth = true;
                sleepSafe(240L, true);
            } else if (!mv.panCameraNorthFirst && pannedNorth) {
                swipeSync((float) (w * 0.06), (float) (h * 0.40), (float) (w * 0.06), (float) (h * 0.40 + panShiftY), 380L, w, h);
                pannedNorth = false;
                sleepSafe(240L, true);
            }

            double yAdj = pannedNorth ? -panShiftY : 0.0;

            if ("PLACE_FROM_INVENTORY".equals(mv.action)) {
                if (currentDrawerSlots.isEmpty()) continue;
                FroggyCore.DetectedDrawerSlot card = currentDrawerSlots.remove(currentDrawerSlots.size() - 1);
                double[] startPx = new double[] { card.screenX, card.screenY };
                double[] targetPx = mv.waypointsScreen.get(mv.waypointsScreen.size() - 1);
                double destY = Math.min(safeDropMaxY, targetPx[1] + yAdj);
                double[] pullMid = new double[] {
                        startPx[0],
                        Math.min(startPx[1] - 180.0, profile.bottomDrawerY - 120.0)
                };
                List<double[]> pathPx = Arrays.asList(startPx, pullMid, new double[] { targetPx[0], destY });
                holdAndGlideSync(pathPx, w, h, briskPacing);
                executed++;
                drawerPlacedCount++;
            } else {
                List<double[]> pathPx = new ArrayList<>(mv.waypointsScreen.size());
                for (int k = 0; k < mv.waypointsScreen.size(); k++) {
                    double[] pt = mv.waypointsScreen.get(k);
                    double py = pt[1] + yAdj;
                    if (k == mv.waypointsScreen.size() - 1) {
                        py = Math.min(safeDropMaxY, py);
                    }
                    pathPx.add(new double[] { pt[0], py });
                }
                holdAndGlideSync(pathPx, w, h, briskPacing);
                executed++;
            }

            sleepSafe(interMoveSleepMs, true);
        }

        if (pannedNorth) {
            swipeSync((float) (w * 0.06), (float) (h * 0.40), (float) (w * 0.06), (float) (h * 0.40 + panShiftY), 380L, w, h);
            pannedNorth = false;
            sleepSafe(240L, true);
        }

        // Phase 2: Automatic Multi-Page Drawer Continuation Waves (streams remaining owned drawer pages up to 250 items!)
        if (scanDrawer && drawerPlacedCount < cfg.maxDrawerItems && cfg.drawerPages > 1 && !detectedDrawer.isEmpty()) {
            List<double[]> occupiedUv = new ArrayList<>(plan.finalTargetsIsland);
            List<Double> occupiedRad = new ArrayList<>(plan.finalRadii);
            double drawerY = profile.bottomDrawerY + (h - profile.bottomDrawerY) * 0.42;

            while (drawerPlacedCount < cfg.maxDrawerItems && drawerPageIdx + 1 < cfg.drawerPages) {
                checkContinue(true);
                emitStatus("Drawer page " + (drawerPageIdx + 2) + "...",
                        "Swiping inventory drawer to page " + (drawerPageIdx + 2) + " (" + executed + " moved so far)...");
                swipeSync((float) (w * 0.84), (float) drawerY, (float) (w * 0.18), (float) drawerY, 390L, w, h);
                drawerPageIdx++;
                sleepSafe(520L, true);

                CapturedFrame nextFrame = captureScreenDownsampled(2);
                if (nextFrame == null) break;
                double diff = FroggyCore.meanRegionDiffDownsampled(
                        lastDrawerFrame.dsArgb, nextFrame.dsArgb,
                        nextFrame.dsW, nextFrame.dsH, 0.06, 0.74, 0.94, 0.92);
                lastDrawerFrame = nextFrame;
                if (diff <= 5.0) {
                    emitStatus("Drawer end reached", "Reached end of owned inventory drawer.");
                    break;
                }

                List<FroggyCore.DetectedDrawerSlot> waveCards = new ArrayList<>(
                        FroggyCore.detectDrawerSlotsDownsampled(
                                nextFrame.dsArgb, nextFrame.dsW, nextFrame.dsH, nextFrame.downsample, profile, 5));
                if (waveCards.isEmpty()) break;

                int remainingBudget = cfg.maxDrawerItems - drawerPlacedCount;
                if (waveCards.size() > remainingBudget) {
                    waveCards = new ArrayList<>(waveCards.subList(0, remainingBudget));
                }

                List<double[]> waveSlots = FroggyCore.planContinuationWaveSlots(
                        occupiedUv, occupiedRad, waveCards.size(), cfg.pattern, profile, cfg.symmetry, cfg.plane);

                for (int k = 0; k < waveCards.size() && k < waveSlots.size(); k++) {
                    checkContinue(true);
                    // Pull right-to-left so cards on left don't shift
                    FroggyCore.DetectedDrawerSlot card = waveCards.get(waveCards.size() - 1 - k);
                    double[] target = waveSlots.get(k);
                    double[] startPx = new double[] { card.screenX, card.screenY };
                    double[] pullMid = new double[] {
                            startPx[0],
                            Math.min(startPx[1] - 180.0, profile.bottomDrawerY - 120.0)
                    };
                    double destY = Math.min(safeDropMaxY, target[1]);

                    String prog = "Wave p" + (drawerPageIdx + 1) + " #" + (executed + 1);
                    emitStatus(prog, "Placing page " + (drawerPageIdx + 1) + " item #" + (executed + 1));
                    holdAndGlideSync(Arrays.asList(startPx, pullMid, new double[] { target[0], destY }), w, h, true);
                    occupiedUv.add(new double[] { target[2], target[3] });
                    occupiedRad.add(target[4]);
                    executed++;
                    drawerPlacedCount++;
                    sleepSafe(interMoveSleepMs, true);
                }
            }
        }

        String doneMsg = "Completed! Arranged " + executed + " moves (" + detectedIsland.size()
                + " island + " + drawerPlacedCount + " drawer) into " + cfg.pattern + " (0 seeds reverted).";
        emitStatus("Done! (" + executed + " moved)", doneMsg);
        postStatusNotification("Froggy's World Organized!", doneMsg, false);
    }

    private void autoOpenFroggysWorld(int w, int h) {
        emitStatus("Opening Weather...", "Launching Google Search for 'weather'...");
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

            PlayButtonHit hit = findPlayButtonInTree(w, h);
            if (hit == null) {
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
                emitStatus("Scrolling Weather...", "Weather Play icon not yet visible; scrolling down once...");
                swipeSync((float) (w * 0.5), (float) (h * 0.68), (float) (w * 0.5), (float) (h * 0.34), 380L, w, h);
                sleepSafe(1600L, false);
            }
        }

        emitStatus("Waiting for island...",
                "Play button was not auto-detected. Continuing if Froggy's World is already visible...");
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
    // Off-Main-Thread API 30+ Rate-Limited Screenshot Capture (HUD Hidden)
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
        ExecutorService capExec = screenshotExecutor;
        if (capExec == null || capExec.isShutdown()) {
            capExec = Executors.newSingleThreadExecutor();
            screenshotExecutor = capExec;
        }

        for (int attempt = 0; attempt < 2; attempt++) {
            long sinceLast = SystemClock.elapsedRealtime() - lastScreenshotMs;
            if (lastScreenshotMs > 0L && sinceLast < 1180L) {
                sleepSafe(1180L - sinceLast, false);
            }
            checkContinue(false);

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<CapturedFrame> outRef = new AtomicReference<>(null);
            AtomicInteger errRef = new AtomicInteger(0);

            setHudHiddenForScreenshot(true);
            sleepSafe(85L, false);

            try {
                lastScreenshotMs = SystemClock.elapsedRealtime();
                takeScreenshot(Display.DEFAULT_DISPLAY, capExec, new TakeScreenshotCallback() {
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
            } finally {
                setHudHiddenForScreenshot(false);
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
    // Native Non-Zero-Length 3-Stage Gesture Dispatch + Single-Stroke Fallback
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
        p.lineTo(clampCoord(cx + 1.0, w), clampCoord(cy + 1.0, h));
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
     * Continuous 3-stage WebGL drag with strictly non-zero path lengths (>= 2.1px) and exact
     * endpoint continuity across stages, plus automatic single-stroke fallback on transient cancel.
     */
    private void holdAndGlideSync(List<double[]> waypointsPx, int w, int h, boolean brisk) {
        if (waypointsPx == null || waypointsPx.size() < 2) return;

        float x0 = clampCoord(waypointsPx.get(0)[0], w);
        float y0 = clampCoord(waypointsPx.get(0)[1], h);
        float xn = clampCoord(waypointsPx.get(waypointsPx.size() - 1)[0], w);
        float yn = clampCoord(waypointsPx.get(waypointsPx.size() - 1)[1], h);

        float dirX = (xn >= x0) ? 1.5f : -1.5f;
        float dirY = (yn >= y0) ? 1.5f : -1.5f;
        float x0m = clampCoord(x0 + dirX, w);
        float y0m = clampCoord(y0 + dirY, h);
        float xnm = clampCoord(xn - dirX, w);
        float ynm = clampCoord(yn - dirY, h);

        long holdDurMs = brisk ? 220L : 260L;
        long settleDurMs = brisk ? 85L : 110L;

        // Stage 1: Non-zero micro-dwell grab (well inside 24px touchSlop)
        Path holdPath = new Path();
        holdPath.moveTo(x0, y0);
        holdPath.lineTo(x0m, y0m);
        GestureDescription.StrokeDescription stage1 = new GestureDescription.StrokeDescription(holdPath, 0L, holdDurMs, true);
        if (!dispatchGestureSync(new GestureDescription.Builder().addStroke(stage1).build(), 3000L)) {
            checkContinue(true);
            sleepSafe(200L, true);
            singleStrokeFallbackDrag(waypointsPx, w, h);
            return;
        }

        // Stage 2: Smooth multi-waypoint glide starting identically at (x0m, y0m) -> ending at (xnm, ynm)
        Path glidePath = new Path();
        glidePath.moveTo(x0m, y0m);
        double totalPx = 0.0;
        float prevX = x0m, prevY = y0m;
        for (int i = 1; i < waypointsPx.size() - 1; i++) {
            float wx = clampCoord(waypointsPx.get(i)[0], w);
            float wy = clampCoord(waypointsPx.get(i)[1], h);
            totalPx += Math.hypot(wx - prevX, wy - prevY);
            glidePath.lineTo(wx, wy);
            prevX = wx;
            prevY = wy;
        }
        totalPx += Math.hypot(xnm - prevX, ynm - prevY);
        glidePath.lineTo(xnm, ynm);

        long glideDurMs = brisk
                ? Math.max(420L, Math.min(880L, (long) (totalPx * 0.52)))
                : Math.max(560L, Math.min(1150L, (long) (totalPx * 0.65)));
        GestureDescription.StrokeDescription stage2 = stage1.continueStroke(glidePath, 0L, glideDurMs, true);
        if (!dispatchGestureSync(new GestureDescription.Builder().addStroke(stage2).build(), glideDurMs + 3000L)) {
            checkContinue(true);
            sleepSafe(200L, true);
            singleStrokeFallbackDrag(waypointsPx, w, h);
            return;
        }

        // Stage 3: Non-zero micro-settle & lift starting identically at (xnm, ynm) -> (xn, yn)
        Path settlePath = new Path();
        settlePath.moveTo(xnm, ynm);
        settlePath.lineTo(xn, yn);
        GestureDescription.StrokeDescription stage3 = stage2.continueStroke(settlePath, 0L, settleDurMs, false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stage3).build(), 3000L);
    }

    private void singleStrokeFallbackDrag(List<double[]> waypointsPx, int w, int h) {
        if (waypointsPx == null || waypointsPx.size() < 2) return;
        float x0 = clampCoord(waypointsPx.get(0)[0], w);
        float y0 = clampCoord(waypointsPx.get(0)[1], h);
        Path p = new Path();
        p.moveTo(x0, y0);
        // 10 micro-dwell oscillations within +/-2px at start to hold-grab inside a single StrokeDescription
        for (int k = 0; k < 10; k++) {
            float ox = (k % 2 == 0) ? 2.0f : -2.0f;
            float oy = (k % 2 == 0) ? 2.0f : -2.0f;
            p.lineTo(clampCoord(x0 + ox, w), clampCoord(y0 + oy, h));
        }
        for (int i = 1; i < waypointsPx.size(); i++) {
            p.lineTo(clampCoord(waypointsPx.get(i)[0], w), clampCoord(waypointsPx.get(i)[1], h));
        }
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0L, 950L, false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stroke).build(), 4000L);
    }
}
