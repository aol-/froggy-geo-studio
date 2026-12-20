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
 * Native Android AccessibilityService autopilot for Google's Froggy's World (v2.3.1).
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
    private static volatile RunConfig defaultRunConfig = new RunConfig("concentric", "auto", 6, "island", 25, 150, false);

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
        emitStatus("Autopilot Ready", "Accessibility service connected (v2.3.1).");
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
        if (!inFroggy && (fg == null || fg.isEmpty() || getPackageName().equals(fg))) {
            inFroggy = isAllowedFroggyPackage(getActiveApplicationPackage());
        }
        boolean holdVisible = SystemClock.elapsedRealtime() < hudHoldVisibleUntilMs;
        boolean shouldShow = isRun || (showFloatingHudPref && !hudDismissedByUser && (inFroggy || holdVisible));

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
                emitStatus("Safety Stop", sse.getMessage());
                postStatusNotification("Froggy Autopilot Stopped", sse.getMessage(), false);
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                emitStatus("Error: " + msg, "Autopilot error: " + msg);
                postStatusNotification("Froggy Autopilot Error", msg, false);
            } finally {
                running.set(false);
                hudHoldVisibleUntilMs = SystemClock.elapsedRealtime() + 60_000L;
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

        // Step 2: Capture initial frame BEFORE touching grid button to verify whether Editor Mode is open
        emitStatus("Scanning island...", "Capturing high-res frame (ds=2) to check Editor Mode...");
        CapturedFrame frame1 = captureScreenDownsampled(2);
        if (frame1 == null) {
            throw new IllegalStateException("Could not capture screen. Ensure phone is unlocked.");
        }

        boolean scanIsland = "auto".equals(cfg.mode) || "island".equals(cfg.mode);
        boolean scanDrawer = "auto".equals(cfg.mode) || "drawer".equals(cfg.mode);

        boolean editorAlreadyOpen = isEditorModeOpen(frame1, profile);

        List<FroggyCore.DetectedIslandItem> detectedIsland;
        List<FroggyCore.DetectedDrawerSlot> detectedDrawer;
        CapturedFrame lastDrawerFrame;
        double[] workingEditBtn = null;

        if (!editorAlreadyOpen) {
            // Verified Editor-Mode Open Loop: never start dragging on a locked island (which only pans camera)!
            List<double[]> editCandidates = buildEditButtonCandidates(frame1, profile, w, h);
            CapturedFrame frame2 = null;
            boolean opened = false;
            int tries = Math.min(3, editCandidates.size());
            for (int cIdx = 0; cIdx < tries; cIdx++) {
                double[] cand = editCandidates.get(cIdx);
                emitStatus("Opening yellow grid...",
                        String.format(Locale.US, "Tapping bottom-left box icon attempt %d/%d at (%.0f, %.0f)...",
                                cIdx + 1, tries, cand[0], cand[1]));
                tapSync((float) cand[0], (float) cand[1], w, h);
                sleepSafe(1350L, true);

                CapturedFrame probe = captureScreenDownsampled(2);
                if (probe == null) continue;
                frame2 = probe;
                if (isEditorModeOpen(frame2, profile)) {
                    opened = true;
                    workingEditBtn = cand;
                    break;
                }
            }
            if (!opened || frame2 == null) {
                throw new SafetyStopException(
                        "Yellow grid did not open automatically — tap the bottom-left box icon in Froggy's World, then tap ▶ Run.");
            }

            // Auto-calibrate stationary visible island bounds from frame2's yellow placement grid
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
                        String.format(Locale.US, "Calibrated stationary playfield (sx=%.0f, sy=%.0f) & House (%.2f, %.2f)",
                                profile.sx, profile.sy, profile.house.u, profile.house.v));
            }

            // Detect placed island ornamentals on clean grid-free frame1 (with isometric tile-base grab points!)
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
            // Editor Mode (yellow grid / drawer) is ALREADY open — do NOT tap box icon (which would close it)!
            emitStatus("Editor grid open", "Yellow grid / drawer confirmed open — calibrating playfield & scanning...");
            FroggyCore.VisionScanResult openScan = FroggyCore.scanDownsampledArgb(
                    frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile, scanIsland, scanDrawer);
            profile = openScan.calibratedProfile;
            detectedIsland = openScan.islandItems;
            detectedDrawer = openScan.drawerSlots;
            lastDrawerFrame = frame1;
            if (openScan.houseCalibrated) {
                emitStatus("Calibrated House",
                        String.format(Locale.US, "Calibrated stationary playfield (sx=%.0f, sy=%.0f) & House (%.2f, %.2f)",
                                profile.sx, profile.sy, profile.house.u, profile.house.v));
            }
        }

        // Hard screen-edge safety insets (100% clear of Android Back-gesture edges, top Close bar, & seed-reverting drawer)
        double safeLeftX = Math.max(118.0, w * 0.088);
        double safeRightX = Math.min(w - 118.0, w * 0.912);
        double safeTopY = Math.max(profile.topHeaderY + 52.0, h * 0.142);
        double safeBottomY = profile.bottomDrawerY - 54.0;

        emitStatus("Found " + detectedIsland.size() + " island + " + detectedDrawer.size() + " drawer",
                "Vision scan: " + detectedIsland.size() + " placed island item(s), "
                        + detectedDrawer.size() + " owned drawer card(s) visible on page 1.");

        // Phase 1: Build exact gap-free pattern for confirmed placed island items + Page-1 drawer cards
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

        // Step 4: Solve optimal geometric pattern + seed-safe move plan
        FroggyCore.OptimizationPlan plan = FroggyCore.optimizeLayout(
                placedItems, cfg.pattern, profile, cfg.symmetry, cfg.plane);

        String planSummary = String.format(
                Locale.US,
                "Solved %s: %d items, %d drags, %d cycles broken, %d Stash detours, 0 seeds reverted.",
                cfg.pattern, plan.totalItems, plan.moves.size(), plan.cyclesBroken, plan.stashDetours
        );
        emitStatus("Moving " + plan.moves.size() + " items", planSummary);
        postStatusNotification("Organizing Froggy's World", planSummary + " Swipe Home or tap STOP to cancel.", true);

        // Reference state for closed-loop camera-drift healing, empty-turf snapping, & anti-flail protection
        CapturedFrame latestFrame = lastDrawerFrame;
        CapturedFrame prevCheckpointFrame = lastDrawerFrame;
        int[] turfRgb = FroggyCore.estimateIslandTurfRgbDownsampled(
                latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample, profile);
        double[] refHouseUv = FroggyCore.detectMushroomHouseDownsampled(
                latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample, profile);
        double[] refHouseScreen = refHouseUv != null ? profile.islandToScreen(refHouseUv[0], refHouseUv[1]) : null;
        double camShiftX = 0.0;
        double camShiftY = 0.0;
        int wildCameraJumps = 0;
        int confirmedMovedCount = 0;
        int stalledIslandMoves = 0;
        List<double[]> placedTargetsScreen = new ArrayList<>();
        List<double[]> recentMoveChecks = new ArrayList<>();

        // Step 5: Execute stationary-camera Phase 1 drags with periodic closed-loop checkpoints
        int executed = 0;
        int drawerPlacedCount = 0;
        int drawerPageIdx = 0;
        long interMoveSleepMs = 260L;
        List<FroggyCore.DetectedDrawerSlot> currentDrawerSlots = new ArrayList<>(detectedDrawer.subList(0, page1DrawerTake));

        for (int idx = 0; idx < plan.moves.size(); idx++) {
            FroggyCore.MoveStep mv = plan.moves.get(idx);
            checkContinue(true);

            String progressText = (idx + 1) + "/" + plan.moves.size() + " " + cfg.pattern;
            String logDetail = "Move " + (idx + 1) + "/" + plan.moves.size() + " [" + mv.action + "] " + mv.itemName;
            emitStatus(progressText, logDetail + (mv.stashDetour ? " (Stash detour)" : ""));
            postStatusNotificationThrottled("Froggy Autopilot (" + (idx + 1) + "/" + plan.moves.size() + ")", logDetail, true);

            if ("PLACE_FROM_INVENTORY".equals(mv.action)) {
                if (currentDrawerSlots.isEmpty()) continue;
                FroggyCore.DetectedDrawerSlot card = currentDrawerSlots.remove(currentDrawerSlots.size() - 1);
                double startX = clampSafeDragX(card.screenX, w);
                double startY = clampSafeDragY(card.screenY, h);
                double[] targetPx = mv.waypointsScreen.get(mv.waypointsScreen.size() - 1);
                double[] snappedDest = FroggyCore.findNearestEmptyTurfSpotDownsampled(
                        latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample,
                        profile, turfRgb, targetPx[0] + camShiftX, targetPx[1] + camShiftY,
                        placedTargetsScreen, 38.0, safeLeftX, safeRightX, safeTopY, safeBottomY);
                double[] pullMid = new double[] {
                        startX,
                        Math.max(safeTopY, Math.min(startY - 180.0, safeBottomY - 60.0))
                };
                List<double[]> pathPx = Arrays.asList(
                        new double[] { startX, startY },
                        pullMid,
                        new double[] { snappedDest[0], snappedDest[1] }
                );
                holdAndGlideSync(pathPx, w, h);
                placedTargetsScreen.add(new double[] { snappedDest[0], snappedDest[1] });
                executed++;
                drawerPlacedCount++;
            } else {
                double[] storedStart = liveGrabScreen.get(mv.uid);
                double[] rawStart = storedStart != null ? storedStart : mv.waypointsScreen.get(0);
                double startX = clampRange(rawStart[0] + camShiftX, safeLeftX, safeRightX);
                double startY = clampRange(rawStart[1] + camShiftY, safeTopY, safeBottomY);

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
                pathPx.add(new double[] { startX, startY });
                for (int k = 1; k < mv.waypointsScreen.size() - 1; k++) {
                    double[] pt = mv.waypointsScreen.get(k);
                    pathPx.add(new double[] {
                            clampRange(pt[0] + camShiftX, safeLeftX, safeRightX),
                            clampRange(pt[1] + camShiftY, safeTopY, safeBottomY)
                    });
                }
                pathPx.add(new double[] { endX, endY });
                holdAndGlideSync(pathPx, w, h);

                liveGrabScreen.put(mv.uid, new double[] { endX - camShiftX, endY - camShiftY });
                placedTargetsScreen.add(new double[] { endX, endY });
                recentMoveChecks.add(new double[] { startX, startY, endX, endY });
                executed++;
            }

            sleepSafe(interMoveSleepMs, true);

            // Closed-loop vision checkpoint (after move #2, #6, and every 8 moves)
            boolean isCheckpoint = (executed == 2 || executed == 6 || (executed > 6 && executed % 8 == 0))
                    && idx < plan.moves.size() - 1;
            if (isCheckpoint) {
                CapturedFrame chk = captureScreenDownsampled(2);
                if (chk != null) {
                    if (!isEditorModeOpen(chk, profile)) {
                        boolean reopened = false;
                        if (workingEditBtn != null) {
                            emitStatus("Re-opening grid...", "Editor grid closed unexpectedly — tapping box icon once...");
                            tapSync((float) workingEditBtn[0], (float) workingEditBtn[1], w, h);
                            sleepSafe(1250L, true);
                            CapturedFrame reChk = captureScreenDownsampled(2);
                            if (reChk != null && isEditorModeOpen(reChk, profile)) {
                                chk = reChk;
                                reopened = true;
                            }
                        }
                        if (!reopened) {
                            throw new SafetyStopException(
                                    "Editor grid closed — tap the bottom-left box icon in Froggy's World, then tap ▶ Run.");
                        }
                    }

                    double drift = 0.0;
                    if (refHouseScreen != null) {
                        double[] curHouseUv = FroggyCore.detectMushroomHouseDownsampled(
                                chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, profile);
                        if (curHouseUv != null) {
                            double[] curHouse = profile.islandToScreen(curHouseUv[0], curHouseUv[1]);
                            double dxCam = curHouse[0] - refHouseScreen[0];
                            double dyCam = curHouse[1] - refHouseScreen[1];
                            drift = Math.hypot(dxCam - camShiftX, dyCam - camShiftY);
                            if (drift > 260.0) {
                                wildCameraJumps++;
                                if (wildCameraJumps >= 2) {
                                    throw new SafetyStopException(
                                            "Camera panned off island — re-center your island with yellow grid open, then tap ▶ Run.");
                                }
                            } else if (drift >= 18.0) {
                                camShiftX = dxCam;
                                camShiftY = dyCam;
                                emitStatus("Re-locked camera",
                                        String.format(Locale.US, "Auto-compensated camera drift (dx=%.0f, dy=%.0f)", camShiftX, camShiftY));
                            }
                        }
                    }

                    // Anti-flail guard: verify local pixels actually changed on recent island drags
                    if (drift < 24.0 && prevCheckpointFrame != null && !recentMoveChecks.isEmpty()) {
                        for (double[] mc : recentMoveChecks) {
                            double dStart = FroggyCore.meanLocalPatchDiffDownsampled(
                                    prevCheckpointFrame.dsArgb, chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, mc[0], mc[1], 22.0);
                            double dDest = FroggyCore.meanLocalPatchDiffDownsampled(
                                    prevCheckpointFrame.dsArgb, chk.dsArgb, chk.dsW, chk.dsH, chk.downsample, mc[2], mc[3], 22.0);
                            if (Math.max(dStart, dDest) >= 10.0) {
                                confirmedMovedCount++;
                                stalledIslandMoves = 0;
                            } else {
                                stalledIslandMoves++;
                            }
                        }
                        if (confirmedMovedCount == 0 && stalledIslandMoves >= 5) {
                            throw new SafetyStopException(
                                    "Items didn't grab — ensure yellow grid is open & zoomed out slightly, then tap ▶ Run.");
                        }
                    }

                    latestFrame = chk;
                    prevCheckpointFrame = chk;
                    recentMoveChecks.clear();
                }
            }
        }

        // Phase 2: Smart Multi-Page Drawer Continuation Waves (strictly interior card-strip diff + fingerprint stop)
        if (scanDrawer && drawerPlacedCount < cfg.maxDrawerItems && cfg.drawerPages > 1 && !detectedDrawer.isEmpty()) {
            List<double[]> occupiedUv = new ArrayList<>(plan.finalTargetsIsland);
            List<Double> occupiedRad = new ArrayList<>(plan.finalRadii);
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
                if (!isEditorModeOpen(nextFrame, profile)) {
                    emitStatus("Drawer closed", "Inventory drawer closed — finishing run.");
                    break;
                }
                // Measure diff strictly inside the pure drawer card interior (below animated island/water)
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
                                nextFrame.dsArgb, nextFrame.dsW, nextFrame.dsH, nextFrame.downsample, profile, 5));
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
                    // Pull right-to-left so cards on left don't shift
                    FroggyCore.DetectedDrawerSlot card = waveCards.get(waveCards.size() - 1 - k);
                    double[] target = waveSlots.get(k);
                    double startX = clampSafeDragX(card.screenX, w);
                    double startY = clampSafeDragY(card.screenY, h);
                    double[] snappedDest = FroggyCore.findNearestEmptyTurfSpotDownsampled(
                            latestFrame.dsArgb, latestFrame.dsW, latestFrame.dsH, latestFrame.downsample,
                            profile, turfRgb, target[0] + camShiftX, target[1] + camShiftY,
                            placedTargetsScreen, 38.0, safeLeftX, safeRightX, safeTopY, safeBottomY);
                    double[] pullMid = new double[] {
                            startX,
                            Math.max(safeTopY, Math.min(startY - 180.0, safeBottomY - 60.0))
                    };

                    String prog = "Wave p" + (drawerPageIdx + 1) + " #" + (executed + 1);
                    emitStatus(prog, "Placing page " + (drawerPageIdx + 1) + " item #" + (executed + 1));
                    postStatusNotificationThrottled("Froggy Autopilot (" + prog + ")", "Placing owned drawer item #" + (executed + 1), true);
                    holdAndGlideSync(Arrays.asList(
                            new double[] { startX, startY },
                            pullMid,
                            new double[] { snappedDest[0], snappedDest[1] }
                    ), w, h);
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

        String doneMsg = "Completed! Arranged " + executed + " moves (" + detectedIsland.size()
                + " island + " + drawerPlacedCount + " drawer) into " + cfg.pattern + " (0 seeds reverted).";
        emitStatus("Done! (" + executed + " moved)", doneMsg);
        postStatusNotification("Froggy's World Organized!", doneMsg, false);
    }

    private static double clampRange(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static boolean isEditorModeOpen(CapturedFrame f, FroggyCore.IslandProfile profile) {
        if (f == null) return false;
        return FroggyCore.isInventoryDrawerOpenDownsampled(f.dsArgb, f.dsW, f.dsH, f.downsample, profile)
                || FroggyCore.hasYellowPlacementGridDownsampled(f.dsArgb, f.dsW, f.dsH, f.downsample, profile);
    }

    private List<double[]> buildEditButtonCandidates(CapturedFrame frame1, FroggyCore.IslandProfile profile, int w, int h) {
        List<double[]> raw = new ArrayList<>();
        double[] nodeHit = findPlacementGridButtonInTree(w, h);
        if (nodeHit != null) raw.add(nodeHit);
        double[] visualHit = FroggyCore.findBottomLeftEditButtonDownsampled(
                frame1.dsArgb, frame1.dsW, frame1.dsH, frame1.downsample, profile);
        if (visualHit != null) raw.add(visualHit);
        raw.add(new double[] { w * 0.108, h * 0.908 });
        raw.add(new double[] { w * 0.108, h * 0.862 });
        raw.add(new double[] { w * 0.108, h * 0.885 });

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

    /** Strictly keeps all drag/swipe X coords outside Android's left/right system Back-gesture insets. */
    private static float clampSafeDragX(double v, int w) {
        double edge = Math.max(116.0, w * 0.088);
        return (float) Math.max(edge, Math.min(w - edge, v));
    }

    /** Keeps drag/swipe Y coords clear of top status/close bar and bottom Pixel Home-swipe / Quickstep zone. */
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
     * Human-cadence 3-stage WebGL drag:
     * 1. Firm 320ms grab hold inside touchSlop so Froggy's World selects the item instead of panning.
     * 2. Gentle 22px lift-off + controlled-speed multi-waypoint glide (never a camera fling).
     * 3. 150ms tile-snap settle before lifting finger so the ornamental locks cleanly onto the yellow grid.
     */
    private void holdAndGlideSync(List<double[]> waypointsPx, int w, int h) {
        if (waypointsPx == null || waypointsPx.size() < 2) return;

        float x0 = clampSafeDragX(waypointsPx.get(0)[0], w);
        float y0 = clampSafeDragY(waypointsPx.get(0)[1], h);
        float xn = clampSafeDragX(waypointsPx.get(waypointsPx.size() - 1)[0], w);
        float yn = clampSafeDragY(waypointsPx.get(waypointsPx.size() - 1)[1], h);

        float dirX = (xn >= x0) ? 1.2f : -1.2f;
        float dirY = (yn >= y0) ? 1.2f : -1.2f;
        float x0m = clampSafeDragX(x0 + dirX, w);
        float y0m = clampSafeDragY(y0 + dirY, h);
        float xnm = clampSafeDragX(xn - dirX, w);
        float ynm = clampSafeDragY(yn - dirY, h);

        // Stage 1: Firm 320ms non-zero micro-dwell grab (well inside 24px touchSlop)
        Path holdPath = new Path();
        holdPath.moveTo(x0, y0);
        holdPath.lineTo(x0m, y0m);
        GestureDescription.StrokeDescription stage1 = new GestureDescription.StrokeDescription(holdPath, 0L, 320L, true);
        if (!dispatchGestureSync(new GestureDescription.Builder().addStroke(stage1).build(), 3000L)) {
            checkContinue(true);
            sleepSafe(200L, true);
            singleStrokeFallbackDrag(waypointsPx, w, h);
            return;
        }

        // Stage 2: Gentle 22px initial lift-off + controlled human-speed multi-waypoint glide
        Path glidePath = new Path();
        glidePath.moveTo(x0m, y0m);
        double totalPx = 0.0;
        float prevX = x0m, prevY = y0m;

        float firstTargetX = waypointsPx.size() > 2 ? clampSafeDragX(waypointsPx.get(1)[0], w) : xnm;
        float firstTargetY = waypointsPx.size() > 2 ? clampSafeDragY(waypointsPx.get(1)[1], h) : ynm;
        double seg1Dist = Math.hypot(firstTargetX - x0m, firstTargetY - y0m);
        if (seg1Dist > 44.0) {
            float liftX = clampSafeDragX(x0m + 22.0 * (firstTargetX - x0m) / seg1Dist, w);
            float liftY = clampSafeDragY(y0m + 22.0 * (firstTargetY - y0m) / seg1Dist, h);
            glidePath.lineTo(liftX, liftY);
            totalPx += Math.hypot(liftX - prevX, liftY - prevY);
            prevX = liftX;
            prevY = liftY;
        }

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

        long glideDurMs = Math.max(620L, Math.min(1200L, (long) (totalPx * 0.76)));
        GestureDescription.StrokeDescription stage2 = stage1.continueStroke(glidePath, 0L, glideDurMs, true);
        if (!dispatchGestureSync(new GestureDescription.Builder().addStroke(stage2).build(), glideDurMs + 3000L)) {
            checkContinue(true);
            sleepSafe(200L, true);
            singleStrokeFallbackDrag(waypointsPx, w, h);
            return;
        }

        // Stage 3: 150ms grid-tile snap settle & lift
        Path settlePath = new Path();
        settlePath.moveTo(xnm, ynm);
        settlePath.lineTo(xn, yn);
        GestureDescription.StrokeDescription stage3 = stage2.continueStroke(settlePath, 0L, 150L, false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stage3).build(), 3000L);
    }

    private void singleStrokeFallbackDrag(List<double[]> waypointsPx, int w, int h) {
        if (waypointsPx == null || waypointsPx.size() < 2) return;
        float x0 = clampSafeDragX(waypointsPx.get(0)[0], w);
        float y0 = clampSafeDragY(waypointsPx.get(0)[1], h);
        Path p = new Path();
        p.moveTo(x0, y0);
        // 12 micro-dwell oscillations within +/-1.5px at start to hold-grab inside a single StrokeDescription
        for (int k = 0; k < 12; k++) {
            float ox = (k % 2 == 0) ? 1.5f : -1.5f;
            float oy = (k % 2 == 0) ? 1.5f : -1.5f;
            p.lineTo(clampSafeDragX(x0 + ox, w), clampSafeDragY(y0 + oy, h));
        }
        for (int i = 1; i < waypointsPx.size(); i++) {
            p.lineTo(clampSafeDragX(waypointsPx.get(i)[0], w), clampSafeDragY(waypointsPx.get(i)[1], h));
        }
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0L, 1150L, false);
        dispatchGestureSync(new GestureDescription.Builder().addStroke(stroke).build(), 4000L);
    }
}
