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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Native Android AccessibilityService autopilot for Google's Froggy's World (v2.5.0).
 * - Zero Wireless Debugging, zero ADB, zero QR codes, zero network traffic.
 * - Off-main-thread API 30+ takeScreenshot() at downsample=2 (no main-thread ANR).
 * - Compact TYPE_ACCESSIBILITY_OVERLAY Floating Live HUD with FLAG_KEEP_SCREEN_ON
 *   + timed PARTIAL_WAKE_LOCK while organizing (zero risky background FGS calls).
 * - Verified Editor-Mode open loop (full-width drawer wing + yellow-grid detection).
 * - 100% stationary camera (zero ping-pong pans), safe non-Back-gesture screen insets,
 *   isometric tile-base grabbing, visibly-empty turf snapping, & closed-loop drift checkpoints.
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
        public final String mode; // sweep, auto, harvest, island, drawer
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
    private static volatile RunConfig defaultRunConfig = new RunConfig("concentric", "sweep", 6, "island", 25, 240, false);

    private static final List<String> logBuffer = Collections.synchronizedList(new ArrayList<>());
    private static final CopyOnWriteArrayList<StatusListener> listeners = new CopyOnWriteArrayList<>();

    private volatile String lastEventPackage = "";
    private volatile long lastScreenshotMs = 0L;
    private volatile long hudHoldVisibleUntilMs = 0L;
    private volatile long lastNotifMs = 0L;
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
        emitStatus("Autopilot Ready", "Accessibility service connected (v2.5.0).");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getPackageName() != null) {
            String pkg = event.getPackageName().toString();
            if (!pkg.isEmpty() && !"android".equals(pkg) && !"com.android.systemui".equals(pkg)) {
                // On Pixel phones, Quickstep gesture bar runs inside nexuslauncher; ignore transient
                // Quickstep events while Froggy's World is still the top full-screen app window.
                if ("com.google.android.apps.nexuslauncher".equals(pkg)) {
                    String topWin = getTopFullscreenAppWindowPackage();
                    if (isAllowedFroggyPackage(topWin)) {
                        return;
                    }
                }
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
        cancelStatusNotification();
        FroggyKeepAliveService.stopSafely(this);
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
            hudStatusText.setMaxWidth(dp(235));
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
        if (!inFroggy && (fg == null || fg.isEmpty() || getPackageName().equals(fg))) {
            inFroggy = isAllowedFroggyPackage(getActiveApplicationPackage());
        }
        boolean holdVisible = SystemClock.elapsedRealtime() < hudHoldVisibleUntilMs;
        boolean shouldShow = isRun || (showFloatingHudPref && !hudDismissedByUser && (inFroggy || holdVisible));

        hudView.setVisibility(shouldShow ? View.VISIBLE : View.GONE);

        String shortHead = currentHeadline != null ? currentHeadline : "Ready";
        if (shortHead.length() > 34) shortHead = shortHead.substring(0, 33) + "…";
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

    private void postStatusNotificationThrottled(String title, String body, boolean ongoing) {
        long now = SystemClock.elapsedRealtime();
        if (ongoing && (now - lastNotifMs) < 6000L) return;
        lastNotifMs = now;
        postStatusNotification(title, body, ongoing);
    }

    private void postStatusNotification(String title, String body, boolean ongoing) {
        if (notificationManager == null) return;
        lastNotifMs = SystemClock.elapsedRealtime();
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
            hudHoldVisibleUntilMs = 0L;
            refreshHudOnMainThread();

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
                String msg = sse.getMessage() != null ? sse.getMessage() : "Stopped";
                String shortStop = msg.startsWith("Stopped")
                        ? "Stopped"
                        : (msg.startsWith("Emergency") ? "Left Froggy's World" : msg);
                emitStatus(shortStop, msg);
                postStatusNotification("Froggy Autopilot Stopped", msg, false);
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                emitStatus("Error: " + msg, "Autopilot error: " + msg);
                postStatusNotification("Froggy Autopilot Error", msg, false);
            } finally {
                running.set(false);
                hudHoldVisibleUntilMs = SystemClock.elapsedRealtime() + 60_000L;
                FroggyKeepAliveService.stopSafely(this);
                if (wakeLock != null && wakeLock.isHeld()) {
                    try {
                        wakeLock.release();
                    } catch (Throwable ignored) {
                    }
                }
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
                // Pause (dispatching zero touches) up to 950ms to distinguish transient Pixel Quickstep
                // / screenshot-overlay focus blips from a real user switch to Home / another app.
                long confirmDeadline = SystemClock.elapsedRealtime() + 950L;
                while (SystemClock.elapsedRealtime() < confirmDeadline) {
                    if (cancelRequested.get()) {
                        throw new SafetyStopException("Stopped by user request.");
                    }
                    try {
                        Thread.sleep(160L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new SafetyStopException("Interrupted.");
                    }
                    fg = getActiveApplicationPackage();
                    if (fg.isEmpty() || isAllowedFroggyPackage(fg)) {
                        return;
                    }
                }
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

    private String getTopFullscreenAppWindowPackage() {
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows == null || windows.isEmpty()) return "";
            int[] sz = getScreenSize();
            int minW = (int) (sz[0] * 0.65);
            int minH = (int) (sz[1] * 0.45);
            Rect rect = new Rect();
            String bestPkg = "";
            int bestLayer = Integer.MIN_VALUE;
            for (AccessibilityWindowInfo win : windows) {
                if (win == null || win.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                win.getBoundsInScreen(rect);
                if (rect.width() < minW || rect.height() < minH) continue;
                AccessibilityNodeInfo r = win.getRoot();
                if (r == null || r.getPackageName() == null) continue;
                String p = r.getPackageName().toString();
                if (p.isEmpty() || "com.android.systemui".equals(p) || getPackageName().equals(p)) continue;
                int layer = win.getLayer();
                if (layer >= bestLayer) {
                    bestLayer = layer;
                    bestPkg = p;
                }
            }
            return bestPkg;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private String getActiveApplicationPackage() {
        // 1. Prefer highest-layer full-screen TYPE_APPLICATION window (ignores Pixel Quickstep bar overlays)
        String topFullscreen = getTopFullscreenAppWindowPackage();
        if (!topFullscreen.isEmpty()) {
            return topFullscreen;
        }
        // 2. Fallback to active window root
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

        // Phase 0: Weather Currency (Sun/Moon/Waterdrop/Snowflake) & Magic Ground Sparkle Harvester
        boolean isSweepMode = "sweep".equals(cfg.mode);
        boolean isHarvestOnly = "harvest".equals(cfg.mode);
        int harvestedSparkles = 0;
        int harvestedTokens = 0;

        emitStatus("Scanning island...", "Capturing high-res frame (ds=2)...");
        CapturedFrame frame1 = captureScreenDownsampled(2);
        if (frame1 == null) {
            throw new IllegalStateException("Could not capture screen. Ensure phone is unlocked.");
        }

        boolean initialDrawerOpen = FroggyCore.isInventoryDrawerOpenDownsampled(
                frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile);

        if (isHarvestOnly || isSweepMode || ("auto".equals(cfg.mode) && !initialDrawerOpen)) {
            int maxHarvestRounds = isHarvestOnly ? 3 : (isSweepMode ? 2 : 1);
            if (initialDrawerOpen && (isHarvestOnly || isSweepMode)) {
                // Close inventory briefly so Normal Play Mode sparkles & currency icons on the ground are accessible
                List<double[]> closeCands = buildEditButtonCandidates(frame1, profile, w, h);
                if (!closeCands.isEmpty()) {
                    emitStatus("Closing drawer to harvest...", "Closing inventory briefly to tap sparkles & currency icons...");
                    tapSync((float) closeCands.get(0)[0], (float) closeCands.get(0)[1], w, h);
                    sleepSafe(1350L, true);
                    CapturedFrame afterClose = captureScreenDownsampled(2);
                    if (afterClose != null) frame1 = afterClose;
                }
            }
            int[] harv = harvestCurrencyAndSparkles(frame1, profile, w, h, maxHarvestRounds);
            harvestedSparkles = harv[0];
            harvestedTokens = harv[1];

            if (isHarvestOnly) {
                String harvDone = "Harvested " + harvestedSparkles + " magic sparkle(s) & "
                        + harvestedTokens + " currency token(s) (Sun/Moon/Waterdrop/Snowflake)!";
                emitStatus("Done! (" + (harvestedSparkles + harvestedTokens) + " collected)", harvDone);
                postStatusNotification("Froggy Currency Harvested!", harvDone, false);
                return;
            }
            // Capture fresh Normal-Mode frame right before opening inventory
            CapturedFrame fresh = captureScreenDownsampled(2);
            if (fresh != null) frame1 = fresh;
        }

        boolean scanIsland = isSweepMode || "auto".equals(cfg.mode) || "island".equals(cfg.mode);
        boolean scanDrawer = isSweepMode || "auto".equals(cfg.mode) || "drawer".equals(cfg.mode);

        boolean drawerAlreadyOpen = FroggyCore.isInventoryDrawerOpenDownsampled(
                frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile);

        CapturedFrame closedFrame = null;
        CapturedFrame openFrame = null;
        List<FroggyCore.DetectedIslandItem> detectedIsland;
        List<FroggyCore.DetectedDrawerSlot> detectedDrawer;
        CapturedFrame lastDrawerFrame;

        if (!drawerAlreadyOpen) {
            List<double[]> editCandidates = buildEditButtonCandidates(frame1, profile, w, h);
            int maxTries = Math.min(5, editCandidates.size());
            CapturedFrame beforeTap = frame1;
            double actualDrawerTopY = profile.bottomDrawerY;
            boolean confirmedOpen = false;

            for (int t = 0; t < maxTries; t++) {
                checkContinue(true);
                double[] cand = editCandidates.get(t);
                emitStatus("Opening inventory (" + (t + 1) + "/" + maxTries + ")...",
                        String.format(Locale.US, "Tapping bottom-left box icon #%d at (%.0f, %.0f)...",
                                t + 1, cand[0], cand[1]));
                tapSync((float) cand[0], (float) cand[1], w, h);
                sleepSafe(1500L, true);

                CapturedFrame afterTap = captureScreenDownsampled(2);
                if (afterTap == null) continue;

                FroggyCore.DrawerToggleCheck chk = FroggyCore.verifyDrawerOpenedTransitionDownsampled(
                        beforeTap.dsArgb, afterTap.dsArgb, beforeTap.dsW, beforeTap.dsH, beforeTap.downsample, profile);
                emitStatus("Checking grid...",
                        String.format(Locale.US, "Box tap #%d (%.0f,%.0f): chg=%.0f%% diff=%.1f +Y=%d -Y=%d topY=%.0f",
                                t + 1, cand[0], cand[1], chk.drawerChangedFrac * 100.0, chk.drawerMeanDiff,
                                chk.newYellowPixels, chk.lostYellowPixels, chk.detectedDrawerTopY));

                if (chk.accidentallyClosed) {
                    emitStatus("Re-opening inventory...",
                            "Detected accidental toggle-close — re-tapping same box icon...");
                    tapSync((float) cand[0], (float) cand[1], w, h);
                    sleepSafe(1500L, true);
                    CapturedFrame reopen = captureScreenDownsampled(2);
                    if (reopen != null) {
                        chk = FroggyCore.verifyDrawerOpenedTransitionDownsampled(
                                afterTap.dsArgb, reopen.dsArgb, afterTap.dsW, afterTap.dsH, afterTap.downsample, profile);
                        beforeTap = afterTap;
                        afterTap = reopen;
                    }
                }

                if (chk.opened) {
                    closedFrame = beforeTap;
                    openFrame = afterTap;
                    actualDrawerTopY = chk.detectedDrawerTopY;
                    confirmedOpen = true;
                    emitStatus("Inventory open!",
                            String.format(Locale.US, "Inventory & grid confirmed open at (%.0f, %.0f) drawerTopY=%.0f",
                                    cand[0], cand[1], actualDrawerTopY));
                    break;
                }
            }

            if (!confirmedOpen || openFrame == null) {
                throw new SafetyStopException(
                        "Could not open bottom-left inventory box — open grid manually & tap ▶ Run.");
            }

            profile = profile.withDrawerTopY(actualDrawerTopY);
            profile = FroggyCore.calibrateFromGridDiffDownsampled(
                    closedFrame.dsArgb, openFrame.dsArgb, openFrame.dsW, openFrame.dsH, openFrame.downsample, profile);
            double[] houseUv = FroggyCore.detectMushroomHouseDownsampled(
                    openFrame.dsArgb, openFrame.dsW, openFrame.dsH, openFrame.downsample, profile);
            if (houseUv == null && closedFrame != null) {
                houseUv = FroggyCore.detectMushroomHouseDownsampled(
                        closedFrame.dsArgb, closedFrame.dsW, closedFrame.dsH, closedFrame.downsample, profile);
            }
            if (houseUv != null) {
                profile.house = new FroggyCore.CircleObstacle(houseUv[0], houseUv[1], profile.house.r, profile.house.buffer);
                emitStatus("Calibrated House",
                        String.format(Locale.US, "Calibrated open-grid playfield (sx=%.0f, sy=%.0f, drawerY=%.0f) & House (%.2f, %.2f)",
                                profile.sx, profile.sy, profile.bottomDrawerY, profile.house.u, profile.house.v));
            }

            // Scan island items & 12-slot drawer cards directly on the live OPEN Edit-Mode frame
            detectedIsland = scanIsland
                    ? FroggyCore.detectPlacedIslandBlobsDownsampled(
                    openFrame.dsArgb, openFrame.dsW, openFrame.dsH, openFrame.downsample, profile, 250)
                    : Collections.emptyList();
            lastDrawerFrame = openFrame;
            detectedDrawer = scanDrawer
                    ? FroggyCore.detectDrawerSlotsDownsampled(
                    openFrame.dsArgb, openFrame.dsW, openFrame.dsH, openFrame.downsample, profile, 12)
                    : Collections.emptyList();
        } else {
            openFrame = frame1;
            int hRow = FroggyCore.findHorizontalDrawerTopRowDownsampled(
                    openFrame.dsArgb, openFrame.dsW, openFrame.dsH, openFrame.downsample, profile);
            if (hRow > 0) {
                profile = profile.withDrawerTopY(hRow * openFrame.downsample);
            }
            emitStatus("Inventory open", "Inventory drawer confirmed open — calibrating playfield & scanning...");
            FroggyCore.VisionScanResult openScan = FroggyCore.scanDownsampledArgb(
                    openFrame.dsArgb, openFrame.dsW, openFrame.dsH, openFrame.downsample, profile, scanIsland, scanDrawer);
            profile = openScan.calibratedProfile;
            detectedIsland = openScan.islandItems;
            detectedDrawer = openScan.drawerSlots;
            lastDrawerFrame = openFrame;
            if (openScan.houseCalibrated) {
                emitStatus("Calibrated House",
                        String.format(Locale.US, "Calibrated open-grid playfield (sx=%.0f, sy=%.0f, drawerY=%.0f) & House (%.2f, %.2f)",
                                profile.sx, profile.sy, profile.bottomDrawerY, profile.house.u, profile.house.v));
            }
        }

        // Exact unclamped touch bounds for grabbing items vs conservative safe drop margins
        double grabMinX = Math.max(54.0, w * 0.042);
        double grabMaxX = w - grabMinX;
        double grabMinY = Math.max(118.0, profile.topHeaderY + 16.0);
        double grabMaxY = profile.bottomDrawerY - 18.0;

        double safeLeftX = Math.max(96.0, w * 0.072);
        double safeRightX = Math.min(w - 96.0, w * 0.928);
        double safeTopY = Math.max(profile.topHeaderY + 42.0, h * 0.135);
        double safeBottomY = profile.bottomDrawerY - 46.0;

        // Reference landmark for 2D camera-drift lock during both pickup sweep & geometric redeploy
        CapturedFrame latestFrame = openFrame;
        int[] turfRgb = FroggyCore.estimateIslandTurfRgbDownsampled(
                latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample, profile);
        double[] refHouseUv = FroggyCore.detectMushroomHouseDownsampled(
                latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample, profile);
        double[] refHouseScreen = refHouseUv != null ? profile.islandToScreen(refHouseUv[0], refHouseUv[1]) : null;
        double refLandX = refHouseScreen != null
                ? clampRange(refHouseScreen[0], w * 0.22, w * 0.78)
                : clampRange(profile.cx, w * 0.22, w * 0.78);
        double refLandY = refHouseScreen != null
                ? clampRange(refHouseScreen[1], h * 0.22, Math.min(h * 0.64, profile.bottomDrawerY - 120.0))
                : clampRange(profile.cy, h * 0.22, Math.min(h * 0.64, profile.bottomDrawerY - 120.0));
        double camShiftX = 0.0;
        double camShiftY = 0.0;
        long activeHoldMs = 310L;
        long interMoveSleepMs = 280L;

        // Phase 2 (Sweep Mode): Pick up multiple ground items into the open inventory until collected / filled out!
        int collectedToInventory = 0;
        int initialDrawerCount = detectedDrawer.size();
        if (isSweepMode && !detectedIsland.isEmpty()) {
            List<FroggyCore.DetectedIslandItem> pickupOrder = FroggyCore.orderItemsForInventoryStacking(detectedIsland);
            double invDropY = Math.min(h * 0.865, Math.min(h - 230.0,
                    profile.bottomDrawerY + Math.max(74.0, (h - profile.bottomDrawerY) * 0.36)));
            double[] dropXFracs = new double[] { 0.36, 0.46, 0.56, 0.64 };
            Set<String> rejectedColors = new HashSet<>();
            int consecutiveRejects = 0;
            int attempted = 0;
            int maxPickupCap = Math.min(pickupOrder.size(), cfg.maxDrawerItems > 0 ? cfg.maxDrawerItems : 220);

            emitStatus("Collecting into inventory...",
                    "Inventory sweep: picking up up to " + maxPickupCap + " ground items (grouped by color for max stacking)...");

            int i = 0;
            while (i < pickupOrder.size() && attempted < maxPickupCap) {
                checkContinue(true);
                List<double[]> batchPts = new ArrayList<>(4);
                List<String> batchColors = new ArrayList<>(4);
                CapturedFrame preBatchFrame = latestFrame;

                while (i < pickupOrder.size() && batchPts.size() < 4 && attempted < maxPickupCap) {
                    FroggyCore.DetectedIslandItem item = pickupOrder.get(i++);
                    if (rejectedColors.contains(item.colorFamily)) continue;
                    double sx = item.grabX + camShiftX;
                    double sy = item.grabY + camShiftY;
                    if (sx < grabMinX || sx > grabMaxX || sy < grabMinY || sy > grabMaxY) continue;

                    double dropX = clampSafeDragX(w * dropXFracs[attempted % dropXFracs.length], w);
                    double midY = Math.max(sy, Math.min(profile.bottomDrawerY - 30.0, (sy + invDropY) * 0.5));
                    emitStatus("Collect #" + (collectedToInventory + batchPts.size() + 1) + " -> Bag",
                            String.format(Locale.US, "Picking up %s item (%.0f,%.0f) -> inventory (%.0f,%.0f)",
                                    item.colorFamily, sx, sy, dropX, invDropY));
                    postStatusNotificationThrottled("Collecting Into Inventory",
                            "Picked up " + collectedToInventory + " items so far (" + cfg.pattern + " next)...", true);
                    holdAndGlideSync(Arrays.asList(
                            new double[] { sx, sy },
                            new double[] { (sx + dropX) * 0.5, midY },
                            new double[] { dropX, invDropY }
                    ), w, h, activeHoldMs);
                    batchPts.add(new double[] { sx, sy });
                    batchColors.add(item.colorFamily);
                    attempted++;
                    sleepSafe(interMoveSleepMs, true);
                }
                if (batchPts.isEmpty()) break;

                CapturedFrame chk = captureScreenDownsampled(2);
                if (chk != null) {
                    double[] est = FroggyCore.estimateCameraShiftDownsampled(
                            openFrame.dsArgb, chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, refLandX, refLandY, 300);
                    if (est[2] < 48.0 && Math.hypot(est[0] - camShiftX, est[1] - camShiftY) >= 12.0) {
                        camShiftX = est[0];
                        camShiftY = est[1];
                    }
                    List<FroggyCore.DetectedDrawerSlot> curSlots = FroggyCore.detectDrawerSlotsDownsampled(
                            chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, profile, 12);
                    int batchPicked = 0;
                    for (int b = 0; b < batchPts.size(); b++) {
                        double bx = batchPts.get(b)[0];
                        double by = batchPts.get(b)[1];
                        double pDiff = FroggyCore.meanLocalPatchDiffDownsampled(
                                preBatchFrame.dsArgb, chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, bx, by, 26.0);
                        boolean nowTurf = FroggyCore.isEmptyTurfPatchDownsampled(
                                chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, profile, turfRgb,
                                bx, by, Collections.emptyList(), 0.0, grabMinX, grabMaxX, grabMinY, grabMaxY);
                        if (pDiff >= 15.0 || nowTurf) {
                            collectedToInventory++;
                            batchPicked++;
                            consecutiveRejects = 0;
                        } else {
                            consecutiveRejects++;
                            if (curSlots.size() >= 11) {
                                rejectedColors.add(batchColors.get(b));
                            }
                        }
                    }
                    latestFrame = chk;
                    lastDrawerFrame = chk;
                    if (attempted <= 4 && batchPicked == 0 && activeHoldMs < 430L) {
                        activeHoldMs = 430L;
                        consecutiveRejects = 0;
                        emitStatus("Adapting pickup hold", "Extending hold dwell to 430ms for denser pickup reliability...");
                        continue;
                    }
                    if (consecutiveRejects >= 3 || (curSlots.size() >= 12 && consecutiveRejects >= 2)) {
                        emitStatus("Inventory filled! (" + collectedToInventory + ")",
                                "Inventory filled out (" + curSlots.size() + " occupied slots, "
                                        + collectedToInventory + " picked up) — re-deploying into " + cfg.pattern + "!");
                        break;
                    }
                }
            }

            // Re-scan cleared/thinned island + filled inventory right before solving the geometric pattern!
            CapturedFrame postSweepFrame = captureScreenDownsampled(2);
            if (postSweepFrame != null) {
                latestFrame = postSweepFrame;
                lastDrawerFrame = postSweepFrame;
                openFrame = postSweepFrame;
                camShiftX = 0.0;
                camShiftY = 0.0;
            }
            detectedIsland = FroggyCore.detectPlacedIslandBlobsDownsampled(
                    latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample, profile, 250);
            detectedDrawer = FroggyCore.detectDrawerSlotsDownsampled(
                    latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample, profile, 12);
            turfRgb = FroggyCore.estimateIslandTurfRgbDownsampled(
                    latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample, profile);
        }

        emitStatus("Found " + detectedIsland.size() + " island + " + detectedDrawer.size() + " slots",
                "Vision scan: " + detectedIsland.size() + " placed island item(s), "
                        + detectedDrawer.size() + " occupied inventory slot(s)"
                        + (collectedToInventory > 0 ? " (" + collectedToInventory + " collected into bag)." : "."));

        // Phase 3: Build unified gap-free geometric pattern for remaining ground items + collected/owned inventory items
        List<FroggyCore.PlacedItem> placedItems = new ArrayList<>();
        Map<String, double[]> liveGrabScreen = new HashMap<>();
        if (scanIsland) {
            for (int i = 0; i < detectedIsland.size(); i++) {
                FroggyCore.DetectedIslandItem blob = detectedIsland.get(i);
                String uid = "island_" + (i + 1);
                FroggyCore.ItemSpec spec = FroggyCore.syntheticVisionItem(i + 1, blob.colorFamily, blob.footprintRadius, true);
                placedItems.add(new FroggyCore.PlacedItem(uid, spec, true, blob.u, blob.v));
                liveGrabScreen.put(uid, new double[] { blob.grabX, blob.grabY });
            }
        }

        int desiredDrawerDeploy = 0;
        if (scanDrawer) {
            if (isSweepMode) {
                int estTotalBag = Math.max(collectedToInventory + initialDrawerCount, detectedDrawer.size());
                int cap = cfg.maxDrawerItems > 0 ? Math.min(cfg.maxDrawerItems, 250 - placedItems.size()) : (250 - placedItems.size());
                desiredDrawerDeploy = Math.max(0, Math.min(estTotalBag, cap));
            } else {
                desiredDrawerDeploy = Math.min(detectedDrawer.size(), cfg.maxDrawerItems > 0 ? cfg.maxDrawerItems : detectedDrawer.size());
            }
        }
        for (int i = 0; i < desiredDrawerDeploy; i++) {
            String colFam = detectedDrawer.isEmpty()
                    ? "gold"
                    : detectedDrawer.get(i % detectedDrawer.size()).colorFamily;
            FroggyCore.ItemSpec spec = FroggyCore.syntheticVisionItem(i + 1, colFam, 0.058, false);
            placedItems.add(new FroggyCore.PlacedItem("drawer_" + (i + 1), spec, false, 0.0, 0.0));
        }

        if (placedItems.isEmpty()) {
            throw new IllegalStateException(
                    "No placed island ornamentals or owned drawer items detected. "
                            + "Make sure Froggy's World is visible with your island loaded and try again.");
        }

        // Solve optimal geometric pattern + move choreography
        FroggyCore.OptimizationPlan plan = FroggyCore.optimizeLayout(
                placedItems, cfg.pattern, profile, cfg.symmetry, cfg.plane);

        String planSummary = String.format(
                Locale.US,
                "Solved %s: %d items (%d ground + %d inventory), %d drags, %d cycles broken, %d Stash detours.",
                cfg.pattern, plan.totalItems, detectedIsland.size(), desiredDrawerDeploy,
                plan.moves.size(), plan.cyclesBroken, plan.stashDetours
        );
        emitStatus("Deploying " + plan.moves.size() + " moves", planSummary);
        postStatusNotification("Deploying " + cfg.pattern + " Pattern", planSummary + " Swipe Home or tap STOP to cancel.", true);

        List<double[]> placedTargetsScreen = new ArrayList<>();

        // Execute geometric redeploy drags with stack-aware live drawer slot replenishment & 2D drift lock
        int executed = 0;
        int skippedEdge = 0;
        int drawerPlacedCount = 0;
        int drawerPageIdx = 0;
        List<FroggyCore.DetectedDrawerSlot> currentDrawerSlots = new ArrayList<>(detectedDrawer);

        for (int idx = 0; idx < plan.moves.size(); idx++) {
            FroggyCore.MoveStep mv = plan.moves.get(idx);
            checkContinue(true);

            String progressText = (idx + 1) + "/" + plan.moves.size() + " " + cfg.pattern;
            String logDetail = "Move " + (idx + 1) + "/" + plan.moves.size() + " [" + mv.action + "] " + mv.itemName;
            emitStatus(progressText, logDetail + (mv.stashDetour ? " (Stash detour)" : ""));
            postStatusNotificationThrottled("Froggy Autopilot (" + (idx + 1) + "/" + plan.moves.size() + ")", logDetail, true);

            double lastStartX = 0.0, lastStartY = 0.0, lastEndX = 0.0, lastEndY = 0.0;

            if ("PLACE_FROM_INVENTORY".equals(mv.action)) {
                // Stack-aware replenishment: when current detected slot list runs out, re-scan live open drawer
                // so stacked slots (x2..x99) keep deploying onto the remaining geometric coordinates!
                if (currentDrawerSlots.isEmpty()) {
                    CapturedFrame refDrawer = captureScreenDownsampled(2);
                    if (refDrawer != null) {
                        latestFrame = refDrawer;
                        lastDrawerFrame = refDrawer;
                        currentDrawerSlots = new ArrayList<>(FroggyCore.detectDrawerSlotsDownsampled(
                                refDrawer.dsArgb, refDrawer.dsW, refDrawer.dsH, refDrawer.downsample, profile, 12));
                    }
                    if (currentDrawerSlots.isEmpty()) continue;
                }
                FroggyCore.DetectedDrawerSlot card = currentDrawerSlots.remove(currentDrawerSlots.size() - 1);
                double startX = clampGrabX(card.screenX, w);
                double startY = clampGrabY(card.screenY, h);
                double[] targetPx = mv.waypointsScreen.get(mv.waypointsScreen.size() - 1);
                double[] snappedDest = FroggyCore.findNearestEmptyTurfSpotDownsampled(
                        latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample,
                        profile, turfRgb, targetPx[0] + camShiftX, targetPx[1] + camShiftY,
                        placedTargetsScreen, 38.0, safeLeftX, safeRightX, safeTopY, safeBottomY);
                double[] pullMid = new double[] {
                        clampSafeDragX(startX, w),
                        Math.max(safeTopY, Math.min(startY - 180.0, safeBottomY - 60.0))
                };
                List<double[]> pathPx = Arrays.asList(
                        new double[] { startX, startY },
                        pullMid,
                        new double[] { snappedDest[0], snappedDest[1] }
                );
                holdAndGlideSync(pathPx, w, h, activeHoldMs);
                lastStartX = startX;
                lastStartY = startY;
                lastEndX = snappedDest[0];
                lastEndY = snappedDest[1];
                placedTargetsScreen.add(new double[] { snappedDest[0], snappedDest[1] });
                executed++;
                drawerPlacedCount++;
            } else {
                double[] storedStart = liveGrabScreen.get(mv.uid);
                double[] rawStart = storedStart != null ? storedStart : mv.waypointsScreen.get(0);
                double trueStartX = rawStart[0] + camShiftX;
                double trueStartY = rawStart[1] + camShiftY;
                // Never clamp startX/startY onto empty turf (touching empty turf pans the camera instead of grabbing!)
                if (trueStartX < grabMinX || trueStartX > grabMaxX || trueStartY < grabMinY || trueStartY > grabMaxY) {
                    skippedEdge++;
                    continue;
                }

                double[] rawEnd = mv.waypointsScreen.get(mv.waypointsScreen.size() - 1);
                double endX = clampRange(rawEnd[0] + camShiftX, safeLeftX, safeRightX);
                double endY = clampRange(rawEnd[1] + camShiftY, safeTopY, safeBottomY);
                if ("STAGE".equals(mv.action)) {
                    double[] snapped = FroggyCore.findNearestEmptyTurfSpotDownsampled(
                            latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample,
                            profile, turfRgb, endX, endY,
                            placedTargetsScreen, 38.0, safeLeftX, safeRightX, safeTopY, safeBottomY);
                    endX = snapped[0];
                    endY = snapped[1];
                }

                List<double[]> pathPx = new ArrayList<>(mv.waypointsScreen.size());
                pathPx.add(new double[] { trueStartX, trueStartY });
                for (int k = 1; k < mv.waypointsScreen.size() - 1; k++) {
                    double[] pt = mv.waypointsScreen.get(k);
                    pathPx.add(new double[] {
                            clampRange(pt[0] + camShiftX, safeLeftX, safeRightX),
                            clampRange(pt[1] + camShiftY, safeTopY, safeBottomY)
                    });
                }
                pathPx.add(new double[] { endX, endY });
                holdAndGlideSync(pathPx, w, h, activeHoldMs);
                lastStartX = trueStartX;
                lastStartY = trueStartY;
                lastEndX = endX;
                lastEndY = endY;

                liveGrabScreen.put(mv.uid, new double[] { endX - camShiftX, endY - camShiftY });
                placedTargetsScreen.add(new double[] { endX, endY });
                executed++;
            }

            sleepSafe(interMoveSleepMs, true);

            // Early & frequent closed-loop 2D landmark camera-drift compensation (Moves #1, #2, #4, and every 6 moves)
            boolean runCheckpoint = (executed == 1 || executed == 2 || executed == 4 || (executed > 0 && executed % 6 == 0))
                    && idx < plan.moves.size() - 1;
            if (runCheckpoint) {
                CapturedFrame chk = captureScreenDownsampled(2);
                if (chk != null) {
                    double[] est = FroggyCore.estimateCameraShiftDownsampled(
                            openFrame.dsArgb, chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, refLandX, refLandY, 300);
                    boolean updatedShift = false;
                    if (est[2] < 48.0) {
                        double drift = Math.hypot(est[0] - camShiftX, est[1] - camShiftY);
                        if (drift >= 12.0) {
                            camShiftX = est[0];
                            camShiftY = est[1];
                            updatedShift = true;
                            emitStatus("Re-locked camera",
                                    String.format(Locale.US, "2D landmark lock compensated drift (dx=%.0f, dy=%.0f, mad=%.1f)",
                                            camShiftX, camShiftY, est[2]));
                        }
                    }
                    if (!updatedShift && refHouseScreen != null) {
                        double[] curHouseUv = FroggyCore.detectMushroomHouseDownsampled(
                                chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, profile);
                        if (curHouseUv != null) {
                            double[] curHouse = profile.islandToScreen(curHouseUv[0], curHouseUv[1]);
                            double dxCam = curHouse[0] - refHouseScreen[0];
                            double dyCam = curHouse[1] - refHouseScreen[1];
                            double drift = Math.hypot(dxCam - camShiftX, dyCam - camShiftY);
                            if (drift >= 14.0 && drift <= 300.0) {
                                camShiftX = dxCam;
                                camShiftY = dyCam;
                                emitStatus("Re-locked camera",
                                        String.format(Locale.US, "House lock compensated drift (dx=%.0f, dy=%.0f)",
                                                camShiftX, camShiftY));
                            }
                        }
                    }
                    if (executed == 1 && activeHoldMs < 430L) {
                        double sDiff = FroggyCore.meanLocalPatchDiffDownsampled(
                                latestFrame.dsArgb, chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, lastStartX, lastStartY, 34.0);
                        double eDiff = FroggyCore.meanLocalPatchDiffDownsampled(
                                latestFrame.dsArgb, chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, lastEndX, lastEndY, 34.0);
                        if (sDiff < 14.0 && eDiff < 14.0) {
                            activeHoldMs = 430L;
                            emitStatus("Adapting grab hold",
                                    String.format(Locale.US, "Move #1 local diff low (%.1f/%.1f) — extending hold dwell to 430ms",
                                            sDiff, eDiff));
                        }
                    }
                    latestFrame = chk;
                }
            }
        }

        // Phase 4: Stack-Drain + Continuation Waves (empties any leftover stacked items in the 12-slot inventory!)
        if (scanDrawer && drawerPlacedCount < cfg.maxDrawerItems) {
            List<double[]> occupiedUv = new ArrayList<>(plan.finalTargetsIsland);
            List<Double> occupiedRad = new ArrayList<>(plan.finalRadii);

            // 4A. Drain remaining stacked items visible on the single-page 12-slot inventory (up to 4 waves)
            for (int stackWave = 0; stackWave < 4 && drawerPlacedCount < cfg.maxDrawerItems; stackWave++) {
                checkContinue(true);
                CapturedFrame checkBag = captureScreenDownsampled(2);
                if (checkBag == null) break;
                latestFrame = checkBag;
                lastDrawerFrame = checkBag;
                List<FroggyCore.DetectedDrawerSlot> remCards = new ArrayList<>(FroggyCore.detectDrawerSlotsDownsampled(
                        checkBag.dsArgb, checkBag.dsW, checkBag.dsH, checkBag.downsample, profile, 12));
                if (remCards.isEmpty()) break;
                int remainingBudget = cfg.maxDrawerItems - drawerPlacedCount;
                if (remCards.size() > remainingBudget) {
                    remCards = new ArrayList<>(remCards.subList(0, remainingBudget));
                }
                List<double[]> waveSlots = FroggyCore.planContinuationWaveSlots(
                        occupiedUv, occupiedRad, remCards.size(), cfg.pattern, profile, cfg.symmetry, cfg.plane);
                int placedThisWave = 0;
                for (int k = 0; k < remCards.size() && k < waveSlots.size(); k++) {
                    checkContinue(true);
                    FroggyCore.DetectedDrawerSlot card = remCards.get(remCards.size() - 1 - k);
                    double[] target = waveSlots.get(k);
                    double startX = clampGrabX(card.screenX, w);
                    double startY = clampGrabY(card.screenY, h);
                    double[] snappedDest = FroggyCore.findNearestEmptyTurfSpotDownsampled(
                            latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample,
                            profile, turfRgb, target[0] + camShiftX, target[1] + camShiftY,
                            placedTargetsScreen, 38.0, safeLeftX, safeRightX, safeTopY, safeBottomY);
                    double[] pullMid = new double[] {
                            clampSafeDragX(startX, w),
                            Math.max(safeTopY, Math.min(startY - 180.0, safeBottomY - 60.0))
                    };
                    String prog = "Stack w" + (stackWave + 1) + " #" + (executed + 1);
                    emitStatus(prog, "Deploying remaining inventory stack item #" + (executed + 1));
                    holdAndGlideSync(Arrays.asList(
                            new double[] { startX, startY },
                            pullMid,
                            new double[] { snappedDest[0], snappedDest[1] }
                    ), w, h, activeHoldMs);
                    placedTargetsScreen.add(new double[] { snappedDest[0], snappedDest[1] });
                    double[] uvActual = profile.screenToIsland(snappedDest[0] - camShiftX, snappedDest[1] - camShiftY);
                    occupiedUv.add(new double[] { uvActual[0], uvActual[1] });
                    occupiedRad.add(target[4]);
                    executed++;
                    drawerPlacedCount++;
                    placedThisWave++;
                    sleepSafe(interMoveSleepMs, true);
                }
                if (placedThisWave == 0) break;
            }

            // 4B. Optional scrollable drawer continuation pages (for layouts with horizontal drawer scroll)
            if (!isSweepMode && drawerPlacedCount < cfg.maxDrawerItems && cfg.drawerPages > 1 && !detectedDrawer.isEmpty()) {
                double drawerY = clampSafeDragY(profile.bottomDrawerY + (h - profile.bottomDrawerY) * 0.42, h);
                String prevFingerprint = drawerCardsFingerprint(detectedDrawer);

                while (drawerPlacedCount < cfg.maxDrawerItems && drawerPageIdx + 1 < cfg.drawerPages) {
                    checkContinue(true);
                    emitStatus("Drawer page " + (drawerPageIdx + 2) + "...",
                            "Swiping inventory drawer to page " + (drawerPageIdx + 2) + " (" + executed + " moved so far)...");
                    swipeSync((float) (w * 0.82), (float) drawerY, (float) (w * 0.20), (float) drawerY, 410L, w, h);
                    drawerPageIdx++;
                    sleepSafe(540L, true);

                    CapturedFrame nextFrame = captureScreenDownsampled(2);
                    if (nextFrame == null) break;
                    double diff = FroggyCore.meanRegionDiffDownsampled(
                            lastDrawerFrame.dsArgb, nextFrame.dsArgb,
                            nextFrame.dsW, nextFrame.dsH, 0.10, 0.80, 0.90, 0.90);
                    lastDrawerFrame = nextFrame;
                    latestFrame = nextFrame;
                    if (diff <= 8.0) {
                        emitStatus("Drawer end reached", "Reached end of owned inventory drawer.");
                        break;
                    }

                    List<FroggyCore.DetectedDrawerSlot> waveCards = new ArrayList<>(
                            FroggyCore.detectDrawerSlotsDownsampled(
                                    nextFrame.dsArgb, nextFrame.dsW, nextFrame.dsH, nextFrame.downsample, profile, 12));
                    if (waveCards.isEmpty()) break;
                    String curFingerprint = drawerCardsFingerprint(waveCards);
                    if (curFingerprint.equals(prevFingerprint)) {
                        emitStatus("Drawer end reached", "No new inventory cards after scroll — done.");
                        break;
                    }
                    prevFingerprint = curFingerprint;

                    int remainingBudget = cfg.maxDrawerItems - drawerPlacedCount;
                    if (waveCards.size() > remainingBudget) {
                        waveCards = new ArrayList<>(waveCards.subList(0, remainingBudget));
                    }

                    List<double[]> waveSlots = FroggyCore.planContinuationWaveSlots(
                            occupiedUv, occupiedRad, waveCards.size(), cfg.pattern, profile, cfg.symmetry, cfg.plane);

                    for (int k = 0; k < waveCards.size() && k < waveSlots.size(); k++) {
                        checkContinue(true);
                        FroggyCore.DetectedDrawerSlot card = waveCards.get(waveCards.size() - 1 - k);
                        double[] target = waveSlots.get(k);
                        double startX = clampGrabX(card.screenX, w);
                        double startY = clampGrabY(card.screenY, h);
                        double[] snappedDest = FroggyCore.findNearestEmptyTurfSpotDownsampled(
                                latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample,
                                profile, turfRgb, target[0] + camShiftX, target[1] + camShiftY,
                                placedTargetsScreen, 38.0, safeLeftX, safeRightX, safeTopY, safeBottomY);
                        double[] pullMid = new double[] {
                                clampSafeDragX(startX, w),
                                Math.max(safeTopY, Math.min(startY - 180.0, safeBottomY - 60.0))
                        };

                        String prog = "Wave p" + (drawerPageIdx + 1) + " #" + (executed + 1);
                        emitStatus(prog, "Placing page " + (drawerPageIdx + 1) + " item #" + (executed + 1));
                        postStatusNotificationThrottled("Froggy Autopilot (" + prog + ")", "Placing owned drawer item #" + (executed + 1), true);
                        holdAndGlideSync(Arrays.asList(
                                new double[] { startX, startY },
                                pullMid,
                                new double[] { snappedDest[0], snappedDest[1] }
                        ), w, h, activeHoldMs);
                        placedTargetsScreen.add(new double[] { snappedDest[0], snappedDest[1] });
                        double[] uvActual = profile.screenToIsland(snappedDest[0] - camShiftX, snappedDest[1] - camShiftY);
                        occupiedUv.add(new double[] { uvActual[0], uvActual[1] });
                        occupiedRad.add(target[4]);
                        executed++;
                        drawerPlacedCount++;
                        sleepSafe(interMoveSleepMs, true);
                    }
                }
            }
        }

        String harvSummary = (harvestedSparkles + harvestedTokens) > 0
                ? ("Harvested " + harvestedSparkles + " sparkles + " + harvestedTokens + " currency tokens; ")
                : "";
        String sweepSummary = collectedToInventory > 0
                ? ("collected " + collectedToInventory + " to inventory & ")
                : "";
        String doneMsg = "Completed! " + harvSummary + sweepSummary + "deployed " + executed + " moves ("
                + detectedIsland.size() + " ground + " + drawerPlacedCount + " from inventory"
                + (skippedEdge > 0 ? ", " + skippedEdge + " edge skipped" : "")
                + ") into " + cfg.pattern + ".";
        emitStatus("Done! (" + executed + " moved)", doneMsg);
        postStatusNotification("Froggy's World Organized!", doneMsg, false);
    }

    private int[] harvestCurrencyAndSparkles(
            CapturedFrame initialFrame, FroggyCore.IslandProfile baseProfile, int w, int h, int maxRounds) {
        int totalSparkles = 0;
        int totalTokens = 0;
        CapturedFrame fA = initialFrame;

        for (int round = 0; round < maxRounds; round++) {
            checkContinue(true);
            emitStatus("Scanning currency & sparkles...",
                    "Harvest round " + (round + 1) + "/" + maxRounds + ": watching for twinkling ground sparkles & Sun/Moon/Water/Snow tokens...");
            if (fA == null) {
                fA = captureScreenDownsampled(2);
                if (fA == null) break;
            }
            sleepSafe(1220L, true);
            CapturedFrame fB = captureScreenDownsampled(2);
            if (fB == null) break;

            FroggyCore.IslandProfile cal = FroggyCore.autoCalibrateIslandBoundsDownsampled(
                    fB.dsArgb, fB.dsW, fB.dsH, fB.downsample, baseProfile.copy());
            double[] hUv = FroggyCore.detectMushroomHouseDownsampled(
                    fB.dsArgb, fB.dsW, fB.dsH, fB.downsample, cal);
            if (hUv != null) {
                cal.house = new FroggyCore.CircleObstacle(hUv[0], hUv[1], cal.house.r, cal.house.buffer);
            }

            List<FroggyCore.DetectedHarvestTarget> targets = FroggyCore.detectCurrencyAndSparklesDownsampled(
                    fA.dsArgb, fB.dsArgb, fB.dsW, fB.dsH, fB.downsample, cal, 18);
            if (targets.isEmpty()) {
                emitStatus("No sparkles/tokens found",
                        "Harvest round " + (round + 1) + ": no active sparkles or currency icons detected.");
                break;
            }

            List<FroggyCore.DetectedHarvestTarget> sparkleHits = new ArrayList<>();
            for (FroggyCore.DetectedHarvestTarget tgt : targets) {
                checkContinue(true);
                if ("sparkle".equals(tgt.kind)) {
                    totalSparkles++;
                    sparkleHits.add(tgt);
                    emitStatus("Tapping magic sparkle ✨",
                            String.format(Locale.US, "Tapping magic ground sparkle at (%.0f, %.0f)...", tgt.screenX, tgt.screenY));
                } else {
                    totalTokens++;
                    emitStatus("Picking up " + tgt.kind + " token",
                            String.format(Locale.US, "Picking up %s currency icon at (%.0f, %.0f)...",
                                    tgt.kind, tgt.screenX, tgt.screenY));
                }
                tapSync((float) tgt.screenX, (float) tgt.screenY, w, h);
                sleepSafe(175L, true);
            }

            // Wait for tapped magic sparkling ground spots to spawn their currency icons, then detect & pick them up!
            sleepSafe(1180L, true);
            CapturedFrame fPost = captureScreenDownsampled(2);
            if (fPost != null) {
                List<FroggyCore.DetectedHarvestTarget> spawned = FroggyCore.detectSpawnedCurrencyDownsampled(
                        fB.dsArgb, fPost.dsArgb, fPost.dsW, fPost.dsH, fPost.downsample, cal, 18);
                for (FroggyCore.DetectedHarvestTarget sp : spawned) {
                    checkContinue(true);
                    totalTokens++;
                    emitStatus("Collecting spawned " + sp.kind,
                            String.format(Locale.US, "Tapping spawned %s currency icon at (%.0f, %.0f)...",
                                    sp.kind, sp.screenX, sp.screenY));
                    tapSync((float) sp.screenX, (float) sp.screenY, w, h);
                    sleepSafe(175L, true);
                }
                // Also re-tap any sparkle spot where a token popped out right in place if not covered by spawned list
                for (FroggyCore.DetectedHarvestTarget sh : sparkleHits) {
                    boolean covered = false;
                    for (FroggyCore.DetectedHarvestTarget sp : spawned) {
                        if (Math.hypot(sp.screenX - sh.screenX, sp.screenY - sh.screenY) < 42.0) {
                            covered = true;
                            break;
                        }
                    }
                    if (!covered) {
                        double localDiff = FroggyCore.meanLocalPatchDiffDownsampled(
                                fB.dsArgb, fPost.dsArgb, fPost.dsW, fPost.dsH, fPost.downsample,
                                sh.screenX, sh.screenY, 24.0);
                        if (localDiff >= 24.0) {
                            checkContinue(true);
                            totalTokens++;
                            tapSync((float) sh.screenX, (float) sh.screenY, w, h);
                            sleepSafe(175L, true);
                        }
                    }
                }
                fA = fPost;
            } else {
                fA = null;
            }
        }
        return new int[] { totalSparkles, totalTokens };
    }

    private static double clampRange(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private List<double[]> buildEditButtonCandidates(CapturedFrame frame1, FroggyCore.IslandProfile profile, int w, int h) {
        List<double[]> raw = new ArrayList<>();
        double[] nodeHit = findPlacementGridButtonInTree(w, h);
        if (nodeHit != null) raw.add(nodeHit);
        // Prioritize proven v2.1.0 Pixel 11 Pro bottom-left box coordinates before heuristic visual clusters
        raw.add(new double[] { w * 0.110, h * 0.915 });
        raw.add(new double[] { w * 0.110, h * 0.875 });
        double[] visualHit = FroggyCore.findBottomLeftEditButtonDownsampled(
                frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile);
        if (visualHit != null) raw.add(visualHit);
        raw.add(new double[] { w * 0.092, h * 0.895 });
        raw.add(new double[] { w * 0.132, h * 0.915 });
        raw.add(new double[] { w * 0.110, h * 0.848 });

        List<double[]> dedup = new ArrayList<>();
        for (double[] cand : raw) {
            boolean dup = false;
            for (double[] ex : dedup) {
                if (Math.hypot(cand[0] - ex[0], cand[1] - ex[1]) < 28.0) {
                    dup = true;
                    break;
                }
            }
            if (!dup) dedup.add(cand);
        }
        return dedup;
    }

    private static String drawerCardsFingerprint(List<FroggyCore.DetectedDrawerSlot> cards) {
        if (cards == null || cards.isEmpty()) return "empty";
        StringBuilder sb = new StringBuilder();
        sb.append(cards.size()).append(':');
        for (FroggyCore.DetectedDrawerSlot c : cards) {
            sb.append((int) Math.round(c.screenX / 45.0)).append('/').append(c.colorFamily).append(',');
        }
        return sb.toString();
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

    private double[] findPlacementGridButtonInTree(int w, int h) {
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
        return null;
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

    /** Strictly keeps starting item-grab X coords outside Android's hardware Back-gesture edge without shifting items. */
    private static float clampGrabX(double v, int w) {
        double edge = Math.max(54.0, w * 0.042);
        return (float) Math.max(edge, Math.min(w - edge, v));
    }

    /** Keeps starting grab Y coords clear of top status bar and Pixel Home swipe bar. */
    private static float clampGrabY(double v, int h) {
        double top = Math.max(118.0, h * 0.06);
        double bot = Math.min(h - 190.0, h * 0.898);
        return (float) Math.max(top, Math.min(bot, v));
    }

    /** Strictly keeps drop/swipe X coords well clear of Android's left/right system Back-gesture insets. */
    private static float clampSafeDragX(double v, int w) {
        double edge = Math.max(96.0, w * 0.072);
        return (float) Math.max(edge, Math.min(w - edge, v));
    }

    /** Keeps drop/swipe Y coords clear of top status/close bar and bottom Pixel Home-swipe / Quickstep zone. */
    private static float clampSafeDragY(double v, int h) {
        double top = Math.max(120.0, h * 0.08);
        double bot = Math.min(h - 220.0, h * 0.895);
        return (float) Math.max(top, Math.min(bot, v));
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
        p.moveTo(clampSafeDragX(x1, w), clampSafeDragY(y1, h));
        p.lineTo(clampSafeDragX(x2, w), clampSafeDragY(y2, h));
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0L, Math.max(80L, durationMs), false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stroke).build(), durationMs + 3000L);
    }

    /**
     * Proven 3-stage WebGL drag with exact unclamped item touch-down and guaranteed non-zero inward micro-steps:
     * 1. Adaptive holdMs (310..430ms) micro-dwell grab inside touchSlop.
     * 2. Direct smooth multi-waypoint glide at gentle human speed (580..1150ms).
     * 3. 120ms tile-snap settle & lift.
     */
    private void holdAndGlideSync(List<double[]> waypointsPx, int w, int h, long holdMs) {
        if (waypointsPx == null || waypointsPx.size() < 2) return;

        float x0 = clampGrabX(waypointsPx.get(0)[0], w);
        float y0 = clampGrabY(waypointsPx.get(0)[1], h);
        float xn = clampSafeDragX(waypointsPx.get(waypointsPx.size() - 1)[0], w);
        float yn = clampSafeDragY(waypointsPx.get(waypointsPx.size() - 1)[1], h);

        float grabEdgeX = (float) Math.max(54.0, w * 0.042);
        float grabTopY = (float) Math.max(118.0, h * 0.06);
        float grabBotY = (float) Math.min(h - 190.0, h * 0.898);

        float dropEdgeX = (float) Math.max(96.0, w * 0.072);
        float dropTopY = (float) Math.max(120.0, h * 0.08);
        float dropBotY = (float) Math.min(h - 220.0, h * 0.895);

        // Always step 1.8px strictly inward away from any clamp wall so Stage 1 & 3 are never 0-length
        float step0X = (x0 + 2.0f <= w - grabEdgeX && (xn >= x0 || x0 - 2.0f < grabEdgeX)) ? 1.8f : -1.8f;
        float step0Y = (y0 + 2.0f <= grabBotY && (yn >= y0 || y0 - 2.0f < grabTopY)) ? 1.8f : -1.8f;
        float x0m = x0 + step0X;
        float y0m = y0 + step0Y;

        float stepNX = (xn - 2.0f >= dropEdgeX && (xn >= x0 || xn + 2.0f > w - dropEdgeX)) ? -1.8f : 1.8f;
        float stepNY = (yn - 2.0f >= dropTopY && (yn >= y0 || yn + 2.0f > dropBotY)) ? -1.8f : 1.8f;
        float xnm = xn + stepNX;
        float ynm = yn + stepNY;

        long safeHoldMs = Math.max(260L, Math.min(520L, holdMs));

        // Stage 1: Non-zero micro-dwell grab (well inside 24px touchSlop)
        Path holdPath = new Path();
        holdPath.moveTo(x0, y0);
        holdPath.lineTo(x0m, y0m);
        GestureDescription.StrokeDescription stage1 = new GestureDescription.StrokeDescription(holdPath, 0L, safeHoldMs, true);
        if (!dispatchGestureSync(new GestureDescription.Builder().addStroke(stage1).build(), 3000L)) {
            checkContinue(true);
            sleepSafe(200L, true);
            singleStrokeFallbackDrag(waypointsPx, w, h);
            return;
        }

        // Stage 2: Direct smooth multi-waypoint glide starting identically at (x0m, y0m) -> (xnm, ynm)
        Path glidePath = new Path();
        glidePath.moveTo(x0m, y0m);
        double totalPx = 0.0;
        float prevX = x0m, prevY = y0m;
        for (int i = 1; i < waypointsPx.size() - 1; i++) {
            float wx = clampSafeDragX(waypointsPx.get(i)[0], w);
            float wy = clampSafeDragY(waypointsPx.get(i)[1], h);
            totalPx += Math.hypot(wx - prevX, wy - prevY);
            glidePath.lineTo(wx, wy);
            prevX = wx;
            prevY = wy;
        }
        totalPx += Math.hypot(xnm - prevX, ynm - prevY);
        glidePath.lineTo(xnm, ynm);

        long glideDurMs = Math.max(580L, Math.min(1150L, (long) (totalPx * 0.68)));
        GestureDescription.StrokeDescription stage2 = stage1.continueStroke(glidePath, 0L, glideDurMs, true);
        if (!dispatchGestureSync(new GestureDescription.Builder().addStroke(stage2).build(), glideDurMs + 3000L)) {
            checkContinue(true);
            sleepSafe(200L, true);
            singleStrokeFallbackDrag(waypointsPx, w, h);
            return;
        }

        // Stage 3: 120ms grid-tile snap settle & lift
        Path settlePath = new Path();
        settlePath.moveTo(xnm, ynm);
        settlePath.lineTo(xn, yn);
        GestureDescription.StrokeDescription stage3 = stage2.continueStroke(settlePath, 0L, 120L, false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stage3).build(), 3000L);
    }

    private void singleStrokeFallbackDrag(List<double[]> waypointsPx, int w, int h) {
        if (waypointsPx == null || waypointsPx.size() < 2) return;
        float x0 = clampGrabX(waypointsPx.get(0)[0], w);
        float y0 = clampGrabY(waypointsPx.get(0)[1], h);
        Path p = new Path();
        p.moveTo(x0, y0);
        // 12 micro-dwell oscillations within +/-1.5px at start to hold-grab inside a single StrokeDescription
        for (int k = 0; k < 12; k++) {
            float ox = (k % 2 == 0) ? 1.5f : -1.5f;
            float oy = (k % 2 == 0) ? 1.5f : -1.5f;
            p.lineTo(clampGrabX(x0 + ox, w), clampGrabY(y0 + oy, h));
        }
        for (int i = 1; i < waypointsPx.size(); i++) {
            p.lineTo(clampSafeDragX(waypointsPx.get(i)[0], w), clampSafeDragY(waypointsPx.get(i)[1], h));
        }
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0L, 1150L, false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stroke).build(), 4000L);
    }
}
