package com.yuup.froggygeostudio;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Clean 1-Tap Native Control Center for Froggy Geo Studio v2.5.0 on Pixel 11 Pro.
 * - Guided 3-button Android 15/16/17 Restricted Settings unlock.
 * - 1-Tap Unrestricted Battery popup to stop Android's 60-second background auto-disable.
 * - Floating Live HUD + automatic Screen Stay-Awake during runs.
 * - Multi-page inventory drawer support + all 7 geometric patterns.
 *
 * License: GPL-3.0-or-later
 */
public class MainActivity extends Activity implements FroggyAccessibilityService.StatusListener {

    private static final int REQ_NOTIF_PERM = 501;

    private static final String[] PATTERN_LABELS = new String[] {
            "Concentric Mandala (rings around Mushroom House)",
            "Golden Fibonacci Spiral (137.5° phyllotaxis)",
            "Hexagonal Honeycomb (60° Bravais lattice)",
            "French Courtyard Diamond (cross avenues + parterres)",
            "Star & Polar Rose (focal statues on tips)",
            "Nested Heart (frames Mushroom House)",
            "4-Quadrant Themed Zones (Orchard / Moon / Shrine / Walk)"
    };
    private static final String[] PATTERN_VALUES = FroggyCore.PATTERNS;

    private static final String[] MODE_LABELS = new String[] {
            "✨ Full Sweep — Harvest Currency/Sparkles + Collect to Bag & Redeploy Pattern",
            "🔄 In-Place + Bag — Harvest Currency, Keep Grown Plants on Ground",
            "☀️ Currency & Sparkles Only — Auto-Tap Sun/Moon/Water/Snow & Sparkles",
            "🏝️ Island Only — Rearrange Placed Items In-Place",
            "📦 Inventory Only — Deploy Items From Bag Into Pattern"
    };
    private static final String[] MODE_VALUES = new String[] { "sweep", "auto", "harvest", "island", "drawer" };

    private static final String[] DRAWER_LIMIT_LABELS = new String[] {
            "All Owned Items — up to 240 (Full Bag + Stacks)",
            "Up to 80 Inventory Items + Remaining Ground Items",
            "Up to 30 Inventory Items + Remaining Ground Items",
            "Up to 12 Inventory Slots (1 Single Pull Each)"
    };
    private static final int[] DRAWER_LIMIT_ITEMS = new int[] { 240, 80, 30, 12 };
    private static final int[] DRAWER_LIMIT_PAGES = new int[] { 25, 16, 7, 1 };

    private static final String[] PLANE_LABELS = new String[] {
            "True Isometric Island (2:1 perspective)",
            "2D Screen Symmetric (circular on display)"
    };
    private static final String[] PLANE_VALUES = new String[] { "island", "screen" };

    private static final Integer[] SYMMETRY_VALUES = new Integer[] { 4, 5, 6, 8, 10 };

    // Colors (Dark Emerald Palette)
    private static final int COL_BG = Color.parseColor("#071412");
    private static final int COL_CARD = Color.parseColor("#102621");
    private static final int COL_CARD_WARN = Color.parseColor("#2A1F0B");
    private static final int COL_CARD_OK = Color.parseColor("#0B2E22");
    private static final int COL_EMERALD = Color.parseColor("#10B981");
    private static final int COL_AMBER = Color.parseColor("#F59E0B");
    private static final int COL_RED = Color.parseColor("#EF4444");
    private static final int COL_TEXT = Color.parseColor("#ECFDF5");
    private static final int COL_MUTED = Color.parseColor("#9CA3AF");
    private static final int COL_BORDER = Color.parseColor("#1F4B3E");

    private TextView statusBadge;
    private TextView statusDetail;
    private LinearLayout statusCard;
    private LinearLayout batteryCard;
    private TextView batteryTitle;
    private TextView batteryDesc;
    private Button batteryButton;
    private LinearLayout setupCard;
    private Spinner patternSpinner;
    private Spinner modeSpinner;
    private Spinner drawerLimitSpinner;
    private Spinner symmetrySpinner;
    private Spinner planeSpinner;
    private CheckBox floatingHudCheck;
    private CheckBox skipLaunchCheck;
    private Button startButton;
    private Button stopButton;
    private TextView logView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        requestNotifPermissionIfNeeded();
    }

    @Override
    protected void onResume() {
        super.onResume();
        FroggyAccessibilityService.addStatusListener(this);
        syncDefaultConfig();
        refreshUiState();
    }

    @Override
    protected void onPause() {
        FroggyAccessibilityService.removeStatusListener(this);
        super.onPause();
    }

    @Override
    public void onStatusChanged(boolean connected, boolean running, String headline, List<String> logs) {
        runOnUiThread(this::refreshUiState);
    }

    private void requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQ_NOTIF_PERM);
            }
        }
    }

    private boolean isBatteryUnrestricted() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private boolean isAccessibilityServiceEnabledInSettings() {
        String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        ComponentName expected = new ComponentName(this, FroggyAccessibilityService.class);
        String full = expected.flattenToString();
        String shortName = expected.flattenToShortString();
        TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
        splitter.setString(enabled);
        while (splitter.hasNext()) {
            String item = splitter.next();
            if (item.equalsIgnoreCase(full) || item.equalsIgnoreCase(shortName)) {
                return true;
            }
        }
        return false;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private GradientDrawable roundedBox(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    private Button styledButton(String text, int bgColor, int textColor, int minHeightDp) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundedBox(bgColor, 0, 12));
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        b.setMinHeight(dp(minHeightDp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private TextView sectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private Spinner styledSpinner(Object[] items) {
        Spinner sp = new Spinner(this);
        ArrayAdapter<Object> adapter = new ArrayAdapter<Object>(this, android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(COL_TEXT);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                tv.setPadding(dp(10), dp(10), dp(10), dp(10));
                return tv;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                tv.setBackgroundColor(COL_CARD);
                tv.setTextColor(COL_TEXT);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                tv.setPadding(dp(14), dp(12), dp(14), dp(12));
                return tv;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(adapter);
        sp.setBackground(roundedBox(Color.parseColor("#0B1C18"), COL_BORDER, 10));
        sp.setMinimumHeight(dp(48));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                syncDefaultConfig();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        return sp;
    }

    private LinearLayout makeCard(int bgColor, int strokeColor) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedBox(bgColor, strokeColor, 14));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COL_BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(22), dp(16), dp(28));
        scroll.addView(root);

        // Header
        TextView title = new TextView(this);
        title.setText("Froggy Geo Studio v2.5.0");
        title.setTextColor(COL_TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Currency & Sparkle Harvester • Inventory Sweep & Geometric Redeploy");
        subtitle.setTextColor(COL_EMERALD);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        root.addView(subtitle);

        // Live Service Status Banner
        statusCard = makeCard(COL_CARD_WARN, COL_AMBER);
        statusBadge = new TextView(this);
        statusBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        statusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        statusCard.addView(statusBadge);

        statusDetail = new TextView(this);
        statusDetail.setTextColor(COL_TEXT);
        statusDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sdLp.topMargin = dp(4);
        statusDetail.setLayoutParams(sdLp);
        statusCard.addView(statusDetail);
        root.addView(statusCard);

        // 1-Tap Battery Keep-Alive Card (Fixes 1-Minute Android 15/16/17 Auto-Disable!)
        batteryCard = makeCard(COL_CARD_WARN, COL_AMBER);
        batteryTitle = new TextView(this);
        batteryTitle.setTextColor(COL_AMBER);
        batteryTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        batteryTitle.setTypeface(Typeface.DEFAULT_BOLD);
        batteryCard.addView(batteryTitle);

        batteryDesc = new TextView(this);
        batteryDesc.setTextColor(COL_TEXT);
        batteryDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        batteryDesc.setPadding(0, dp(4), 0, dp(4));
        batteryCard.addView(batteryDesc);

        batteryButton = styledButton("⚡ Prevent 1-Min Auto-Disable (1-Tap Allow)", Color.parseColor("#D97706"), Color.WHITE, 48);
        batteryButton.setOnClickListener(v -> requestIgnoreBatteryOptimizations());
        batteryCard.addView(batteryButton);
        root.addView(batteryCard);

        // Guided One-Time Setup Card (Android 15/16/17 Sideloaded Accessibility Unlock)
        setupCard = makeCard(COL_CARD, COL_AMBER);
        TextView setupTitle = new TextView(this);
        setupTitle.setText("ONE-TIME ACCESSIBILITY SETUP (3 QUICK TAPS)");
        setupTitle.setTextColor(COL_AMBER);
        setupTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        setupTitle.setTypeface(Typeface.DEFAULT_BOLD);
        setupCard.addView(setupTitle);

        TextView setupExplain = new TextView(this);
        setupExplain.setText(
                "Android protects sideloaded apps with a one-time 'Restricted setting' lock. "
                        + "Follow these 3 buttons in order (leave the 'Shortcut' toggle OFF so Android's floating dot doesn't toggle it off):");
        setupExplain.setTextColor(COL_MUTED);
        setupExplain.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        setupExplain.setPadding(0, dp(6), 0, dp(4));
        setupCard.addView(setupExplain);

        Button btnStep1 = styledButton("1. Open Accessibility Settings (Trigger Prompt)", Color.parseColor("#1D4ED8"), Color.WHITE, 48);
        btnStep1.setOnClickListener(v -> {
            Toast.makeText(this, "Tap 'Froggy Geo Studio Autopilot'. If blocked, tap OK & return.", Toast.LENGTH_LONG).show();
            openAccessibilitySettings();
        });
        setupCard.addView(btnStep1);

        Button btnStep2 = styledButton("2. Open App Info -> Allow Restricted Settings", Color.parseColor("#B45309"), Color.WHITE, 48);
        btnStep2.setOnClickListener(v -> {
            Toast.makeText(this, "Tap ⋮ (top-right) -> Allow restricted settings", Toast.LENGTH_LONG).show();
            openAppInfoSettings();
        });
        setupCard.addView(btnStep2);

        Button btnStep3 = styledButton("3. Open Accessibility -> Toggle Autopilot ON", Color.parseColor("#047857"), Color.WHITE, 48);
        btnStep3.setOnClickListener(v -> {
            Toast.makeText(this, "Toggle 'Use Froggy Geo Studio Autopilot' ON (leave Shortcut OFF)", Toast.LENGTH_LONG).show();
            openAccessibilitySettings();
        });
        setupCard.addView(btnStep3);
        root.addView(setupCard);

        // Pattern & Autopilot Options Card
        LinearLayout optsCard = makeCard(COL_CARD, COL_BORDER);
        TextView optsTitle = new TextView(this);
        optsTitle.setText("GEOMETRIC PATTERN & PLACEMENT");
        optsTitle.setTextColor(COL_EMERALD);
        optsTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        optsTitle.setTypeface(Typeface.DEFAULT_BOLD);
        optsCard.addView(optsTitle);

        optsCard.addView(sectionLabel("Pattern Style"));
        patternSpinner = styledSpinner(PATTERN_LABELS);
        optsCard.addView(patternSpinner);

        optsCard.addView(sectionLabel("Items To Arrange"));
        modeSpinner = styledSpinner(MODE_LABELS);
        optsCard.addView(modeSpinner);

        optsCard.addView(sectionLabel("Owned Inventory Drawer Depth"));
        drawerLimitSpinner = styledSpinner(DRAWER_LIMIT_LABELS);
        optsCard.addView(drawerLimitSpinner);

        optsCard.addView(sectionLabel("Symmetry Order (Rings / Star Tips / Spiral Arms)"));
        symmetrySpinner = styledSpinner(SYMMETRY_VALUES);
        symmetrySpinner.setSelection(2); // default 6
        optsCard.addView(symmetrySpinner);

        optsCard.addView(sectionLabel("Projection Plane"));
        planeSpinner = styledSpinner(PLANE_LABELS);
        optsCard.addView(planeSpinner);

        floatingHudCheck = new CheckBox(this);
        floatingHudCheck.setText("Show live floating HUD bar over Froggy's World (keeps screen on)");
        floatingHudCheck.setTextColor(COL_TEXT);
        floatingHudCheck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        floatingHudCheck.setChecked(FroggyAccessibilityService.isShowFloatingHudEnabled());
        floatingHudCheck.setPadding(dp(4), dp(12), dp(4), dp(2));
        floatingHudCheck.setOnCheckedChangeListener((btn, checked) ->
                FroggyAccessibilityService.setShowFloatingHudEnabled(checked));
        optsCard.addView(floatingHudCheck);

        skipLaunchCheck = new CheckBox(this);
        skipLaunchCheck.setText("Froggy's World is already open (4s countdown to switch back)");
        skipLaunchCheck.setTextColor(COL_TEXT);
        skipLaunchCheck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        skipLaunchCheck.setPadding(dp(4), dp(6), dp(4), dp(4));
        skipLaunchCheck.setOnCheckedChangeListener((btn, checked) -> {
            updatePrimaryButtonLabel();
            syncDefaultConfig();
        });
        optsCard.addView(skipLaunchCheck);

        root.addView(optsCard);

        // Primary Start / Stop Buttons
        startButton = styledButton("▶ AUTO-OPEN FROGGY'S WORLD & ORGANIZE MY ITEMS", COL_EMERALD, Color.parseColor("#04231A"), 64);
        startButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        startButton.setOnClickListener(v -> onStartClicked());
        root.addView(startButton);

        stopButton = styledButton("■ STOP AUTOPILOT NOW", COL_RED, Color.WHITE, 52);
        stopButton.setOnClickListener(v -> FroggyAccessibilityService.requestStop("Stopped from app screen."));
        root.addView(stopButton);

        // Live Log Card
        LinearLayout logCard = makeCard(COL_CARD, COL_BORDER);
        TextView logTitle = new TextView(this);
        logTitle.setText("LIVE AUTOPILOT LOG");
        logTitle.setTextColor(COL_MUTED);
        logTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logCard.addView(logTitle);

        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#A7F3D0"));
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(0, dp(6), 0, 0);
        logView.setText("Waiting to start...");
        logCard.addView(logView);

        Button copyLogBtn = styledButton("📋 Copy Autopilot Log", Color.parseColor("#18362E"), COL_TEXT, 40);
        copyLogBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        copyLogBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && logView != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Froggy Autopilot Log", logView.getText()));
                Toast.makeText(this, "Copied autopilot log to clipboard.", Toast.LENGTH_SHORT).show();
            }
        });
        logCard.addView(copyLogBtn);
        root.addView(logCard);

        // Safety Footer
        TextView footer = new TextView(this);
        footer.setText(
                "Screen automatically stays awake while organizing and sleeps normally afterward. "
                        + "0 seeds reverted • Stash detours • 100% offline • Swipe Home anytime to stop.");
        footer.setTextColor(COL_MUTED);
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        footer.setGravity(Gravity.CENTER_HORIZONTAL);
        footer.setPadding(dp(8), dp(14), dp(8), dp(8));
        root.addView(footer);

        setContentView(scroll);
    }

    private FroggyAccessibilityService.RunConfig buildCurrentConfig() {
        String pattern = PATTERN_VALUES[patternSpinner.getSelectedItemPosition()];
        String mode = MODE_VALUES[modeSpinner.getSelectedItemPosition()];
        int limIdx = drawerLimitSpinner.getSelectedItemPosition();
        int maxDrawer = DRAWER_LIMIT_ITEMS[limIdx];
        int pages = DRAWER_LIMIT_PAGES[limIdx];
        int symmetry = SYMMETRY_VALUES[symmetrySpinner.getSelectedItemPosition()];
        String plane = PLANE_VALUES[planeSpinner.getSelectedItemPosition()];
        boolean skipLaunch = skipLaunchCheck.isChecked();
        return new FroggyAccessibilityService.RunConfig(pattern, mode, symmetry, plane, pages, maxDrawer, skipLaunch);
    }

    private void syncDefaultConfig() {
        if (patternSpinner != null && modeSpinner != null && drawerLimitSpinner != null) {
            FroggyAccessibilityService.setDefaultRunConfig(buildCurrentConfig());
            updatePrimaryButtonLabel();
        }
    }

    private void updatePrimaryButtonLabel() {
        if (startButton == null) return;
        String mode = (modeSpinner != null && modeSpinner.getSelectedItemPosition() >= 0
                && modeSpinner.getSelectedItemPosition() < MODE_VALUES.length)
                ? MODE_VALUES[modeSpinner.getSelectedItemPosition()]
                : "sweep";
        boolean skip = skipLaunchCheck != null && skipLaunchCheck.isChecked();
        if ("harvest".equals(mode)) {
            startButton.setText(skip
                    ? "▶ HARVEST SPARKLES & CURRENCY (4s COUNTDOWN)"
                    : "▶ AUTO-OPEN FROGGY'S WORLD & HARVEST CURRENCY");
        } else if ("sweep".equals(mode)) {
            startButton.setText(skip
                    ? "▶ HARVEST + COLLECT TO BAG & REDEPLOY (4s)"
                    : "▶ HARVEST CURRENCY + COLLECT & ORGANIZE");
        } else if (skip) {
            startButton.setText("▶ ORGANIZE OPEN FROGGY'S WORLD (4s COUNTDOWN)");
        } else {
            startButton.setText("▶ AUTO-OPEN FROGGY'S WORLD & ORGANIZE MY ITEMS");
        }
    }

    private void refreshUiState() {
        boolean serviceConnected = FroggyAccessibilityService.isConnected();
        boolean settingsEnabled = isAccessibilityServiceEnabledInSettings();
        boolean ready = serviceConnected;
        boolean isRun = FroggyAccessibilityService.isRunning();
        boolean unrestricted = isBatteryUnrestricted();

        if (ready) {
            statusCard.setBackground(roundedBox(COL_CARD_OK, COL_EMERALD, 14));
            statusBadge.setTextColor(COL_EMERALD);
            statusBadge.setText(isRun ? "⚡ AUTOPILOT ACTIVE — " + FroggyAccessibilityService.getCurrentHeadline()
                    : "✅ READY — Autopilot Service Active");
            statusDetail.setText(isRun
                    ? "Screen stays awake automatically. Tap Stop on the floating bar or swipe Home anytime."
                    : "Choose any pattern below and tap the green button (or tap ▶ Run on the floating bar inside Froggy's World).");
            setupCard.setVisibility(View.GONE);
        } else {
            statusCard.setBackground(roundedBox(COL_CARD_WARN, COL_AMBER, 14));
            statusBadge.setTextColor(COL_AMBER);
            statusBadge.setText(settingsEnabled
                    ? "⏳ Reconnecting Accessibility Service..."
                    : "🔒 SETUP REQUIRED — Enable Autopilot Permission Once");
            statusDetail.setText(settingsEnabled
                    ? "Toggle 'Froggy Geo Studio Autopilot' OFF and back ON in Accessibility Settings."
                    : "Tap the 3 numbered buttons below once. Leave 'Shortcut' OFF in Accessibility Settings.");
            setupCard.setVisibility(View.VISIBLE);
        }

        if (unrestricted) {
            batteryCard.setBackground(roundedBox(COL_CARD_OK, COL_EMERALD, 14));
            batteryTitle.setTextColor(COL_EMERALD);
            batteryTitle.setText("✅ UNRESTRICTED BATTERY & SCREEN STAY-AWAKE READY");
            batteryDesc.setText("Android will no longer freeze or disable Autopilot after 1 minute. Screen automatically stays on while organizing.");
            batteryButton.setVisibility(View.GONE);
        } else {
            batteryCard.setBackground(roundedBox(COL_CARD_WARN, COL_AMBER, 14));
            batteryTitle.setTextColor(COL_AMBER);
            batteryTitle.setText("⚡ STOP 1-MINUTE AUTO-SHUTOFF (1 TAP)");
            batteryDesc.setText("Pixel's background battery freezer turns off sideloaded Accessibility services after 60s. Tap below and choose 'Allow' once:");
            batteryButton.setVisibility(View.VISIBLE);
        }

        startButton.setEnabled(ready && !isRun);
        startButton.setAlpha(ready && !isRun ? 1.0f : 0.45f);
        updatePrimaryButtonLabel();

        stopButton.setVisibility(isRun ? View.VISIBLE : View.GONE);

        List<String> logs = FroggyAccessibilityService.getLogsSnapshot();
        if (logs.isEmpty()) {
            logView.setText("Ready. Tap the green button to open Froggy's World and organize all owned items.");
        } else {
            StringBuilder sb = new StringBuilder();
            int start = Math.max(0, logs.size() - 16);
            for (int i = start; i < logs.size(); i++) {
                if (i > start) sb.append('\n');
                sb.append(logs.get(i));
            }
            logView.setText(sb.toString());
        }
    }

    private void onStartClicked() {
        if (!FroggyAccessibilityService.isConnected()) {
            Toast.makeText(this, "Complete the Accessibility setup above first!", Toast.LENGTH_SHORT).show();
            return;
        }
        FroggyAccessibilityService.RunConfig cfg = buildCurrentConfig();
        // Start keep-alive service from foreground Activity context (100% exempt on Android 14/15/16)
        FroggyKeepAliveService.startSafely(this, "Organizing " + cfg.pattern + " layout...");
        FroggyAccessibilityService.startAutopilot(cfg);
        refreshUiState();
    }

    private void requestIgnoreBatteryOptimizations() {
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                openAppInfoSettings();
            }
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "Open Android Settings -> Accessibility manually.", Toast.LENGTH_LONG).show();
        }
    }

    private void openAppInfoSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(this, "Open Android Settings -> Apps -> Froggy Geo Studio.", Toast.LENGTH_LONG).show();
        }
    }
}
