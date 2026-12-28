package com.mondeo.synclauncher;

import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Floating "Mondeo Teljesítmény" overlay app drawn over ZLink / CarPlay via
 * TYPE_APPLICATION_OVERLAY (v3.2). Supports 3 touch-safe modes:
 *  - pill  : compact top-right floating dock (draggable vertically)
 *  - split : right 43% translucent performance panel alongside Waze/Spotify
 *  - full  : full CarPlay-canvas performance monitor leaving iOS left sidebar visible
 */
public final class CarPlayHudManager {
    public interface HostCallbacks {
        void onModeChanged(String mode, boolean showing);
        void onResetPeaksRequested();
        void onReturnToLauncherRequested();
    }

    private final Context appContext;
    private final WindowManager windowManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final HostCallbacks callbacks;

    private View rootView = null;
    private WindowManager.LayoutParams layoutParams = null;
    private String currentMode = Prefs.CP_HUD_PILL;
    private boolean showing = false;
    private boolean previewMode = false;

    // Mode containers
    private View modePill;
    private View modeSplit;
    private View modeFull;

    // Pill views
    private TextView tvPillOil, tvPillCool, tvPillBoost;

    // Split views
    private TextView tvSpHp, tvSpKw, tvSpNm, tvSpNmPeak;
    private ProgressBar barSpHp, barSpNm;
    private TextView tvSpBoost, tvSpBoostPeak, tvSpRpm, tvSpRpmPeak;
    private TextView tvSpOil, tvSpOilSub, tvSpCool, tvSpCoolSub;
    private TextView tvSpRail, tvSp0100, tvSp80120;

    // Full views
    private View fpDot;
    private TextView tvFpStatus;
    private ArcGaugeView gaugeHp, gaugeNm, gaugeBoost;
    private TextView tvFpRpm, tvFpRpmSub, tvFpRail;
    private TextView tvFpOil, tvFpOilSub, tvFpCool, tvFpCoolSub;
    private TextView tvFp0100, tvFp0100Sub, tvFp80120, tvFp80120Sub;

    private VehicleTelemetryService.Snapshot lastSnap = new VehicleTelemetryService.Snapshot();

    public CarPlayHudManager(Context context, HostCallbacks callbacks) {
        this.appContext = context.getApplicationContext();
        this.windowManager = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
        this.callbacks = callbacks;
        this.currentMode = Prefs.getCarplayHudMode(appContext);
    }

    public boolean isShowing() {
        return showing;
    }

    public boolean isPreviewMode() {
        return previewMode && showing;
    }

    public boolean isExpandedShowing() {
        return showing && (Prefs.CP_HUD_SPLIT.equals(currentMode) || Prefs.CP_HUD_FULL.equals(currentMode));
    }

    public void show(String modeOverride, boolean asPreview) {
        mainHandler.post(() -> {
            if (!OverlayAlertManager.canDrawOverlays(appContext) || windowManager == null) {
                return;
            }
            this.previewMode = asPreview;
            if (modeOverride != null) {
                currentMode = modeOverride;
            } else {
                currentMode = Prefs.getCarplayHudMode(appContext);
            }
            try {
                if (rootView == null) {
                    inflateAndAttach();
                } else {
                    applyModeLayout();
                }
                showing = true;
                updateSnapshotInternal(lastSnap);
                if (callbacks != null) callbacks.onModeChanged(currentMode, true);
            } catch (RuntimeException e) {
                hideInternal();
            }
        });
    }

    public void hide() {
        mainHandler.post(this::hideInternal);
    }

    public void destroy() {
        mainHandler.post(this::hideInternal);
    }

    public void updateSnapshot(VehicleTelemetryService.Snapshot s) {
        this.lastSnap = s;
        if (!showing) return;
        mainHandler.post(() -> {
            if (showing) updateSnapshotInternal(s);
        });
    }

    private void hideInternal() {
        if (rootView != null && windowManager != null) {
            try {
                windowManager.removeView(rootView);
            } catch (RuntimeException ignored) {
            }
        }
        rootView = null;
        layoutParams = null;
        showing = false;
        previewMode = false;
        if (callbacks != null) callbacks.onModeChanged(currentMode, false);
    }

    private void setMode(String mode) {
        currentMode = mode;
        if (!previewMode && (Prefs.CP_HUD_PILL.equals(mode) || Prefs.CP_HUD_SPLIT.equals(mode))) {
            Prefs.setCarplayHudMode(appContext, mode);
        }
        if (rootView != null) {
            applyModeLayout();
            updateSnapshotInternal(lastSnap);
        }
        if (callbacks != null) callbacks.onModeChanged(currentMode, showing);
    }

    private void returnToLauncher() {
        hideInternal();
        if (callbacks != null) {
            callbacks.onReturnToLauncherRequested();
        } else {
            Intent home = new Intent(appContext, MainActivity.class);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            appContext.startActivity(home);
        }
    }

    private void inflateAndAttach() {
        LayoutInflater inflater = LayoutInflater.from(appContext);
        rootView = inflater.inflate(R.layout.overlay_carplay_hud, null, false);

        modePill = rootView.findViewById(R.id.cp_mode_pill);
        modeSplit = rootView.findViewById(R.id.cp_mode_split);
        modeFull = rootView.findViewById(R.id.cp_mode_full);

        // Pill
        tvPillOil = rootView.findViewById(R.id.cp_pill_oil);
        tvPillCool = rootView.findViewById(R.id.cp_pill_cool);
        tvPillBoost = rootView.findViewById(R.id.cp_pill_boost);
        rootView.findViewById(R.id.cp_btn_open_split).setOnClickListener(v -> setMode(Prefs.CP_HUD_SPLIT));
        rootView.findViewById(R.id.cp_pill_home).setOnClickListener(v -> returnToLauncher());
        attachVerticalDrag(modePill);

        // Split
        tvSpHp = rootView.findViewById(R.id.cp_sp_hp);
        tvSpKw = rootView.findViewById(R.id.cp_sp_kw);
        barSpHp = rootView.findViewById(R.id.cp_sp_hp_bar);
        tvSpNm = rootView.findViewById(R.id.cp_sp_nm);
        tvSpNmPeak = rootView.findViewById(R.id.cp_sp_nm_peak);
        barSpNm = rootView.findViewById(R.id.cp_sp_nm_bar);
        tvSpBoost = rootView.findViewById(R.id.cp_sp_boost);
        tvSpBoostPeak = rootView.findViewById(R.id.cp_sp_boost_peak);
        tvSpRpm = rootView.findViewById(R.id.cp_sp_rpm);
        tvSpRpmPeak = rootView.findViewById(R.id.cp_sp_rpm_peak);
        tvSpOil = rootView.findViewById(R.id.cp_sp_oil);
        tvSpOilSub = rootView.findViewById(R.id.cp_sp_oil_sub);
        tvSpCool = rootView.findViewById(R.id.cp_sp_cool);
        tvSpCoolSub = rootView.findViewById(R.id.cp_sp_cool_sub);
        tvSpRail = rootView.findViewById(R.id.cp_sp_rail);
        tvSp0100 = rootView.findViewById(R.id.cp_sp_0100);
        tvSp80120 = rootView.findViewById(R.id.cp_sp_80120);

        rootView.findViewById(R.id.cp_split_to_full).setOnClickListener(v -> setMode(Prefs.CP_HUD_FULL));
        rootView.findViewById(R.id.cp_split_home).setOnClickListener(v -> returnToLauncher());
        rootView.findViewById(R.id.cp_split_close).setOnClickListener(v -> {
            if (previewMode) hideInternal();
            else setMode(Prefs.CP_HUD_PILL);
        });
        rootView.findViewById(R.id.cp_sp_footer).setOnClickListener(v -> {
            if (callbacks != null) callbacks.onResetPeaksRequested();
            Toast.makeText(appContext, "Csúcsértékek és sprintidők nullázva", Toast.LENGTH_SHORT).show();
        });

        // Full
        fpDot = rootView.findViewById(R.id.cp_fp_dot);
        tvFpStatus = rootView.findViewById(R.id.cp_fp_status);
        gaugeHp = rootView.findViewById(R.id.cp_gauge_hp);
        gaugeNm = rootView.findViewById(R.id.cp_gauge_nm);
        gaugeBoost = rootView.findViewById(R.id.cp_gauge_boost);
        tvFpRpm = rootView.findViewById(R.id.cp_fp_rpm);
        tvFpRpmSub = rootView.findViewById(R.id.cp_fp_rpm_sub);
        tvFpRail = rootView.findViewById(R.id.cp_fp_rail);
        tvFpOil = rootView.findViewById(R.id.cp_fp_oil);
        tvFpOilSub = rootView.findViewById(R.id.cp_fp_oil_sub);
        tvFpCool = rootView.findViewById(R.id.cp_fp_cool);
        tvFpCoolSub = rootView.findViewById(R.id.cp_fp_cool_sub);
        tvFp0100 = rootView.findViewById(R.id.cp_fp_0100);
        tvFp0100Sub = rootView.findViewById(R.id.cp_fp_0100_sub);
        tvFp80120 = rootView.findViewById(R.id.cp_fp_80120);
        tvFp80120Sub = rootView.findViewById(R.id.cp_fp_80120_sub);

        int accent = ThemeManager.getPalette(appContext).accent;
        if (gaugeHp != null) {
            gaugeHp.configure("TELJESÍTMÉNY", "LE", 0f, 200f, false, 0,
                    ArcGaugeView.STYLE_RPM, 175f, false);
            gaugeHp.setAccentColor(accent);
        }
        if (gaugeNm != null) {
            gaugeNm.configure("FORGATÓNYOMATÉK", "Nm", 0f, 450f, false, 0,
                    ArcGaugeView.STYLE_TORQUE, 420f, false);
        }
        if (gaugeBoost != null) {
            gaugeBoost.configure("TURBÓNYOMÁS", "bar", -0.8f, 2.0f, true, 2,
                    ArcGaugeView.STYLE_BOOST, 1.55f, true);
        }

        rootView.findViewById(R.id.cp_full_to_split).setOnClickListener(v -> setMode(Prefs.CP_HUD_SPLIT));
        rootView.findViewById(R.id.cp_full_to_pill).setOnClickListener(v -> {
            if (previewMode) hideInternal();
            else setMode(Prefs.CP_HUD_PILL);
        });
        rootView.findViewById(R.id.cp_full_home).setOnClickListener(v -> returnToLauncher());

        View.OnClickListener resetClick = v -> {
            if (callbacks != null) callbacks.onResetPeaksRequested();
            Toast.makeText(appContext, "Csúcsértékek és sprintidők nullázva", Toast.LENGTH_SHORT).show();
        };
        rootView.findViewById(R.id.cp_fp_card_hp).setOnClickListener(resetClick);
        rootView.findViewById(R.id.cp_fp_card_nm).setOnClickListener(resetClick);
        rootView.findViewById(R.id.cp_fp_card_boost).setOnClickListener(resetClick);
        rootView.findViewById(R.id.cp_fp_card_0100).setOnClickListener(resetClick);
        rootView.findViewById(R.id.cp_fp_card_80120).setOnClickListener(resetClick);

        layoutParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        configureParamsForMode(layoutParams);
        windowManager.addView(rootView, layoutParams);
        applyModeVisibility();
    }

    private void applyModeLayout() {
        applyModeVisibility();
        if (rootView != null && layoutParams != null && windowManager != null) {
            configureParamsForMode(layoutParams);
            try {
                windowManager.updateViewLayout(rootView, layoutParams);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void applyModeVisibility() {
        if (modePill != null) modePill.setVisibility(Prefs.CP_HUD_PILL.equals(currentMode) ? View.VISIBLE : View.GONE);
        if (modeSplit != null) modeSplit.setVisibility(Prefs.CP_HUD_SPLIT.equals(currentMode) ? View.VISIBLE : View.GONE);
        if (modeFull != null) modeFull.setVisibility(Prefs.CP_HUD_FULL.equals(currentMode) ? View.VISIBLE : View.GONE);
    }

    private void configureParamsForMode(WindowManager.LayoutParams lp) {
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        int screenW = Math.max(dm.widthPixels, dm.heightPixels);
        int screenH = Math.min(dm.widthPixels, dm.heightPixels);

        if (Prefs.CP_HUD_SPLIT.equals(currentMode)) {
            lp.width = Math.max(dp(330), Math.min(dp(500), Math.round(screenW * 0.43f)));
            lp.height = Math.max(dp(340), screenH - dp(24));
            lp.gravity = Gravity.CENTER_VERTICAL | Gravity.END;
            lp.x = dp(12);
            lp.y = 0;
        } else if (Prefs.CP_HUD_FULL.equals(currentMode)) {
            lp.width = Math.max(dp(480), screenW - dp(88)); // Keep CarPlay's left iOS sidebar visible
            lp.height = Math.max(dp(360), screenH - dp(20));
            lp.gravity = Gravity.CENTER_VERTICAL | Gravity.END;
            lp.x = dp(10);
            lp.y = 0;
        } else {
            lp.width = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.x = dp(14);
            int savedY = Prefs.getCarplayPillY(appContext);
            lp.y = savedY >= 0 ? Math.min(Math.max(dp(6), savedY), Math.max(dp(6), screenH - dp(56))) : dp(14);
        }
    }

    private void attachVerticalDrag(View handle) {
        final float[] startY = new float[1];
        final int[] origLpY = new int[1];
        handle.setOnTouchListener((v, ev) -> {
            if (!Prefs.CP_HUD_PILL.equals(currentMode) || layoutParams == null || rootView == null) {
                return false;
            }
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                startY[0] = ev.getRawY();
                origLpY[0] = layoutParams.y;
                return false;
            } else if (ev.getAction() == MotionEvent.ACTION_MOVE) {
                int dy = Math.round(ev.getRawY() - startY[0]);
                if (Math.abs(dy) > dp(6)) {
                    int maxH = appContext.getResources().getDisplayMetrics().heightPixels - dp(56);
                    layoutParams.y = Math.max(dp(6), Math.min(maxH, origLpY[0] + dy));
                    try {
                        windowManager.updateViewLayout(rootView, layoutParams);
                    } catch (RuntimeException ignored) {
                    }
                    return true;
                }
            } else if (ev.getAction() == MotionEvent.ACTION_UP) {
                Prefs.setCarplayPillY(appContext, layoutParams.y);
            }
            return false;
        });
    }

    private void updateSnapshotInternal(VehicleTelemetryService.Snapshot s) {
        if (rootView == null) return;

        // Compact pill values
        if (tvPillOil != null) {
            tvPillOil.setText(Float.isNaN(s.oilTempC) ? "—°" : (Math.round(s.oilTempC) + "°C"));
            tvPillOil.setTextColor(!Float.isNaN(s.oilTempC) && s.oilTempC > 120f ? 0xFFFF453A : 0xFFFFC058);
        }
        if (tvPillCool != null) {
            tvPillCool.setText(Float.isNaN(s.coolantTempC) ? "—°" : (Math.round(s.coolantTempC) + "°C"));
            tvPillCool.setTextColor(!Float.isNaN(s.coolantTempC) && s.coolantTempC > 105f ? 0xFFFF453A : 0xFF56CCF2);
        }
        if (tvPillBoost != null) {
            tvPillBoost.setText(Float.isNaN(s.boostBar) ? "— bar"
                    : (Math.abs(s.boostBar) < 0.015f ? "0.00 bar"
                    : String.format(Locale.US, "%+.2f bar", s.boostBar)));
        }

        // Split panel
        if (Prefs.CP_HUD_SPLIT.equals(currentMode)) {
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
            tvSpOil.setTextColor(!Float.isNaN(s.oilTempC) && s.oilTempC > 120f ? 0xFFFF453A : 0xFFFFC058);
            tvSpOilSub.setText(Float.isNaN(s.oilTempC) ? "OBD2" : (s.oilTempC < 65f ? "Hideg" : (s.oilTempC <= 120f ? "Üzemi hőfok" : "Forró!")));

            tvSpCool.setText(Float.isNaN(s.coolantTempC) ? "—" : String.valueOf(Math.round(s.coolantTempC)));
            tvSpCool.setTextColor(!Float.isNaN(s.coolantTempC) && s.coolantTempC > 105f ? 0xFFFF453A : 0xFF56CCF2);
            tvSpCoolSub.setText(Float.isNaN(s.coolantTempC) ? "OBD2" : (s.coolantTempC < 65f ? "Melegedés" : (s.coolantTempC <= 105f ? "Optimális" : "Forró!")));

            tvSpRail.setText(Float.isNaN(s.railPressureBar) ? "— bar" : (Math.round(s.railPressureBar) + " bar"));
            tvSp0100.setText(s.zeroToHundredRunning ? "Mérés…"
                    : (Float.isNaN(s.zeroToHundredSec) ? "—" : String.format(Locale.US, "%.1f mp", s.zeroToHundredSec)));
            tvSp80120.setText(s.eightyToOneTwentyRunning ? "Mérés…"
                    : (Float.isNaN(s.eightyToOneTwentySec) ? "—" : String.format(Locale.US, "%.1f mp", s.eightyToOneTwentySec)));
        }

        // Full panel
        if (Prefs.CP_HUD_FULL.equals(currentMode)) {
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
            tvFpOil.setTextColor(!Float.isNaN(s.oilTempC) && s.oilTempC > 120f ? 0xFFFF453A : 0xFFFFC058);
            tvFpOilSub.setText(Float.isNaN(s.oilTempC) ? "°C" : (s.oilTempC < 65f ? "°C • Hideg" : "°C • Üzemi"));

            tvFpCool.setText(Float.isNaN(s.coolantTempC) ? "—" : String.valueOf(Math.round(s.coolantTempC)));
            tvFpCool.setTextColor(!Float.isNaN(s.coolantTempC) && s.coolantTempC > 105f ? 0xFFFF453A : 0xFF56CCF2);
            tvFpCoolSub.setText(Float.isNaN(s.coolantTempC) ? "°C" : (s.coolantTempC < 65f ? "°C • Hideg" : "°C • Optimális"));

            tvFp0100.setText(s.zeroToHundredRunning ? "…"
                    : (Float.isNaN(s.zeroToHundredSec) ? "—" : String.format(Locale.US, "%.1f", s.zeroToHundredSec)));
            tvFp0100Sub.setText(s.zeroToHundredRunning ? "Mérés…" : "mp • Auto rajt");

            tvFp80120.setText(s.eightyToOneTwentyRunning ? "…"
                    : (Float.isNaN(s.eightyToOneTwentySec) ? "—" : String.format(Locale.US, "%.1f", s.eightyToOneTwentySec)));
            tvFp80120Sub.setText(s.eightyToOneTwentyRunning ? "Mérés…" : "mp • Rugalmasság");
        }
    }

    private int dp(int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, appContext.getResources().getDisplayMetrics()));
    }
}
