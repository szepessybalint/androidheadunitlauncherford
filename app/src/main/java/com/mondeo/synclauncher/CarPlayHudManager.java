package com.mondeo.synclauncher;

import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * 3-window touch-safe CarPlay Left-Sidebar HUD overlay manager (v3.3).
 *
 *  1) winHomeSlot : Upper red-circled empty slot inside CarPlay's left sidebar (⌂ SYNC -> Launcher).
 *  2) winDataSlot : Lower red-circled empty slot inside CarPlay's left sidebar (Oil/Coolant/Boost/Volts).
 *                   Short tap opens/closes Osztott nézet!
 *  3) winPanel    : Attached ONLY when expanded into Osztott nézet (right 43%) or Teljes ablak.
 *
 * Both sidebar slots support long-press (420 ms) millimeter drag fine-tuning directly over ZLink.
 * Automatically adapts between Daytime Frosted Light and Nighttime Frosted Dark CarPlay glass.
 */
public final class CarPlayHudManager {
    public interface HostCallbacks {
        void onModeChanged(String mode, boolean showing);
        void onResetPeaksRequested();
        void onReturnToLauncherRequested();
    }

    private static final long LONG_PRESS_MS = 420L;

    private final Context appContext;
    private final WindowManager windowManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final HostCallbacks callbacks;

    private boolean sidebarShowing = false;
    private boolean previewMode = false;
    private boolean headlightsOn = false;
    private String panelMode = Prefs.CP_HUD_PILL; // pill = panel closed, split, full

    // Window 1: Upper sidebar SYNC Home slot
    private View winHomeSlot = null;
    private WindowManager.LayoutParams lpHome = null;
    private ImageView ivHomeIcon;
    private TextView tvHomeTxt;

    // Window 2: Lower sidebar Live Data slot
    private View winDataSlot = null;
    private WindowManager.LayoutParams lpData = null;
    private ImageView ivSdOil, ivSdCool;
    private TextView tvSdOil, tvSdCool, tvSdBoost, tvSdVolt;
    private View sdSep, sdHandle;

    // Window 3: Expanded panel (Split or Full)
    private View winPanel = null;
    private WindowManager.LayoutParams lpPanel = null;
    private View modeSplit, modeFull;

    // Split views
    private TextView tvSpTitle, tvSpHp, tvSpKw, tvSpNm, tvSpNmPeak;
    private ProgressBar barSpHp, barSpNm;
    private TextView tvSpBoost, tvSpBoostPeak, tvSpRpm, tvSpRpmPeak;
    private TextView tvSpOil, tvSpOilSub, tvSpCool, tvSpCoolSub;
    private TextView tvSpRail, tvSp0100, tvSp80120;
    private View spBtnFull, spBtnClose, spFooter;
    private View[] spNeutralTiles;
    private View spOilTile, spCoolTile;

    // Full views
    private TextView tvFpTitle, tvFpStatus;
    private View fpDot, fpStatusPill, fpBtnSplit, fpBtnPill;
    private ArcGaugeView gaugeHp, gaugeNm, gaugeBoost;
    private TextView tvFpRpm, tvFpRpmSub, tvFpRail;
    private TextView tvFpOil, tvFpOilSub, tvFpCool, tvFpCoolSub;
    private TextView tvFp0100, tvFp0100Sub, tvFp80120, tvFp80120Sub;
    private View[] fpNeutralCards;
    private View fpOilCard, fpCoolCard;

    private VehicleTelemetryService.Snapshot lastSnap = new VehicleTelemetryService.Snapshot();

    public CarPlayHudManager(Context context, HostCallbacks callbacks) {
        this.appContext = context.getApplicationContext();
        this.windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
        this.callbacks = callbacks;
    }

    public boolean isShowing() {
        return sidebarShowing;
    }

    public boolean isPreviewMode() {
        return previewMode && sidebarShowing;
    }

    public boolean isExpandedShowing() {
        return winPanel != null && (Prefs.CP_HUD_SPLIT.equals(panelMode) || Prefs.CP_HUD_FULL.equals(panelMode));
    }

    public void setHeadlightsOn(boolean on) {
        this.headlightsOn = on;
        mainHandler.post(this::applyDayNightStyle);
    }

    public void refreshTheme() {
        mainHandler.post(this::applyDayNightStyle);
    }

    public void showSidebar(boolean asPreview, String initialPanelMode) {
        mainHandler.post(() -> {
            if (!OverlayAlertManager.canDrawOverlays(appContext) || windowManager == null) {
                return;
            }
            this.previewMode = asPreview;
            try {
                if (!sidebarShowing) {
                    attachSidebarSlots();
                    sidebarShowing = true;
                } else {
                    applySlotPositions();
                }
                if (Prefs.CP_HUD_SPLIT.equals(initialPanelMode) || Prefs.CP_HUD_FULL.equals(initialPanelMode)) {
                    openPanelInternal(initialPanelMode);
                } else {
                    closePanelInternal();
                }
                applyDayNightStyle();
                updateSnapshotInternal(lastSnap);
                if (callbacks != null) callbacks.onModeChanged(panelMode, true);
            } catch (RuntimeException e) {
                hideAllInternal();
            }
        });
    }

    public void hide() {
        mainHandler.post(this::hideAllInternal);
    }

    public void destroy() {
        mainHandler.post(this::hideAllInternal);
    }

    public void resetPositions() {
        Prefs.resetCarplaySlotPositions(appContext);
        mainHandler.post(this::applySlotPositions);
    }

    public void updateSnapshot(VehicleTelemetryService.Snapshot s) {
        this.lastSnap = s;
        if (!sidebarShowing) return;
        mainHandler.post(() -> {
            if (sidebarShowing) updateSnapshotInternal(s);
        });
    }

    private void hideAllInternal() {
        closePanelInternal();
        removeViewSafe(winHomeSlot);
        removeViewSafe(winDataSlot);
        winHomeSlot = null;
        lpHome = null;
        winDataSlot = null;
        lpData = null;
        sidebarShowing = false;
        previewMode = false;
        panelMode = Prefs.CP_HUD_PILL;
        if (callbacks != null) callbacks.onModeChanged(panelMode, false);
    }

    private void attachSidebarSlots() {
        LayoutInflater inf = LayoutInflater.from(appContext);

        // Window 1: Upper sidebar SYNC Home button
        winHomeSlot = inf.inflate(R.layout.overlay_cp_slot_home, null, false);
        ivHomeIcon = winHomeSlot.findViewById(R.id.cp_slot_home_icon);
        tvHomeTxt = winHomeSlot.findViewById(R.id.cp_slot_home_txt);

        lpHome = createBaseParams(dp(58), dp(36));
        lpHome.gravity = Gravity.TOP | Gravity.START;
        applyHomeDefaultOrSaved(lpHome);
        windowManager.addView(winHomeSlot, lpHome);
        attachLongPressDrag(winHomeSlot, lpHome, true, this::returnToLauncher);

        // Window 2: Lower sidebar Live Data stack
        winDataSlot = inf.inflate(R.layout.overlay_cp_slot_data, null, false);
        ivSdOil = winDataSlot.findViewById(R.id.cp_sd_oil_ico);
        tvSdOil = winDataSlot.findViewById(R.id.cp_sd_oil);
        ivSdCool = winDataSlot.findViewById(R.id.cp_sd_cool_ico);
        tvSdCool = winDataSlot.findViewById(R.id.cp_sd_cool);
        sdSep = winDataSlot.findViewById(R.id.cp_sd_sep);
        tvSdBoost = winDataSlot.findViewById(R.id.cp_sd_boost);
        tvSdVolt = winDataSlot.findViewById(R.id.cp_sd_volt);
        sdHandle = winDataSlot.findViewById(R.id.cp_sd_handle);

        lpData = createBaseParams(dp(62), WindowManager.LayoutParams.WRAP_CONTENT);
        lpData.gravity = Gravity.TOP | Gravity.START;
        applyDataDefaultOrSaved(lpData);
        windowManager.addView(winDataSlot, lpData);
        attachLongPressDrag(winDataSlot, lpData, false, () -> {
            if (Prefs.CP_HUD_PILL.equals(panelMode)) {
                openPanelInternal(Prefs.CP_HUD_SPLIT);
            } else {
                if (previewMode) hideAllInternal();
                else closePanelInternal();
            }
        });
    }

    private void openPanelInternal(String mode) {
        panelMode = mode;
        if (winPanel == null) {
            inflatePanel();
        }
        configurePanelParams(lpPanel, mode);
        try {
            windowManager.updateViewLayout(winPanel, lpPanel);
        } catch (RuntimeException ignored) {
        }
        if (modeSplit != null) modeSplit.setVisibility(Prefs.CP_HUD_SPLIT.equals(mode) ? View.VISIBLE : View.GONE);
        if (modeFull != null) modeFull.setVisibility(Prefs.CP_HUD_FULL.equals(mode) ? View.VISIBLE : View.GONE);
        applyDayNightStyle();
        updateSnapshotInternal(lastSnap);
        if (callbacks != null) callbacks.onModeChanged(panelMode, true);
    }

    private void closePanelInternal() {
        removeViewSafe(winPanel);
        winPanel = null;
        lpPanel = null;
        modeSplit = null;
        modeFull = null;
        panelMode = Prefs.CP_HUD_PILL;
        if (sidebarShowing) {
            applyDayNightStyle();
        }
        if (callbacks != null) callbacks.onModeChanged(panelMode, sidebarShowing);
    }

    private void inflatePanel() {
        LayoutInflater inf = LayoutInflater.from(appContext);
        winPanel = inf.inflate(R.layout.overlay_carplay_hud, null, false);
        modeSplit = winPanel.findViewById(R.id.cp_mode_split);
        modeFull = winPanel.findViewById(R.id.cp_mode_full);

        // Split bindings
        tvSpTitle = winPanel.findViewById(R.id.cp_sp_title);
        spBtnFull = winPanel.findViewById(R.id.cp_split_to_full);
        spBtnClose = winPanel.findViewById(R.id.cp_split_close);
        spFooter = winPanel.findViewById(R.id.cp_sp_footer);
        tvSpHp = winPanel.findViewById(R.id.cp_sp_hp);
        tvSpKw = winPanel.findViewById(R.id.cp_sp_kw);
        barSpHp = winPanel.findViewById(R.id.cp_sp_hp_bar);
        tvSpNm = winPanel.findViewById(R.id.cp_sp_nm);
        tvSpNmPeak = winPanel.findViewById(R.id.cp_sp_nm_peak);
        barSpNm = winPanel.findViewById(R.id.cp_sp_nm_bar);
        tvSpBoost = winPanel.findViewById(R.id.cp_sp_boost);
        tvSpBoostPeak = winPanel.findViewById(R.id.cp_sp_boost_peak);
        tvSpRpm = winPanel.findViewById(R.id.cp_sp_rpm);
        tvSpRpmPeak = winPanel.findViewById(R.id.cp_sp_rpm_peak);
        tvSpOil = winPanel.findViewById(R.id.cp_sp_oil);
        tvSpOilSub = winPanel.findViewById(R.id.cp_sp_oil_sub);
        tvSpCool = winPanel.findViewById(R.id.cp_sp_cool);
        tvSpCoolSub = winPanel.findViewById(R.id.cp_sp_cool_sub);
        tvSpRail = winPanel.findViewById(R.id.cp_sp_rail);
        tvSp0100 = winPanel.findViewById(R.id.cp_sp_0100);
        tvSp80120 = winPanel.findViewById(R.id.cp_sp_80120);
        spOilTile = winPanel.findViewById(R.id.cp_sp_tile_oil);
        spCoolTile = winPanel.findViewById(R.id.cp_sp_tile_cool);
        spNeutralTiles = new View[]{
                winPanel.findViewById(R.id.cp_sp_tile_hp),
                winPanel.findViewById(R.id.cp_sp_tile_nm),
                winPanel.findViewById(R.id.cp_sp_tile_boost),
                winPanel.findViewById(R.id.cp_sp_tile_rpm),
                spFooter
        };

        spBtnFull.setOnClickListener(v -> openPanelInternal(Prefs.CP_HUD_FULL));
        winPanel.findViewById(R.id.cp_split_home).setOnClickListener(v -> returnToLauncher());
        spBtnClose.setOnClickListener(v -> {
            if (previewMode) hideAllInternal();
            else closePanelInternal();
        });
        spFooter.setOnClickListener(v -> {
            if (callbacks != null) callbacks.onResetPeaksRequested();
            Toast.makeText(appContext, "Csúcsértékek és sprintidők nullázva", Toast.LENGTH_SHORT).show();
        });

        // Full bindings
        tvFpTitle = winPanel.findViewById(R.id.cp_fp_title);
        fpDot = winPanel.findViewById(R.id.cp_fp_dot);
        fpStatusPill = winPanel.findViewById(R.id.cp_fp_status_pill);
        tvFpStatus = winPanel.findViewById(R.id.cp_fp_status);
        fpBtnSplit = winPanel.findViewById(R.id.cp_full_to_split);
        fpBtnPill = winPanel.findViewById(R.id.cp_full_to_pill);
        gaugeHp = winPanel.findViewById(R.id.cp_gauge_hp);
        gaugeNm = winPanel.findViewById(R.id.cp_gauge_nm);
        gaugeBoost = winPanel.findViewById(R.id.cp_gauge_boost);
        tvFpRpm = winPanel.findViewById(R.id.cp_fp_rpm);
        tvFpRpmSub = winPanel.findViewById(R.id.cp_fp_rpm_sub);
        tvFpRail = winPanel.findViewById(R.id.cp_fp_rail);
        tvFpOil = winPanel.findViewById(R.id.cp_fp_oil);
        tvFpOilSub = winPanel.findViewById(R.id.cp_fp_oil_sub);
        tvFpCool = winPanel.findViewById(R.id.cp_fp_cool);
        tvFpCoolSub = winPanel.findViewById(R.id.cp_fp_cool_sub);
        tvFp0100 = winPanel.findViewById(R.id.cp_fp_0100);
        tvFp0100Sub = winPanel.findViewById(R.id.cp_fp_0100_sub);
        tvFp80120 = winPanel.findViewById(R.id.cp_fp_80120);
        tvFp80120Sub = winPanel.findViewById(R.id.cp_fp_80120_sub);
        fpOilCard = winPanel.findViewById(R.id.cp_fp_card_oil);
        fpCoolCard = winPanel.findViewById(R.id.cp_fp_card_cool);
        fpNeutralCards = new View[]{
                winPanel.findViewById(R.id.cp_fp_card_hp),
                winPanel.findViewById(R.id.cp_fp_card_nm),
                winPanel.findViewById(R.id.cp_fp_card_boost),
                winPanel.findViewById(R.id.cp_fp_card_rpm),
                winPanel.findViewById(R.id.cp_fp_card_rail),
                winPanel.findViewById(R.id.cp_fp_card_0100),
                winPanel.findViewById(R.id.cp_fp_card_80120)
        };

        int accent = ThemeManager.getPalette(appContext).accent;
        gaugeHp.configure("TELJESÍTMÉNY", "LE", 0f, 200f, false, 0, ArcGaugeView.STYLE_RPM, 175f, false);
        gaugeHp.setAccentColor(accent);
        gaugeNm.configure("FORGATÓNYOMATÉK", "Nm", 0f, 450f, false, 0, ArcGaugeView.STYLE_TORQUE, 420f, false);
        gaugeBoost.configure("TURBÓNYOMÁS", "bar", -0.8f, 2.0f, true, 2, ArcGaugeView.STYLE_BOOST, 1.55f, true);

        fpBtnSplit.setOnClickListener(v -> openPanelInternal(Prefs.CP_HUD_SPLIT));
        fpBtnPill.setOnClickListener(v -> {
            if (previewMode) hideAllInternal();
            else closePanelInternal();
        });
        winPanel.findViewById(R.id.cp_full_home).setOnClickListener(v -> returnToLauncher());

        View.OnClickListener resetClick = v -> {
            if (callbacks != null) callbacks.onResetPeaksRequested();
            Toast.makeText(appContext, "Csúcsértékek és sprintidők nullázva", Toast.LENGTH_SHORT).show();
        };
        for (int id : new int[]{R.id.cp_fp_card_hp, R.id.cp_fp_card_nm, R.id.cp_fp_card_boost,
                R.id.cp_fp_card_0100, R.id.cp_fp_card_80120}) {
            winPanel.findViewById(id).setOnClickListener(resetClick);
        }

        lpPanel = createBaseParams(dp(400), dp(400));
        configurePanelParams(lpPanel, panelMode);
        windowManager.addView(winPanel, lpPanel);
    }

    private void configurePanelParams(WindowManager.LayoutParams lp, String mode) {
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        int screenW = Math.max(dm.widthPixels, dm.heightPixels);
        int screenH = Math.min(dm.widthPixels, dm.heightPixels);

        if (Prefs.CP_HUD_FULL.equals(mode)) {
            lp.width = Math.max(dp(460), screenW - dp(92)); // Leaves CarPlay's left sidebar + slots visible!
            lp.height = Math.max(dp(340), screenH - dp(20));
            lp.gravity = Gravity.CENTER_VERTICAL | Gravity.END;
            lp.x = dp(10);
            lp.y = 0;
        } else {
            lp.width = Math.max(dp(320), Math.min(dp(500), Math.round(screenW * 0.43f)));
            lp.height = Math.max(dp(340), screenH - dp(24));
            lp.gravity = Gravity.CENTER_VERTICAL | Gravity.END;
            lp.x = dp(12);
            lp.y = 0;
        }
    }

    private void applySlotPositions() {
        if (winHomeSlot != null && lpHome != null) {
            applyHomeDefaultOrSaved(lpHome);
            try { windowManager.updateViewLayout(winHomeSlot, lpHome); } catch (RuntimeException ignored) {}
        }
        if (winDataSlot != null && lpData != null) {
            applyDataDefaultOrSaved(lpData);
            try { windowManager.updateViewLayout(winDataSlot, lpData); } catch (RuntimeException ignored) {}
        }
    }

    private void applyHomeDefaultOrSaved(WindowManager.LayoutParams lp) {
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        int screenH = Math.min(dm.widthPixels, dm.heightPixels);
        int sx = Prefs.getCarplayHomeX(appContext);
        int sy = Prefs.getCarplayHomeY(appContext);
        lp.x = sx >= 0 ? sx : dp(10);
        lp.y = sy >= 0 ? sy : Math.round(screenH * 0.125f);
    }

    private void applyDataDefaultOrSaved(WindowManager.LayoutParams lp) {
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        int screenH = Math.min(dm.widthPixels, dm.heightPixels);
        int sx = Prefs.getCarplayDataX(appContext);
        int sy = Prefs.getCarplayDataY(appContext);
        lp.x = sx >= 0 ? sx : dp(8);
        lp.y = sy >= 0 ? sy : Math.round(screenH * 0.615f);
    }

    private void attachLongPressDrag(View view, WindowManager.LayoutParams lp,
                                     boolean isHomeSlot, Runnable onShortTap) {
        final float[] downRawX = new float[1];
        final float[] downRawY = new float[1];
        final int[] origX = new int[1];
        final int[] origY = new int[1];
        final boolean[] dragging = new boolean[1];
        final boolean[] longFired = new boolean[1];

        final Runnable enterDrag = () -> {
            longFired[0] = true;
            dragging[0] = true;
            view.setAlpha(0.82f);
            view.setScaleX(1.06f);
            view.setScaleY(1.06f);
            Toast.makeText(appContext, "Húzd a kívánt helyre, majd engedd el!", Toast.LENGTH_SHORT).show();
        };

        view.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX[0] = ev.getRawX();
                    downRawY[0] = ev.getRawY();
                    origX[0] = lp.x;
                    origY[0] = lp.y;
                    dragging[0] = false;
                    longFired[0] = false;
                    mainHandler.postDelayed(enterDrag, LONG_PRESS_MS);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = Math.round(ev.getRawX() - downRawX[0]);
                    int dy = Math.round(ev.getRawY() - downRawY[0]);
                    if (!dragging[0] && (Math.abs(dx) > dp(10) || Math.abs(dy) > dp(10))) {
                        mainHandler.removeCallbacks(enterDrag);
                    }
                    if (dragging[0]) {
                        int maxH = Math.max(dp(120),
                                Math.min(appContext.getResources().getDisplayMetrics().widthPixels,
                                        appContext.getResources().getDisplayMetrics().heightPixels) - dp(54));
                        lp.x = Math.max(0, Math.min(dp(56), origX[0] + dx));
                        lp.y = Math.max(dp(8), Math.min(maxH, origY[0] + dy));
                        try { windowManager.updateViewLayout(view, lp); } catch (RuntimeException ignored) {}
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mainHandler.removeCallbacks(enterDrag);
                    if (dragging[0]) {
                        dragging[0] = false;
                        view.setAlpha(1.0f);
                        view.setScaleX(1.0f);
                        view.setScaleY(1.0f);
                        if (isHomeSlot) {
                            Prefs.setCarplayHomePos(appContext, lp.x, lp.y);
                        } else {
                            Prefs.setCarplayDataPos(appContext, lp.x, lp.y);
                        }
                    } else if (ev.getActionMasked() == MotionEvent.ACTION_UP && !longFired[0]) {
                        int dx = Math.round(ev.getRawX() - downRawX[0]);
                        int dy = Math.round(ev.getRawY() - downRawY[0]);
                        if (Math.abs(dx) <= dp(12) && Math.abs(dy) <= dp(12)) {
                            onShortTap.run();
                        }
                    }
                    return true;
                default:
                    return false;
            }
        });
    }

    private boolean isLightThemeActive() {
        String pref = Prefs.getCarplayHudTheme(appContext);
        if (Prefs.CP_THEME_LIGHT.equals(pref)) return true;
        if (Prefs.CP_THEME_DARK.equals(pref)) return false;
        // Auto (fény): daytime (headlights OFF) = Light CarPlay glass, night (headlights ON) = Dark
        return !headlightsOn;
    }

    private void applyDayNightStyle() {
        boolean light = isLightThemeActive();
        boolean expanded = isExpandedShowing();
        int accent = ThemeManager.getPalette(appContext).accent;

        // 1) Upper sidebar SYNC button
        if (winHomeSlot != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(11));
            bg.setColor(light ? 0xD92563EB : 0x523D8BFD);
            bg.setStroke(dp(1), light ? 0xCC1D4ED8 : 0x9960A5FA);
            winHomeSlot.setBackground(bg);
            if (ivHomeIcon != null) ivHomeIcon.setColorFilter(0xFFFFFFFF);
            if (tvHomeTxt != null) tvHomeTxt.setTextColor(light ? 0xFFFFFFFF : 0xFFDBEAFE);
        }

        // 2) Lower sidebar Live Data stack
        if (winDataSlot != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(13));
            bg.setColor(light ? 0xE8F3F5F8 : 0xE60C1018);
            int strokeColor = expanded ? accent : (light ? 0x33000000 : 0x33FFFFFF);
            bg.setStroke(dp(expanded ? 2 : 1), strokeColor);
            winDataSlot.setBackground(bg);
            if (sdSep != null) sdSep.setBackgroundColor(light ? 0x22000000 : 0x24FFFFFF);
            if (sdHandle != null) sdHandle.setBackgroundColor(expanded ? accent : (light ? 0x55000000 : 0x55FFFFFF));
            if (ivSdOil != null) ivSdOil.setColorFilter(light ? 0xFFD97706 : 0xFFFFB340);
            if (ivSdCool != null) ivSdCool.setColorFilter(light ? 0xFF0284C7 : 0xFF38BDF8);
        }

        // 3) Expanded Split & Full Panels
        int panelBg = light ? 0xF0EEF2F6 : 0xEB0E1219;
        int panelStroke = light ? 0x22000000 : 0x26FFFFFF;
        int tileBg = light ? 0xFFFFFFFF : 0xFF151920;
        int tileStroke = light ? 0x18000000 : 0x18FFFFFF;
        int oilBg = light ? 0xFFFFF7E6 : 0xFF1B1812;
        int oilStroke = light ? 0x55D97706 : 0x45FFB340;
        int coolBg = light ? 0xFFE6F6FF : 0xFF101922;
        int coolStroke = light ? 0x550284C7 : 0x4538BDF8;
        int textMain = light ? 0xFF111827 : 0xFFFFFFFF;
        int pillBg = light ? 0x14000000 : 0xFF23272E;

        if (modeSplit != null) {
            setCardBg(modeSplit, panelBg, 20, panelStroke);
            if (tvSpTitle != null) tvSpTitle.setTextColor(textMain);
            setCardBg(spBtnFull, pillBg, 99, tileStroke);
            setCardBg(spBtnClose, pillBg, 99, tileStroke);
            if (spBtnFull instanceof TextView) ((TextView) spBtnFull).setTextColor(textMain);
            if (spBtnClose instanceof TextView) ((TextView) spBtnClose).setTextColor(textMain);
            if (spNeutralTiles != null) {
                for (View v : spNeutralTiles) setCardBg(v, tileBg, 14, tileStroke);
            }
            setCardBg(spOilTile, oilBg, 14, oilStroke);
            setCardBg(spCoolTile, coolBg, 14, coolStroke);
            for (TextView tv : new TextView[]{tvSpHp, tvSpNm, tvSpBoost, tvSpRpm, tvSpRail}) {
                if (tv != null) tv.setTextColor(textMain);
            }
        }

        if (modeFull != null) {
            setCardBg(modeFull, panelBg, 20, panelStroke);
            if (tvFpTitle != null) tvFpTitle.setTextColor(textMain);
            if (tvFpStatus != null) tvFpStatus.setTextColor(textMain);
            setCardBg(fpStatusPill, pillBg, 99, tileStroke);
            setCardBg(fpBtnSplit, pillBg, 99, tileStroke);
            setCardBg(fpBtnPill, pillBg, 99, tileStroke);
            if (fpBtnSplit instanceof TextView) ((TextView) fpBtnSplit).setTextColor(textMain);
            if (fpBtnPill instanceof TextView) ((TextView) fpBtnPill).setTextColor(textMain);
            if (fpNeutralCards != null) {
                for (View v : fpNeutralCards) setCardBg(v, tileBg, 16, tileStroke);
            }
            setCardBg(fpOilCard, oilBg, 14, oilStroke);
            setCardBg(fpCoolCard, coolBg, 14, coolStroke);
            if (tvFpRpm != null) tvFpRpm.setTextColor(textMain);
            if (tvFpRail != null) tvFpRail.setTextColor(textMain);
            if (gaugeHp != null) gaugeHp.setLightMode(light);
            if (gaugeNm != null) gaugeNm.setLightMode(light);
            if (gaugeBoost != null) gaugeBoost.setLightMode(light);
        }
    }

    private void updateSnapshotInternal(VehicleTelemetryService.Snapshot s) {
        boolean light = isLightThemeActive();
        int oilColor = light ? 0xFFD97706 : 0xFFFFC058;
        int coolColor = light ? 0xFF0284C7 : 0xFF56CCF2;
        int mainColor = light ? 0xFF111827 : 0xFFFFFFFF;
        int greenColor = light ? 0xFF16A34A : 0xFF30D158;
        int redColor = 0xFFFF453A;

        // Lower sidebar Live Data slot (always visible over ZLink)
        if (winDataSlot != null) {
            tvSdOil.setText(Float.isNaN(s.oilTempC) ? "—°" : (Math.round(s.oilTempC) + "°"));
            tvSdOil.setTextColor(!Float.isNaN(s.oilTempC) && s.oilTempC > 120f ? redColor : oilColor);

            tvSdCool.setText(Float.isNaN(s.coolantTempC) ? "—°" : (Math.round(s.coolantTempC) + "°"));
            tvSdCool.setTextColor(!Float.isNaN(s.coolantTempC) && s.coolantTempC > 105f ? redColor : coolColor);

            tvSdBoost.setText(Float.isNaN(s.boostBar) ? "— b"
                    : (Math.abs(s.boostBar) < 0.02f ? "0.0b"
                    : String.format(Locale.US, "%+.1fb", s.boostBar)));
            tvSdBoost.setTextColor(mainColor);

            if (Float.isNaN(s.volts)) {
                tvSdVolt.setText("—V");
                tvSdVolt.setTextColor(light ? 0xFF6B7280 : 0xFF8E8E93);
            } else {
                tvSdVolt.setText(String.format(Locale.US, "%.1fV", s.volts));
                tvSdVolt.setTextColor(s.volts >= 13.3f ? greenColor : (s.volts >= 12.0f ? mainColor : redColor));
            }
        }

        // Split panel
        if (winPanel != null && Prefs.CP_HUD_SPLIT.equals(panelMode)) {
            int hp = Float.isNaN(s.powerHp) ? 0 : Math.round(s.powerHp);
            int kw = Float.isNaN(s.powerKw) ? 0 : Math.round(s.powerKw);
            tvSpHp.setText(Float.isNaN(s.powerHp) ? "—" : String.valueOf(hp));
            tvSpKw.setText(Float.isNaN(s.powerKw) ? "— kW"
                    : (kw + " kW" + (Float.isNaN(s.peakPowerHp) ? "" : (" • max: " + Math.round(s.peakPowerHp) + " LE"))));
            barSpHp.setProgress(Math.max(0, Math.min(200, hp)));

            int nm = Float.isNaN(s.torqueNm) ? 0 : Math.round(s.torqueNm);
            tvSpNm.setText(Float.isNaN(s.torqueNm) ? "—" : String.valueOf(nm));
            tvSpNmPeak.setText(Float.isNaN(s.peakTorqueNm) ? "max: — Nm"
                    : ("max: " + Math.round(s.peakTorqueNm) + " Nm"));
            barSpNm.setProgress(Math.max(0, Math.min(440, nm)));

            tvSpBoost.setText(Float.isNaN(s.boostBar) ? "—"
                    : (Math.abs(s.boostBar) < 0.015f ? "0.00" : String.format(Locale.US, "%+.2f", s.boostBar)));
            tvSpBoostPeak.setText(Float.isNaN(s.peakBoostBar) ? "max: —"
                    : String.format(Locale.US, "max: %+.2f bar", s.peakBoostBar));

            tvSpRpm.setText(Float.isNaN(s.rpm) ? "—" : String.valueOf(Math.round(s.rpm / 10f) * 10));
            tvSpRpmPeak.setText(Float.isNaN(s.peakRpm) ? "max: —"
                    : String.format(Locale.US, "max: %d rpm", Math.round(s.peakRpm / 10f) * 10));

            tvSpOil.setText(Float.isNaN(s.oilTempC) ? "—" : String.valueOf(Math.round(s.oilTempC)));
            tvSpOil.setTextColor(!Float.isNaN(s.oilTempC) && s.oilTempC > 120f ? redColor : oilColor);
            tvSpOilSub.setText(Float.isNaN(s.oilTempC) ? "OBD2" : (s.oilTempC < 65f ? "Hideg" : (s.oilTempC <= 120f ? "Üzemi hőfok" : "Forró!")));

            tvSpCool.setText(Float.isNaN(s.coolantTempC) ? "—" : String.valueOf(Math.round(s.coolantTempC)));
            tvSpCool.setTextColor(!Float.isNaN(s.coolantTempC) && s.coolantTempC > 105f ? redColor : coolColor);
            tvSpCoolSub.setText(Float.isNaN(s.coolantTempC) ? "OBD2" : (s.coolantTempC < 65f ? "Melegedés" : (s.coolantTempC <= 105f ? "Optimális" : "Forró!")));

            tvSpRail.setText(Float.isNaN(s.railPressureBar) ? "— bar" : (Math.round(s.railPressureBar) + " bar"));
            tvSp0100.setText(s.zeroToHundredRunning ? "Mérés…"
                    : (Float.isNaN(s.zeroToHundredSec) ? "—" : String.format(Locale.US, "%.1f mp", s.zeroToHundredSec)));
            tvSp80120.setText(s.eightyToOneTwentyRunning ? "Mérés…"
                    : (Float.isNaN(s.eightyToOneTwentySec) ? "—" : String.format(Locale.US, "%.1f mp", s.eightyToOneTwentySec)));
        }

        // Full panel
        if (winPanel != null && Prefs.CP_HUD_FULL.equals(panelMode)) {
            int dotRes = s.isDemo ? R.drawable.v2_dot_blue
                    : ((s.elmConnected && s.ecuAwake) ? R.drawable.v2_dot_green : R.drawable.v2_dot_amber);
            if (fpDot != null) fpDot.setBackgroundResource(dotRes);
            String hzStr = s.sampleHz >= 1.0f ? String.format(Locale.US, "%.0f Hz", s.sampleHz) : (s.isDemo ? "Demó" : "OBD2");
            String vStr = Float.isNaN(s.volts) ? "— V" : String.format(Locale.US, "%.1f V", s.volts);
            if (tvFpStatus != null) tvFpStatus.setText(hzStr + " • " + vStr);

            if (gaugeHp != null) {
                gaugeHp.setValue(s.powerHp);
                String kwPart = Float.isNaN(s.powerKw) ? "— kW" : (Math.round(s.powerKw) + " kW");
                String peakPart = Float.isNaN(s.peakPowerHp) ? "" : ("csúcs: " + Math.round(s.peakPowerHp) + " LE  •  ");
                gaugeHp.setSubText(peakPart + kwPart);
            }
            if (gaugeNm != null) {
                gaugeNm.setValue(s.torqueNm);
                gaugeNm.setSubText(Float.isNaN(s.peakTorqueNm) ? "érintés: nullázás"
                        : ("csúcs: " + Math.round(s.peakTorqueNm) + " Nm"));
            }
            if (gaugeBoost != null) {
                gaugeBoost.setValue(s.boostBar);
                gaugeBoost.setSubText(Float.isNaN(s.peakBoostBar) ? "érintés: nullázás"
                        : String.format(Locale.US, "csúcs: %+.2f bar", s.peakBoostBar));
            }

            tvFpRpm.setText(Float.isNaN(s.rpm) ? "—" : String.valueOf(Math.round(s.rpm / 10f) * 10));
            tvFpRpmSub.setText(Float.isNaN(s.peakRpm) ? "rpm"
                    : ("max: " + (Math.round(s.peakRpm / 10f) * 10) + " rpm"));
            tvFpRail.setText(Float.isNaN(s.railPressureBar) ? "—" : String.valueOf(Math.round(s.railPressureBar)));

            tvFpOil.setText(Float.isNaN(s.oilTempC) ? "—" : String.valueOf(Math.round(s.oilTempC)));
            tvFpOil.setTextColor(!Float.isNaN(s.oilTempC) && s.oilTempC > 120f ? redColor : oilColor);
            tvFpOilSub.setText(Float.isNaN(s.oilTempC) ? "°C" : (s.oilTempC < 65f ? "°C • Hideg" : "°C • Üzemi"));

            tvFpCool.setText(Float.isNaN(s.coolantTempC) ? "—" : String.valueOf(Math.round(s.coolantTempC)));
            tvFpCool.setTextColor(!Float.isNaN(s.coolantTempC) && s.coolantTempC > 105f ? redColor : coolColor);
            tvFpCoolSub.setText(Float.isNaN(s.coolantTempC) ? "°C" : (s.coolantTempC < 65f ? "°C • Hideg" : "°C • Optimális"));

            tvFp0100.setText(s.zeroToHundredRunning ? "…"
                    : (Float.isNaN(s.zeroToHundredSec) ? "—" : String.format(Locale.US, "%.1f", s.zeroToHundredSec)));
            tvFp0100Sub.setText(s.zeroToHundredRunning ? "Mérés…" : "mp • Auto rajt");

            tvFp80120.setText(s.eightyToOneTwentyRunning ? "…"
                    : (Float.isNaN(s.eightyToOneTwentySec) ? "—" : String.format(Locale.US, "%.1f", s.eightyToOneTwentySec)));
            tvFp80120Sub.setText(s.eightyToOneTwentyRunning ? "Mérés…" : "mp • Rugalmasság");
        }
    }

    private void returnToLauncher() {
        hideAllInternal();
        if (callbacks != null) {
            callbacks.onReturnToLauncherRequested();
        } else {
            Intent home = new Intent(appContext, MainActivity.class);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            appContext.startActivity(home);
        }
    }

    private void setCardBg(View v, int fillColor, int radiusDp, int strokeColor) {
        if (v == null) return;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(dp(1), strokeColor);
        v.setBackground(gd);
    }

    private WindowManager.LayoutParams createBaseParams(int w, int h) {
        return new WindowManager.LayoutParams(
                w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
    }

    private void removeViewSafe(View v) {
        if (v != null && windowManager != null) {
            try { windowManager.removeView(v); } catch (RuntimeException ignored) {}
        }
    }

    private int dp(int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, appContext.getResources().getDisplayMetrics()));
    }
}
