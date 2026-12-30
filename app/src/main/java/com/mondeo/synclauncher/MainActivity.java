package com.mondeo.synclauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    public static final int SCREEN_HOME = 0;
    public static final int SCREEN_APPS = 1;
    public static final int SCREEN_RADIO = 2;
    public static final int SCREEN_SETTINGS = 3;
    public static final int SCREEN_VEHICLE = 4;
    public static final int SCREEN_DIAG = 5;

    private static final long CLOCK_TICK_MS = 10_000L;
    private static boolean splashShownThisProcess = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", new Locale("hu", "HU"));
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("MMMM d., EEEE", new Locale("hu", "HU"));

    private FrameLayout physicalScreen;
    private FrameLayout aspectBox;
    private FrameLayout edgeBox;
    private LinearLayout appRoot;
    private FrameLayout mainArea;

    private View viewHome;
    private View viewApps;
    private View viewRadio;
    private View viewVehicle;
    private View viewDiag;
    private View viewSettings;
    private View splashOverlay;
    private View inappAlertBanner;
    private View inappAlertStrip;
    private TextView tvInappAlertTitle;
    private TextView tvInappAlertSub;
    private final Runnable hideInappBanner = () -> {
        if (inappAlertBanner != null) inappAlertBanner.setVisibility(View.GONE);
    };

    private TextView tvDockClock;
    private ImageView ivDockBt;
    private ImageView ivDockHome;
    private ImageView ivDockLogo;
    private View dockIndRadio;
    private View dockIndVehicle;
    private View dockIndSettings;

    private TextView tvDashDate;
    private TextView tvDashCarplaySub;
    private TextView tvTileDsp;
    private TextView tvTileTorque;
    private TextView tvTileNav;

    private HorizontalScrollView appsPagerScroll;
    private LinearLayout appsPagesContainer;
    private LinearLayout appsPageDots;

    // Settings & updater views
    private LinearLayout settingsAppsGroup;
    private LinearLayout segAspect;
    private LinearLayout segUiScale;
    private SeekBar seekEdge;
    private TextView tvEdgeVal;
    private Switch swSplash;
    private Switch swFullscreen;
    private LinearLayout segAccentTheme;
    private Switch swHeadlightDim;
    private Switch swSmartAlerts;
    private Switch swCarplayHud;
    private LinearLayout segCpTheme;
    private View rowUsagePerm;
    private TextView tvUsagePerm;
    private View rowOverlayPerm;
    private TextView tvOverlayPerm;

    private TextView tvUpdateSource;
    private View rowUpdatePerm;
    private TextView tvUpdatePerm;
    private TextView tvUpdateStatus;
    private TextView tvUpdateNotes;
    private ProgressBar progressUpdate;
    private Button btnUpdateCheck;
    private Button btnUpdateDownload;
    private Button btnUpdateInstall;

    private RadioController radioController;
    private VehicleDataController vehicleController;
    private DiagnosticsController diagController;
    private UpdateManager updateManager;
    private UpdateManager.UpdateInfo pendingUpdateInfo;
    private boolean headlightsOn = false;

    private final VehicleTelemetryService.TelemetryListener telemetryListener =
            new VehicleTelemetryService.TelemetryListener() {
                @Override
                public void onTelemetrySnapshot(VehicleTelemetryService.Snapshot s) {
                    if (vehicleController != null) vehicleController.onTelemetrySnapshot(s);
                    if (diagController != null) diagController.onTelemetrySnapshot(s);
                }

                @Override
                public void onHeadlightChanged(boolean on) {
                    headlightsOn = on;
                    ThemeManager.applyToActivity(MainActivity.this, headlightsOn);
                }
            };

    private final OverlayAlertManager.InAppFallback inAppAlertFallback =
            new OverlayAlertManager.InAppFallback() {
                @Override
                public void onShow(String tag, int severity, String title, String subtitle, long durationMs) {
                    if (inappAlertBanner == null) return;
                    if (inappAlertStrip != null) {
                        inappAlertStrip.setBackgroundColor(OverlayAlertManager.resolveColor(severity));
                    }
                    if (tvInappAlertTitle != null) tvInappAlertTitle.setText(title);
                    if (tvInappAlertSub != null) {
                        tvInappAlertSub.setText(subtitle);
                        tvInappAlertSub.setVisibility(subtitle == null || subtitle.isEmpty() ? View.GONE : View.VISIBLE);
                    }
                    inappAlertBanner.setVisibility(View.VISIBLE);
                    handler.removeCallbacks(hideInappBanner);
                    if (durationMs > 0) handler.postDelayed(hideInappBanner, durationMs);
                }

                @Override
                public void onDismiss(String tag) {
                    handler.removeCallbacks(hideInappBanner);
                    if (inappAlertBanner != null) inappAlertBanner.setVisibility(View.GONE);
                }
            };

    private int activeScreen = SCREEN_HOME;
    private int lastEffectiveWidthDp = 1024;
    private boolean pkgReceiverRegistered = false;

    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            updateClock();
            handler.postDelayed(this, CLOCK_TICK_MS);
        }
    };

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            AppResolver.invalidate();
            refreshDynamicLabels();
            if (activeScreen == SCREEN_APPS) {
                buildAppsPages();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        updateManager = new UpdateManager(this);
        radioController = new RadioController(this);
        vehicleController = new VehicleDataController(this);
        diagController = new DiagnosticsController(this);

        // Start persistent foreground telemetry service (runs behind ZLink/CarPlay too!)
        VehicleTelemetryService.ensureStarted(this);

        bindViews();
        radioController.bindViews(findViewById(android.R.id.content));
        vehicleController.bindHomeCard(viewHome);
        vehicleController.bindViews(viewVehicle);
        diagController.bindViews(viewDiag);
        setupDock();
        setupDashboard();
        setupSettings();
        setupAppsPagerScroll();

        ThemeManager.applyToActivity(this, headlightsOn);

        physicalScreen.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                applyScreenProportions();
            }
        });

        updateClock();
        refreshDynamicLabels();
        showScreen(SCREEN_HOME);
        maybeShowSplash();
        FullscreenHelper.apply(this);
    }

    private void bindViews() {
        physicalScreen = findViewById(R.id.physical_screen);
        aspectBox = findViewById(R.id.aspect_box);
        edgeBox = findViewById(R.id.edge_box);
        appRoot = findViewById(R.id.app_root);
        mainArea = findViewById(R.id.main_area);

        viewHome = findViewById(R.id.view_home);
        viewApps = findViewById(R.id.view_apps);
        viewRadio = findViewById(R.id.view_radio);
        viewVehicle = findViewById(R.id.view_vehicle);
        viewDiag = findViewById(R.id.view_diag);
        viewSettings = findViewById(R.id.view_settings);
        splashOverlay = findViewById(R.id.splash_overlay);
        inappAlertBanner = findViewById(R.id.inapp_alert_banner);
        inappAlertStrip = findViewById(R.id.inapp_alert_strip);
        tvInappAlertTitle = findViewById(R.id.tv_inapp_alert_title);
        tvInappAlertSub = findViewById(R.id.tv_inapp_alert_sub);
        View btnAlertClose = findViewById(R.id.btn_inapp_alert_close);
        if (btnAlertClose != null) {
            btnAlertClose.setOnClickListener(v -> inappAlertBanner.setVisibility(View.GONE));
        }
        if (inappAlertBanner != null) {
            inappAlertBanner.setOnClickListener(v -> inappAlertBanner.setVisibility(View.GONE));
        }

        tvDockClock = findViewById(R.id.tv_dock_clock);
        ivDockBt = findViewById(R.id.iv_dock_bt);
        ivDockHome = findViewById(R.id.iv_dock_home);
        ivDockLogo = findViewById(R.id.iv_dock_logo);
        dockIndRadio = findViewById(R.id.dock_ind_radio);
        dockIndVehicle = findViewById(R.id.dock_ind_vehicle);
        dockIndSettings = findViewById(R.id.dock_ind_settings);

        tvDashDate = findViewById(R.id.tv_dash_date);
        tvDashCarplaySub = findViewById(R.id.tv_dash_carplay_sub);
        tvTileDsp = findViewById(R.id.tv_tile_dsp);
        tvTileTorque = findViewById(R.id.tv_tile_torque);
        tvTileNav = findViewById(R.id.tv_tile_nav);

        appsPagerScroll = findViewById(R.id.apps_pager_scroll);
        appsPagesContainer = findViewById(R.id.apps_pages_container);
        appsPageDots = findViewById(R.id.apps_page_dots);

        settingsAppsGroup = findViewById(R.id.settings_apps_group);
        segAspect = findViewById(R.id.seg_aspect);
        segUiScale = findViewById(R.id.seg_ui_scale);
        seekEdge = findViewById(R.id.seek_edge);
        tvEdgeVal = findViewById(R.id.tv_edge_val);
        swSplash = findViewById(R.id.sw_splash);
        swFullscreen = findViewById(R.id.sw_fullscreen);
        segAccentTheme = findViewById(R.id.seg_accent_theme);
        swHeadlightDim = findViewById(R.id.sw_headlight_dim);
        swSmartAlerts = findViewById(R.id.sw_smart_alerts);
        swCarplayHud = findViewById(R.id.sw_carplay_hud);
        segCpTheme = findViewById(R.id.seg_cp_theme);
        rowUsagePerm = findViewById(R.id.row_usage_perm);
        tvUsagePerm = findViewById(R.id.tv_usage_perm);
        rowOverlayPerm = findViewById(R.id.row_overlay_perm);
        tvOverlayPerm = findViewById(R.id.tv_overlay_perm);

        tvUpdateSource = findViewById(R.id.tv_update_source);
        rowUpdatePerm = findViewById(R.id.row_update_perm);
        tvUpdatePerm = findViewById(R.id.tv_update_perm);
        tvUpdateStatus = findViewById(R.id.tv_update_status);
        tvUpdateNotes = findViewById(R.id.tv_update_notes);
        progressUpdate = findViewById(R.id.progress_update);
        btnUpdateCheck = findViewById(R.id.btn_update_check);
        btnUpdateDownload = findViewById(R.id.btn_update_download);
        btnUpdateInstall = findViewById(R.id.btn_update_install);
    }

    private void setupDock() {
        View btnCarplay = findViewById(R.id.dock_btn_carplay);
        btnCarplay.setOnClickListener(v -> AppResolver.launchSlotOrPick(this, Slots.CARPLAY, this::refreshDynamicLabels));
        btnCarplay.setOnLongClickListener(v -> {
            AppPickerDialog.show(this, Slots.CARPLAY, this::refreshDynamicLabels);
            return true;
        });

        View btnRadio = findViewById(R.id.dock_btn_radio);
        btnRadio.setOnClickListener(v -> showScreen(SCREEN_RADIO));
        btnRadio.setOnLongClickListener(v -> {
            AppPickerDialog.show(this, Slots.RADIO, this::refreshDynamicLabels);
            return true;
        });

        View btnVehicle = findViewById(R.id.dock_btn_vehicle);
        btnVehicle.setOnClickListener(v -> showScreen(SCREEN_VEHICLE));
        btnVehicle.setOnLongClickListener(v -> {
            AppPickerDialog.show(this, Slots.TORQUE, this::refreshDynamicLabels);
            return true;
        });

        View btnNav = findViewById(R.id.dock_btn_nav);
        btnNav.setOnClickListener(v -> AppResolver.launchSlotOrPick(this, Slots.NAV, this::refreshDynamicLabels));
        btnNav.setOnLongClickListener(v -> {
            AppPickerDialog.show(this, Slots.NAV, this::refreshDynamicLabels);
            return true;
        });

        findViewById(R.id.dock_btn_settings).setOnClickListener(v -> showScreen(SCREEN_SETTINGS));

        findViewById(R.id.dock_btn_home).setOnClickListener(v -> {
            if (activeScreen == SCREEN_HOME) {
                showScreen(SCREEN_APPS);
            } else {
                showScreen(SCREEN_HOME);
            }
        });
    }

    private void setupDashboard() {
        View cardCarplay = findViewById(R.id.card_carplay);
        View btnStart = findViewById(R.id.btn_carplay_start);
        View.OnClickListener launchCarplay = v ->
                AppResolver.launchSlotOrPick(this, Slots.CARPLAY, this::refreshDynamicLabels);
        cardCarplay.setOnClickListener(launchCarplay);
        btnStart.setOnClickListener(launchCarplay);
        cardCarplay.setOnLongClickListener(v -> {
            AppPickerDialog.show(this, Slots.CARPLAY, this::refreshDynamicLabels);
            return true;
        });

        bindSlotTile(R.id.tile_dsp, Slots.DSP);
        View tileDiag = findViewById(R.id.tile_torque);
        tileDiag.setOnClickListener(v -> showScreen(SCREEN_DIAG));
        tileDiag.setOnLongClickListener(v -> {
            AppPickerDialog.show(this, Slots.TORQUE, this::refreshDynamicLabels);
            return true;
        });
        bindSlotTile(R.id.tile_nav, Slots.NAV);
    }

    private void bindSlotTile(int viewId, String slotKey) {
        View tile = findViewById(viewId);
        tile.setOnClickListener(v -> AppResolver.launchSlotOrPick(this, slotKey, this::refreshDynamicLabels));
        tile.setOnLongClickListener(v -> {
            AppPickerDialog.show(this, slotKey, this::refreshDynamicLabels);
            return true;
        });
    }

    public void showScreen(int screen) {
        activeScreen = screen;
        viewHome.setVisibility(screen == SCREEN_HOME ? View.VISIBLE : View.GONE);
        viewApps.setVisibility(screen == SCREEN_APPS ? View.VISIBLE : View.GONE);
        viewRadio.setVisibility(screen == SCREEN_RADIO ? View.VISIBLE : View.GONE);
        viewVehicle.setVisibility(screen == SCREEN_VEHICLE ? View.VISIBLE : View.GONE);
        if (viewDiag != null) viewDiag.setVisibility(screen == SCREEN_DIAG ? View.VISIBLE : View.GONE);
        viewSettings.setVisibility(screen == SCREEN_SETTINGS ? View.VISIBLE : View.GONE);

        dockIndRadio.setVisibility(screen == SCREEN_RADIO ? View.VISIBLE : View.INVISIBLE);
        dockIndVehicle.setVisibility((screen == SCREEN_VEHICLE || screen == SCREEN_DIAG) ? View.VISIBLE : View.INVISIBLE);
        dockIndSettings.setVisibility(screen == SCREEN_SETTINGS ? View.VISIBLE : View.INVISIBLE);
        ivDockHome.setImageResource(screen == SCREEN_HOME ? R.drawable.ic_apps : R.drawable.ic_dashboard);

        vehicleController.setScreenActive(screen == SCREEN_VEHICLE);
        if (diagController != null) diagController.setScreenActive(screen == SCREEN_DIAG);
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) {
            svc.setUiHighSpeed(screen == SCREEN_HOME || screen == SCREEN_VEHICLE || screen == SCREEN_DIAG);
        }

        if (screen == SCREEN_APPS) {
            mainArea.post(this::buildAppsPages);
        } else if (screen == SCREEN_RADIO) {
            radioController.refresh();
        } else if (screen == SCREEN_SETTINGS) {
            refreshSettingsUi();
        }
    }

    public void applyScreenProportions() {
        int physW = physicalScreen.getWidth();
        int physH = physicalScreen.getHeight();
        if (physW <= 0 || physH <= 0) {
            physicalScreen.post(this::applyScreenProportions);
            return;
        }

        String aspectMode = Prefs.getAspectMode(this);
        int boxW = physW;
        int boxH = physH;
        if (!Prefs.ASPECT_AUTO.equals(aspectMode) && aspectMode.contains(":")) {
            String[] parts = aspectMode.split(":");
            try {
                float rw = Float.parseFloat(parts[0]);
                float rh = Float.parseFloat(parts[1]);
                if (rw > 0f && rh > 0f) {
                    float target = rw / rh;
                    if ((float) physW / (float) physH > target) {
                        boxH = physH;
                        boxW = Math.round(physH * target);
                    } else {
                        boxW = physW;
                        boxH = Math.round(physW / target);
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }

        FrameLayout.LayoutParams aspLp = (FrameLayout.LayoutParams) aspectBox.getLayoutParams();
        aspLp.width = boxW;
        aspLp.height = boxH;
        aspLp.gravity = Gravity.CENTER;
        aspectBox.setLayoutParams(aspLp);

        int padPx = dp(Prefs.getEdgePaddingDp(this));
        edgeBox.setPadding(padPx, padPx, padPx, padPx);

        int availW = Math.max(320, boxW - 2 * padPx);
        int availH = Math.max(240, boxH - 2 * padPx);

        float scale = Prefs.getUiScaleFactor(this);
        FrameLayout.LayoutParams rootLp = (FrameLayout.LayoutParams) appRoot.getLayoutParams();
        rootLp.width = Math.round(availW / scale);
        rootLp.height = Math.round(availH / scale);
        rootLp.gravity = Gravity.TOP | Gravity.START;
        appRoot.setLayoutParams(rootLp);
        appRoot.setPivotX(0f);
        appRoot.setPivotY(0f);
        appRoot.setScaleX(scale);
        appRoot.setScaleY(scale);

        float density = getResources().getDisplayMetrics().density;
        lastEffectiveWidthDp = Math.round((availW / scale) / Math.max(0.5f, density));
        int effHeightDp = Math.round((availH / scale) / Math.max(0.5f, density));
        adjustDockSpacing(effHeightDp);

        if (activeScreen == SCREEN_APPS) {
            appsPagerScroll.post(this::buildAppsPages);
        }
    }

    private void adjustDockSpacing(int effHeightDp) {
        boolean compact = effHeightDp < 445;
        int gapPx = dp(compact ? 4 : 7);
        int logoMargin = dp(compact ? 4 : 6);
        if (ivDockLogo != null && ivDockLogo.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) ivDockLogo.getLayoutParams();
            llp.topMargin = logoMargin;
            llp.bottomMargin = logoMargin;
            ivDockLogo.setLayoutParams(llp);
        }
        int[] btnIds = {R.id.dock_btn_carplay, R.id.dock_btn_radio, R.id.dock_btn_vehicle, R.id.dock_btn_nav};
        for (int id : btnIds) {
            View v = findViewById(id);
            if (v != null && v.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
                lp.bottomMargin = gapPx;
                v.setLayoutParams(lp);
            }
        }
    }

    /* ===== Apps Paged Grid ===== */
    private static final class DrawerItem {
        final String label;
        final int glyphBg;
        final int glyphIcon;
        final AppResolver.AppEntry appEntry;
        final String slotKey;
        final int targetScreen;

        DrawerItem(String label, int glyphBg, int glyphIcon, AppResolver.AppEntry appEntry, String slotKey, int targetScreen) {
            this.label = label;
            this.glyphBg = glyphBg;
            this.glyphIcon = glyphIcon;
            this.appEntry = appEntry;
            this.slotKey = slotKey;
            this.targetScreen = targetScreen;
        }
    }

    private void setupAppsPagerScroll() {
        appsPagerScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldX, oldY) -> {
            int pageW = appsPagerScroll.getWidth();
            if (pageW > 0) {
                int idx = Math.round((float) scrollX / pageW);
                updatePageDots(idx);
            }
        });
    }

    private void buildAppsPages() {
        int pageW = appsPagerScroll.getWidth();
        int pageH = appsPagerScroll.getHeight();
        if (pageW <= 0 || pageH <= 0) {
            return;
        }

        List<DrawerItem> items = new ArrayList<>();
        items.add(new DrawerItem(getString(R.string.tile_radio_title), R.drawable.glyph_radio, R.drawable.ic_radio, null, Slots.RADIO, SCREEN_RADIO));
        items.add(new DrawerItem(getString(R.string.tile_vehicle_full_title), R.drawable.glyph_torque, R.drawable.ic_gauge, null, null, SCREEN_VEHICLE));
        items.add(new DrawerItem(getString(R.string.tile_diag_full_title), R.drawable.glyph_torque, R.drawable.ic_torque, null, null, SCREEN_DIAG));
        items.add(new DrawerItem("CarPlay", R.drawable.glyph_carplay, R.drawable.ic_carplay, null, Slots.CARPLAY, -1));
        items.add(new DrawerItem(getString(R.string.tile_nav_title), R.drawable.glyph_nav, R.drawable.ic_nav, null, Slots.NAV, -1));
        items.add(new DrawerItem(getString(R.string.tile_dsp_title), R.drawable.glyph_dsp, R.drawable.ic_dsp, null, Slots.DSP, -1));
        items.add(new DrawerItem(getString(R.string.tile_torque_title), R.drawable.glyph_torque, R.drawable.ic_torque, null, Slots.TORQUE, -1));
        items.add(new DrawerItem(getString(R.string.tile_settings_title), R.drawable.glyph_settings, R.drawable.ic_settings, null, null, SCREEN_SETTINGS));

        for (AppResolver.AppEntry entry : AppResolver.getInstalledApps(this)) {
            items.add(new DrawerItem(entry.label, 0, 0, entry, null, -1));
        }

        int cols = lastEffectiveWidthDp < 960 ? 4 : 5;
        int rows = 2;
        int perPage = cols * rows;
        int pageCount = (int) Math.ceil((double) items.size() / perPage);
        int iconSize = getResources().getDimensionPixelSize(R.dimen.app_icon);

        appsPagesContainer.removeAllViews();
        appsPageDots.removeAllViews();

        for (int p = 0; p < pageCount; p++) {
            LinearLayout page = new LinearLayout(this);
            page.setOrientation(LinearLayout.VERTICAL);
            page.setGravity(Gravity.CENTER);
            page.setLayoutParams(new LinearLayout.LayoutParams(pageW, pageH));

            for (int r = 0; r < rows; r++) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

                for (int c = 0; c < cols; c++) {
                    int idx = p * perPage + r * cols + c;
                    if (idx < items.size()) {
                        row.addView(createDrawerCell(items.get(idx), iconSize));
                    } else {
                        View spacer = new View(this);
                        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
                        row.addView(spacer);
                    }
                }
                page.addView(row);
            }
            appsPagesContainer.addView(page);

            final int targetPage = p;
            View dot = new View(this);
            int dSize = dp(8);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dSize, dSize);
            dlp.leftMargin = dp(4);
            dlp.rightMargin = dp(4);
            dot.setLayoutParams(dlp);
            dot.setOnClickListener(v -> appsPagerScroll.smoothScrollTo(targetPage * pageW, 0));
            appsPageDots.addView(dot);
        }
        updatePageDots(0);
    }

    private View createDrawerCell(DrawerItem item, int iconSize) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setBackgroundResource(R.drawable.item_ripple_bg);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        int p = dp(6);
        cell.setPadding(p, p, p, p);

        FrameLayout iconFrame = new FrameLayout(this);
        iconFrame.setLayoutParams(new LinearLayout.LayoutParams(iconSize, iconSize));

        ImageView iv = new ImageView(this);
        if (item.appEntry != null) {
            iv.setLayoutParams(new FrameLayout.LayoutParams(iconSize, iconSize));
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(item.appEntry.icon);
        } else {
            iconFrame.setBackgroundResource(item.glyphBg);
            int inner = Math.round(iconSize * 0.56f);
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(inner, inner, Gravity.CENTER);
            iv.setLayoutParams(ilp);
            iv.setImageResource(item.glyphIcon);
            iv.setColorFilter(getColor(R.color.v2_text));
        }
        iconFrame.addView(iv);

        TextView tv = new TextView(this);
        tv.setText(item.label);
        tv.setTextColor(getColor(R.color.v2_text));
        tv.setTextSize(12.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(1);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(6);
        tv.setLayoutParams(tlp);

        cell.addView(iconFrame);
        cell.addView(tv);

        cell.setOnClickListener(v -> {
            if (item.targetScreen >= 0) {
                showScreen(item.targetScreen);
            } else if (item.slotKey != null) {
                AppResolver.launchSlotOrPick(this, item.slotKey, this::refreshDynamicLabels);
            } else if (item.appEntry != null) {
                AppResolver.launchEntry(this, item.appEntry);
            }
        });

        cell.setOnLongClickListener(v -> {
            if (item.appEntry != null) {
                Intent info = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                info.setData(Uri.parse("package:" + item.appEntry.component.getPackageName()));
                safeStart(info);
                return true;
            } else if (item.slotKey != null) {
                AppPickerDialog.show(this, item.slotKey, this::refreshDynamicLabels);
                return true;
            }
            return false;
        });

        return cell;
    }

    private void updatePageDots(int activeIdx) {
        int count = appsPageDots.getChildCount();
        for (int i = 0; i < count; i++) {
            GradientDrawable gd = new GradientDrawable();
            gd.setShape(GradientDrawable.OVAL);
            gd.setColor(i == activeIdx ? 0xFFFFFFFF : 0x40FFFFFF);
            appsPageDots.getChildAt(i).setBackground(gd);
        }
    }

    /* ===== Settings & OTA Updater ===== */
    private void setupSettings() {
        TextView tvVer = findViewById(R.id.tv_update_cur_version);
        tvVer.setText(UpdateManager.getCurrentVersionName(this)
                + " (build " + UpdateManager.getCurrentVersionCode(this) + ")");

        findViewById(R.id.row_update_source).setOnClickListener(v -> showUpdateSourceDialog());

        rowUpdatePerm.setOnClickListener(v -> {
            Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
            perm.setData(Uri.parse("package:" + getPackageName()));
            safeStart(perm);
        });

        btnUpdateCheck.setOnClickListener(v -> startUpdateCheck());
        btnUpdateDownload.setOnClickListener(v -> {
            if (pendingUpdateInfo != null && !pendingUpdateInfo.apkUrl.isEmpty()) {
                startUpdateDownload(pendingUpdateInfo.apkUrl);
            }
        });
        btnUpdateInstall.setOnClickListener(v -> updateManager.promptInstall(this));

        String[] aspects = {Prefs.ASPECT_AUTO, "16:9", "16:10", "5:3", "4:3"};
        String[] aspectLabels = {getString(R.string.settings_aspect_auto), "16:9", "16:10", "5:3", "4:3"};
        buildSegmented(segAspect, aspects, aspectLabels, Prefs.getAspectMode(this), val -> {
            Prefs.setAspectMode(this, val);
            applyScreenProportions();
        });

        String[] scales = {Prefs.SCALE_SMALL, Prefs.SCALE_NORMAL, Prefs.SCALE_LARGE};
        String[] scaleLabels = {
                getString(R.string.settings_scale_small),
                getString(R.string.settings_scale_normal),
                getString(R.string.settings_scale_large)
        };
        buildSegmented(segUiScale, scales, scaleLabels, Prefs.getUiScale(this), val -> {
            Prefs.setUiScale(this, val);
            applyScreenProportions();
        });

        seekEdge.setProgress(Prefs.getEdgePaddingDp(this));
        tvEdgeVal.setText(Prefs.getEdgePaddingDp(this) + " dp");
        seekEdge.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvEdgeVal.setText(progress + " dp");
                if (fromUser) {
                    Prefs.setEdgePaddingDp(MainActivity.this, progress);
                    applyScreenProportions();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        swSplash.setChecked(Prefs.isShowSplash(this));
        swSplash.setOnCheckedChangeListener((btn, checked) -> Prefs.setShowSplash(this, checked));

        swFullscreen.setChecked(Prefs.isFullscreen(this));
        swFullscreen.setOnCheckedChangeListener((btn, checked) -> {
            Prefs.setFullscreen(this, checked);
            FullscreenHelper.apply(this);
        });

        // Accent color theme selector (#19)
        if (segAccentTheme != null) {
            String[] themes = {Prefs.THEME_BLUE, Prefs.THEME_CYAN, Prefs.THEME_RED};
            String[] themeLabels = {
                    getString(R.string.settings_theme_blue),
                    getString(R.string.settings_theme_cyan),
                    getString(R.string.settings_theme_red)
            };
            buildSegmented(segAccentTheme, themes, themeLabels, Prefs.getAccentTheme(this), val -> {
                Prefs.setAccentTheme(this, val);
                ThemeManager.applyToActivity(this, headlightsOn);
            });
        }

        if (swHeadlightDim != null) {
            swHeadlightDim.setChecked(Prefs.isHeadlightNightTone(this));
            swHeadlightDim.setOnCheckedChangeListener((btn, checked) -> {
                Prefs.setHeadlightNightTone(this, checked);
                ThemeManager.applyToActivity(this, headlightsOn);
            });
        }

        if (swSmartAlerts != null) {
            swSmartAlerts.setChecked(Prefs.isSmartAlertsEnabled(this));
            swSmartAlerts.setOnCheckedChangeListener((btn, checked) -> Prefs.setSmartAlertsEnabled(this, checked));
        }

        if (swCarplayHud != null) {
            swCarplayHud.setChecked(Prefs.isCarplayHudEnabled(this));
            swCarplayHud.setOnCheckedChangeListener((btn, checked) -> {
                Prefs.setCarplayHudEnabled(this, checked);
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (svc != null) svc.onCarPlayHudSettingChanged();
                if (checked && !OverlayAlertManager.canDrawOverlays(this)) {
                    Toast.makeText(this, "Engedélyezd a megjelenítést más appok felett!", Toast.LENGTH_LONG).show();
                    try {
                        if (svc != null) svc.notifyExternalAppLaunching(false);
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (ActivityNotFoundException ignored) {
                    }
                }
            });
        }

        View btnPreviewHud = findViewById(R.id.btn_preview_carplay_hud);
        if (btnPreviewHud != null) {
            btnPreviewHud.setOnClickListener(v -> {
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (!OverlayAlertManager.canDrawOverlays(this)) {
                    Toast.makeText(this, "Előbb engedélyezd a megjelenítést más appok felett!", Toast.LENGTH_LONG).show();
                    try {
                        if (svc != null) svc.notifyExternalAppLaunching(false);
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (ActivityNotFoundException ignored) {
                    }
                    return;
                }
                if (svc != null) svc.showCarPlayHudPreview();
            });
        }

        if (segCpTheme != null) {
            String[] cpThemes = {Prefs.CP_THEME_AUTO, Prefs.CP_THEME_DARK, Prefs.CP_THEME_LIGHT};
            String[] cpLabels = {
                    getString(R.string.settings_cp_theme_auto),
                    getString(R.string.settings_cp_theme_dark),
                    getString(R.string.settings_cp_theme_light)
            };
            buildSegmented(segCpTheme, cpThemes, cpLabels, Prefs.getCarplayHudTheme(this), val -> {
                Prefs.setCarplayHudTheme(this, val);
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (svc != null) svc.refreshCarPlayHudTheme();
            });
        }

        View btnCpReset = findViewById(R.id.btn_cp_reset_pos);
        if (btnCpReset != null) {
            btnCpReset.setOnClickListener(v -> {
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (svc != null) svc.resetCarPlayHudPositions();
                else Prefs.resetCarplaySlotPositions(this);
                Toast.makeText(this, "Oldalsáv dobozok alaphelyzetbe állítva!", Toast.LENGTH_SHORT).show();
            });
        }

        if (rowUsagePerm != null) {
            rowUsagePerm.setOnClickListener(v -> {
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (svc != null) svc.notifyExternalAppLaunching(false);
                try {
                    startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                } catch (ActivityNotFoundException e) {
                    safeStart(new Intent(Settings.ACTION_SETTINGS));
                }
            });
        }

        if (rowOverlayPerm != null) {
            rowOverlayPerm.setOnClickListener(v -> {
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (svc != null) svc.notifyExternalAppLaunching(false);
                try {
                    Intent perm = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(perm);
                } catch (ActivityNotFoundException e) {
                    Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    safeStart(details);
                }
            });
        }

        View btnTestOverlay = findViewById(R.id.btn_test_overlay);
        if (btnTestOverlay != null) {
            btnTestOverlay.setOnClickListener(v -> {
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (svc != null) svc.showTestOverlayAlert();
            });
        }

        findViewById(R.id.row_android_settings).setOnClickListener(v ->
                safeStart(new Intent(Settings.ACTION_SETTINGS)));

        findViewById(R.id.row_home_settings).setOnClickListener(v -> {
            // Native QF001 / Ossuret S6 default launcher registration (no root required)
            try {
                sendBroadcast(new Intent(QfMcuBridge.CMD_SET_LAUNCHER)
                        .putExtra("packageName", getPackageName()));
            } catch (RuntimeException ignored) {
            }
            try {
                startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
            } catch (ActivityNotFoundException e) {
                safeStart(new Intent(Settings.ACTION_SETTINGS));
            }
        });
    }

    private interface StrCallback {
        void onPick(String value);
    }

    private void buildSegmented(LinearLayout container, String[] values, String[] labels, String current, StrCallback onPick) {
        container.removeAllViews();
        for (int i = 0; i < values.length; i++) {
            final String val = values[i];
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setTextSize(12f);
            tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
            tv.setPadding(dp(11), dp(6), dp(11), dp(6));
            tv.setClickable(true);
            tv.setFocusable(true);
            boolean active = val.equals(current);
            tv.setBackgroundResource(active ? R.drawable.v2_seg_item_active : 0);
            tv.setTextColor(getColor(active ? R.color.v2_text : R.color.v2_text_sec));
            tv.setOnClickListener(v -> {
                onPick.onPick(val);
                buildSegmented(container, values, labels, val, onPick);
            });
            container.addView(tv);
        }
    }

    private void refreshSettingsUi() {
        String src = Prefs.getUpdateUrl(this);
        tvUpdateSource.setText(src.isEmpty() ? getString(R.string.settings_update_source_unset) : src);

        boolean canInstall = getPackageManager().canRequestPackageInstalls();
        tvUpdatePerm.setText(canInstall
                ? R.string.settings_update_perm_ok
                : R.string.settings_update_perm_missing);
        tvUpdatePerm.setTextColor(getColor(canInstall ? R.color.v2_green : R.color.v2_yellow));

        if (tvOverlayPerm != null) {
            boolean canOverlay = OverlayAlertManager.canDrawOverlays(this);
            tvOverlayPerm.setText(canOverlay
                    ? R.string.settings_overlay_perm_ok
                    : R.string.settings_overlay_perm_missing);
            tvOverlayPerm.setTextColor(getColor(canOverlay ? R.color.v2_green : R.color.v2_yellow));
        }

        if (tvUsagePerm != null) {
            boolean hasUsage = VehicleTelemetryService.hasUsageStatsPermission(this);
            tvUsagePerm.setText(hasUsage
                    ? R.string.settings_usage_perm_ok
                    : R.string.settings_usage_perm_missing);
            tvUsagePerm.setTextColor(getColor(hasUsage ? R.color.v2_green : R.color.v2_yellow));
        }

        File downloaded = new File(new File(getCacheDir(), "updates"), "update.apk");
        btnUpdateInstall.setVisibility(downloaded.exists() ? View.VISIBLE : View.GONE);

        // Rebuild app assignment rows
        settingsAppsGroup.removeAllViews();
        int[] glyphRes = {
                R.drawable.glyph_carplay, R.drawable.glyph_dsp, R.drawable.glyph_torque,
                R.drawable.glyph_nav, R.drawable.glyph_radio
        };
        int[] iconRes = {
                R.drawable.ic_carplay, R.drawable.ic_dsp, R.drawable.ic_torque,
                R.drawable.ic_nav, R.drawable.ic_radio
        };

        for (int i = 0; i < Slots.ALL.length; i++) {
            Slots.SlotDef def = Slots.ALL[i];
            if (i > 0) {
                View sep = new View(this);
                sep.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
                sep.setBackgroundColor(getColor(R.color.v2_sep));
                settingsAppsGroup.addView(sep);
            }

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.item_ripple_bg);
            row.setClickable(true);
            row.setFocusable(true);
            row.setMinimumHeight(dp(56));
            row.setPadding(dp(14), dp(8), dp(14), dp(8));

            FrameLayout iconBox = new FrameLayout(this);
            iconBox.setLayoutParams(new LinearLayout.LayoutParams(dp(28), dp(28)));
            iconBox.setBackgroundResource(glyphRes[i]);
            ImageView iv = new ImageView(this);
            iv.setLayoutParams(new FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER));
            iv.setImageResource(iconRes[i]);
            iv.setColorFilter(getColor(R.color.v2_text));
            iconBox.addView(iv);

            TextView tvTitle = new TextView(this);
            tvTitle.setText(def.titleRes);
            tvTitle.setTextColor(getColor(R.color.v2_text));
            tvTitle.setTextSize(15f);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(12);
            tvTitle.setLayoutParams(tlp);

            AppResolver.AppEntry resolved = AppResolver.resolve(this, def.key);
            TextView tvVal = new TextView(this);
            tvVal.setText(resolved != null ? resolved.label : getString(R.string.tile_unassigned));
            tvVal.setTextColor(getColor(resolved != null ? R.color.v2_text_sec : R.color.v2_yellow));
            tvVal.setTextSize(14f);
            tvVal.setSingleLine(true);
            tvVal.setEllipsize(TextUtils.TruncateAt.END);
            tvVal.setMaxWidth(dp(240));

            ImageView chev = new ImageView(this);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(18), dp(18));
            clp.leftMargin = dp(6);
            chev.setLayoutParams(clp);
            chev.setImageResource(R.drawable.ic_chevron_right);
            chev.setColorFilter(0xFF5A5A5E);

            row.addView(iconBox);
            row.addView(tvTitle);
            row.addView(tvVal);
            row.addView(chev);

            row.setOnClickListener(v -> AppPickerDialog.show(this, def.key, () -> {
                refreshDynamicLabels();
                refreshSettingsUi();
            }));
            settingsAppsGroup.addView(row);
        }
    }

    private void showUpdateSourceDialog() {
        EditText input = new EditText(this);
        input.setText(Prefs.getUpdateUrl(this));
        input.setHint(R.string.settings_update_dialog_hint);
        input.setTextColor(getColor(R.color.v2_text));
        input.setHintTextColor(getColor(R.color.v2_text_sec));
        input.setSingleLine(true);
        int p = dp(16);
        input.setPadding(p, p, p, p);

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.settings_update_dialog_title)
                .setMessage("Támogatott formátumok:\n• GitHub: felhasznalo/repo\n• version.json URL (https:// vagy http://)\n• Közvetlen .apk link")
                .setView(input)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    Prefs.setUpdateUrl(this, input.getText().toString().trim());
                    pendingUpdateInfo = null;
                    btnUpdateDownload.setVisibility(View.GONE);
                    refreshSettingsUi();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void startUpdateCheck() {
        String url = Prefs.getUpdateUrl(this);
        if (url.isEmpty()) {
            Toast.makeText(this, R.string.settings_update_no_url, Toast.LENGTH_LONG).show();
            showUpdateSourceDialog();
            return;
        }
        btnUpdateCheck.setEnabled(false);
        btnUpdateDownload.setVisibility(View.GONE);
        tvUpdateNotes.setVisibility(View.GONE);
        progressUpdate.setVisibility(View.VISIBLE);
        progressUpdate.setIndeterminate(true);
        tvUpdateStatus.setText(R.string.settings_update_checking);
        tvUpdateStatus.setTextColor(getColor(R.color.v2_accent));

        updateManager.checkForUpdate(url, new UpdateManager.CheckCallback() {
            @Override
            public void onResult(UpdateManager.UpdateInfo info) {
                btnUpdateCheck.setEnabled(true);
                progressUpdate.setVisibility(View.GONE);
                pendingUpdateInfo = info;

                if (info.isNewer) {
                    tvUpdateStatus.setText(getString(R.string.settings_update_found, info.versionName));
                    tvUpdateStatus.setTextColor(getColor(R.color.v2_green));
                    btnUpdateDownload.setVisibility(View.VISIBLE);
                    btnUpdateDownload.setText(UpdateManager.isDirectApkUrl(url)
                            ? R.string.settings_update_direct
                            : R.string.settings_update_download);
                } else {
                    tvUpdateStatus.setText(getString(R.string.settings_update_up_to_date,
                            UpdateManager.getCurrentVersionName(MainActivity.this)));
                    tvUpdateStatus.setTextColor(getColor(R.color.v2_text_sec));
                }

                if (info.notes != null && !info.notes.isEmpty()) {
                    tvUpdateNotes.setText(info.notes);
                    tvUpdateNotes.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onError(String message) {
                btnUpdateCheck.setEnabled(true);
                progressUpdate.setVisibility(View.GONE);
                tvUpdateStatus.setText(message);
                tvUpdateStatus.setTextColor(getColor(R.color.v2_red));
            }
        });
    }

    private void startUpdateDownload(String apkUrl) {
        btnUpdateCheck.setEnabled(false);
        btnUpdateDownload.setEnabled(false);
        progressUpdate.setVisibility(View.VISIBLE);
        progressUpdate.setIndeterminate(true);
        tvUpdateStatus.setText(R.string.settings_update_downloading);
        tvUpdateStatus.setTextColor(getColor(R.color.v2_accent));

        updateManager.downloadApk(apkUrl, new UpdateManager.DownloadCallback() {
            @Override
            public void onProgress(long downloaded, long total) {
                if (total > 0) {
                    progressUpdate.setIndeterminate(false);
                    int pct = (int) Math.min(100, (downloaded * 100L) / total);
                    progressUpdate.setProgress(pct);
                    tvUpdateStatus.setText(String.format(Locale.US,
                            "Letöltés: %d%% (%.1f / %.1f MB)",
                            pct, downloaded / 1048576.0, total / 1048576.0));
                } else {
                    progressUpdate.setIndeterminate(true);
                    tvUpdateStatus.setText(String.format(Locale.US,
                            "Letöltés: %.1f MB", downloaded / 1048576.0));
                }
            }

            @Override
            public void onComplete(File apkFile) {
                btnUpdateCheck.setEnabled(true);
                btnUpdateDownload.setEnabled(true);
                progressUpdate.setVisibility(View.GONE);
                btnUpdateInstall.setVisibility(View.VISIBLE);
                tvUpdateStatus.setText("Letöltés kész! Telepítő indítása…");
                tvUpdateStatus.setTextColor(getColor(R.color.v2_green));
                updateManager.promptInstall(MainActivity.this);
            }

            @Override
            public void onError(String message) {
                btnUpdateCheck.setEnabled(true);
                btnUpdateDownload.setEnabled(true);
                progressUpdate.setVisibility(View.GONE);
                tvUpdateStatus.setText(message);
                tvUpdateStatus.setTextColor(getColor(R.color.v2_red));
            }
        });
    }

    /* ===== General UI & Lifecycle ===== */
    public void refreshDynamicLabels() {
        AppResolver.AppEntry cp = AppResolver.resolve(this, Slots.CARPLAY);
        if (cp != null) {
            tvDashCarplaySub.setText(getString(R.string.carplay_sub_format, cp.label));
            tvDashCarplaySub.setTextColor(getColor(R.color.v2_text_sec));
        } else {
            tvDashCarplaySub.setText(R.string.carplay_sub_missing);
            tvDashCarplaySub.setTextColor(getColor(R.color.v2_yellow));
        }

        AppResolver.AppEntry dsp = AppResolver.resolve(this, Slots.DSP);
        tvTileDsp.setText(dsp != null ? dsp.label : getString(R.string.tile_dsp_title));

        tvTileTorque.setText(R.string.tile_diag_title);

        AppResolver.AppEntry nav = AppResolver.resolve(this, Slots.NAV);
        tvTileNav.setText(nav != null ? nav.label : getString(R.string.tile_nav_title));
    }

    private void updateClock() {
        Date now = new Date();
        tvDockClock.setText(timeFmt.format(now));
        tvDashDate.setText(dateFmt.format(now));
        boolean btOn = false;
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            btOn = (ba != null && ba.isEnabled());
        } catch (SecurityException ignored) {
        }
        ivDockBt.setTag(btOn);
        ivDockBt.setColorFilter(btOn ? ThemeManager.getPalette(this).accent : getColor(R.color.v2_text_sec));
    }

    private void maybeShowSplash() {
        if (splashShownThisProcess || !Prefs.isShowSplash(this) || splashOverlay == null) {
            return;
        }
        splashShownThisProcess = true;
        splashOverlay.setAlpha(0f);
        splashOverlay.setVisibility(View.VISIBLE);
        splashOverlay.animate()
                .alpha(1f)
                .setDuration(600L)
                .withEndAction(() -> handler.postDelayed(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    splashOverlay.animate()
                            .alpha(0f)
                            .setDuration(500L)
                            .withEndAction(() -> splashOverlay.setVisibility(View.GONE))
                            .start();
                }, 800L))
                .start();
    }

    public int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private void safeStart(Intent i) {
        try {
            VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
            if (svc != null) svc.notifyExternalAppLaunching(false);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.app_launch_error, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        FullscreenHelper.apply(this);
        AppResolver.invalidate();
        updateClock();
        refreshDynamicLabels();
        registerPackageReceiver();
        handler.removeCallbacks(clockTick);
        handler.postDelayed(clockTick, CLOCK_TICK_MS);
        applyScreenProportions();
        radioController.onResume();
        vehicleController.onResume();
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) {
            svc.onLauncherResumed();
            svc.setInAppAlertFallback(inAppAlertFallback);
            svc.addListener(telemetryListener);
            svc.resumeFromExternalObdApp();
            svc.setUiHighSpeed(activeScreen == SCREEN_HOME || activeScreen == SCREEN_VEHICLE || activeScreen == SCREEN_DIAG);
            headlightsOn = svc.isHeadlightsOn();
        } else {
            VehicleTelemetryService.ensureStarted(this);
            handler.postDelayed(() -> {
                VehicleTelemetryService late = VehicleTelemetryService.getInstance();
                if (late != null && !isDestroyed()) {
                    late.onLauncherResumed();
                    late.setInAppAlertFallback(inAppAlertFallback);
                    late.addListener(telemetryListener);
                    late.setUiHighSpeed(activeScreen == SCREEN_HOME || activeScreen == SCREEN_VEHICLE || activeScreen == SCREEN_DIAG);
                }
            }, 350L);
        }
        ThemeManager.applyToActivity(this, headlightsOn);

        if (activeScreen == SCREEN_SETTINGS) {
            refreshSettingsUi();
        }

        // Auto-resume OTA installation after user grants Unknown App Sources permission
        if (updateManager.consumePendingInstallOnResume()
                && getPackageManager().canRequestPackageInstalls()) {
            updateManager.promptInstall(this);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(clockTick);
        radioController.onPause();
        vehicleController.onPause();
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) {
            svc.setUiHighSpeed(false);
            svc.removeListener(telemetryListener);
        }
        unregisterPackageReceiver();
    }

    @Override
    protected void onStop() {
        super.onStop();
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) {
            svc.onLauncherStopped();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (radioController != null) {
            radioController.onDestroy();
        }
        if (vehicleController != null) {
            vehicleController.onDestroy();
        }
        if (diagController != null) {
            diagController.onDestroy();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == VehicleDataController.REQ_BT_CONNECT && vehicleController != null) {
            boolean anyGranted = false;
            for (int r : grantResults) {
                if (r == PackageManager.PERMISSION_GRANTED) {
                    anyGranted = true;
                    break;
                }
            }
            if (anyGranted) {
                vehicleController.onBluetoothPermissionGranted();
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            FullscreenHelper.apply(this);
        }
    }

    @Override
    public void onBackPressed() {
        if (activeScreen == SCREEN_DIAG) {
            showScreen(SCREEN_VEHICLE);
        } else if (activeScreen != SCREEN_HOME) {
            showScreen(SCREEN_HOME);
        }
        // On Dashboard: back button does nothing.
    }

    private void registerPackageReceiver() {
        if (pkgReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(packageReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(packageReceiver, filter);
        }
        pkgReceiverRegistered = true;
    }

    private void unregisterPackageReceiver() {
        if (!pkgReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(packageReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        pkgReceiverRegistered = false;
    }
}
