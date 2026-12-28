package com.mondeo.synclauncher;

import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputFilter;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * UI controller for both the Home Live Vehicle Card (#1) and the full
 * 2.0 TDCi Vehicle Telemetry screen (v3.0). Consumes live snapshots from the
 * persistent VehicleTelemetryService while preserving 30 Hz numeric smoothing
 * and 60 FPS ArcGaugeView spring interpolation.
 */
public final class VehicleDataController {
    public static final int REQ_BT_CONNECT = 2201;
    private static final long UI_TICK_MS = 33L; // ~30 Hz smooth bottom cards

    private final MainActivity activity;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private boolean isVehicleScreenActive = false;
    private boolean isResumed = false;
    private boolean permPromptShownOnce = false;

    private VehicleTelemetryService.Snapshot lastSnap = new VehicleTelemetryService.Snapshot();

    // Smoothed values for fast numeric bottom cards
    private float smoothSpeed = Float.NaN;
    private float smoothLoad = Float.NaN;
    private float smoothThrottle = Float.NaN;
    private float smoothMap = Float.NaN;
    private float smoothRail = Float.NaN;
    private float smoothMaf = Float.NaN;
    private long lastUiTickMs = 0L;

    // Home Live Vehicle Card views (v3.1 — clean 2x2 grid + top-right voltage + distinct Oil amber / Coolant cyan)
    private View dotHomeStatus;
    private TextView tvHomeVolts;
    private TextView tvHomeOil;
    private TextView tvHomeOilState;
    private TextView tvHomeCoolant;
    private TextView tvHomeCoolantState;
    private TextView tvHomeBoost;
    private TextView tvHomeRail;

    // Vehicle Screen views
    private View dotStatus;
    private TextView tvStatus;
    private ArcGaugeView gaugeRpm;
    private ArcGaugeView gaugeBoost;
    private ArcGaugeView gaugeOil;
    private TextView tvCoolant;
    private TextView tvCoolantSub;
    private TextView tvSpeed;
    private TextView tvSpeedSub;
    private TextView tvVolts;
    private TextView tvVoltsSub;
    private TextView tvRail;
    private TextView tvRailSub;
    private TextView tvLoad;
    private TextView tvLoadSub;
    private TextView tvMaf;
    private TextView tvMafSub;
    private TextView tvThrottle;
    private TextView tvThrottleSub;
    private TextView tvStatusCard;
    private TextView tvStatusSub;

    private final Runnable uiTicker = new Runnable() {
        @Override
        public void run() {
            if (!isVehicleScreenActive || !isResumed) return;
            renderVehicleScreen(lastSnap, true);
            mainHandler.postDelayed(this, UI_TICK_MS);
        }
    };

    public VehicleDataController(MainActivity activity) {
        this.activity = activity;
    }

    public void bindHomeCard(View homeRoot) {
        if (homeRoot == null) return;
        dotHomeStatus = homeRoot.findViewById(R.id.dot_wveh_status);
        tvHomeVolts = homeRoot.findViewById(R.id.tv_wveh_volts);
        tvHomeOil = homeRoot.findViewById(R.id.tv_wveh_oil);
        tvHomeOilState = homeRoot.findViewById(R.id.tv_wveh_oil_state);
        tvHomeCoolant = homeRoot.findViewById(R.id.tv_wveh_coolant);
        tvHomeCoolantState = homeRoot.findViewById(R.id.tv_wveh_coolant_state);
        tvHomeBoost = homeRoot.findViewById(R.id.tv_wveh_boost);
        tvHomeRail = homeRoot.findViewById(R.id.tv_wveh_rail);

        View card = homeRoot.findViewById(R.id.dash_vehicle_card);
        if (card != null) {
            card.setOnClickListener(v -> activity.showScreen(MainActivity.SCREEN_VEHICLE));
        }
        renderHomeCard(lastSnap);
    }

    public void bindViews(View root) {
        dotStatus = root.findViewById(R.id.dot_vehicle_status);
        tvStatus = root.findViewById(R.id.tv_vehicle_status);
        gaugeRpm = root.findViewById(R.id.gauge_rpm);
        gaugeBoost = root.findViewById(R.id.gauge_boost);
        gaugeOil = root.findViewById(R.id.gauge_oil);

        tvCoolant = root.findViewById(R.id.tv_veh_coolant);
        tvCoolantSub = root.findViewById(R.id.tv_veh_coolant_sub);
        tvSpeed = root.findViewById(R.id.tv_veh_speed);
        tvSpeedSub = root.findViewById(R.id.tv_veh_speed_sub);
        tvVolts = root.findViewById(R.id.tv_veh_volts);
        tvVoltsSub = root.findViewById(R.id.tv_veh_volts_sub);
        tvRail = root.findViewById(R.id.tv_veh_rail);
        tvRailSub = root.findViewById(R.id.tv_veh_rail_sub);
        tvLoad = root.findViewById(R.id.tv_veh_load);
        tvLoadSub = root.findViewById(R.id.tv_veh_load_sub);
        tvMaf = root.findViewById(R.id.tv_veh_maf);
        tvMafSub = root.findViewById(R.id.tv_veh_maf_sub);
        tvThrottle = root.findViewById(R.id.tv_veh_throttle);
        tvThrottleSub = root.findViewById(R.id.tv_veh_throttle_sub);
        tvStatusCard = root.findViewById(R.id.tv_veh_status_card);
        tvStatusSub = root.findViewById(R.id.tv_veh_status_sub);

        if (gaugeRpm != null) {
            gaugeRpm.configure("FORDULATSZÁM", "RPM", 0f, 6000f, false, 0,
                    ArcGaugeView.STYLE_RPM, 4500f, false);
        }
        if (gaugeBoost != null) {
            gaugeBoost.configure("TURBÓNYOMÁS", "bar", -0.8f, 2.0f, true, 2,
                    ArcGaugeView.STYLE_BOOST, 1.5f, true);
        }
        if (gaugeOil != null) {
            gaugeOil.configure("OLAJHŐFOK", "°C", 40f, 150f, false, 0,
                    ArcGaugeView.STYLE_OIL, 120f, false);
        }

        View pillStatus = root.findViewById(R.id.pill_vehicle_status);
        if (pillStatus != null) {
            pillStatus.setOnClickListener(v -> {
                if (!Prefs.VEH_SOURCE_OBD.equals(Prefs.getVehicleSource(activity))) {
                    showSourceDialog();
                    return;
                }
                String[] missing = ObdDiscovery.getMissingPermissions(activity);
                if (missing.length > 0) {
                    activity.requestPermissions(missing, REQ_BT_CONNECT);
                    return;
                }
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (!lastSnap.elmConnected) {
                    if (svc != null) svc.triggerReconnect(true);
                    Toast.makeText(activity, "OBD2 aktív keresés indítva…", Toast.LENGTH_SHORT).show();
                } else {
                    showDiagnosticsDialog();
                }
            });
        }

        View btnSource = root.findViewById(R.id.btn_vehicle_source);
        if (btnSource != null) {
            btnSource.setOnClickListener(v -> showSourceDialog());
        }

        View btnDiag = root.findViewById(R.id.btn_vehicle_torque);
        if (btnDiag != null) {
            btnDiag.setOnClickListener(v -> activity.showScreen(MainActivity.SCREEN_DIAG));
            btnDiag.setOnLongClickListener(v -> {
                AppPickerDialog.show(activity, Slots.TORQUE, null);
                return true;
            });
        }

        View cardRpm = root.findViewById(R.id.card_gauge_rpm);
        if (cardRpm != null) {
            cardRpm.setOnClickListener(v -> {
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (svc != null) svc.resetPeakRpm();
                Toast.makeText(activity, "Max fordulatszám nullázva", Toast.LENGTH_SHORT).show();
            });
        }

        View cardBoost = root.findViewById(R.id.card_gauge_boost);
        if (cardBoost != null) {
            cardBoost.setOnClickListener(v -> {
                VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                if (svc != null) svc.resetPeakBoost();
                Toast.makeText(activity, "Csúcs turbónyomás nullázva", Toast.LENGTH_SHORT).show();
            });
        }

        View cardOil = root.findViewById(R.id.card_gauge_oil);
        if (cardOil != null) {
            cardOil.setOnClickListener(v -> showDiagnosticsDialog());
        }

        View cardStatus = root.findViewById(R.id.card_veh_status);
        if (cardStatus != null) {
            cardStatus.setOnClickListener(v -> activity.showScreen(MainActivity.SCREEN_DIAG));
        }

        renderVehicleScreen(lastSnap, false);
    }

    public void setScreenActive(boolean active) {
        this.isVehicleScreenActive = active;
        if (active && isResumed) {
            lastUiTickMs = SystemClock.uptimeMillis();
            startTicker();
            if (!permPromptShownOnce && Prefs.VEH_SOURCE_OBD.equals(Prefs.getVehicleSource(activity))) {
                String[] missing = ObdDiscovery.getMissingPermissions(activity);
                if (missing.length > 0) {
                    permPromptShownOnce = true;
                    activity.requestPermissions(missing, REQ_BT_CONNECT);
                }
            }
            renderVehicleScreen(lastSnap, false);
        } else {
            stopTicker();
        }
    }

    public void onResume() {
        isResumed = true;
        if (isVehicleScreenActive) {
            lastUiTickMs = SystemClock.uptimeMillis();
            startTicker();
        }
        renderHomeCard(lastSnap);
        renderVehicleScreen(lastSnap, false);
    }

    public void onPause() {
        isResumed = false;
        stopTicker();
    }

    public void onDestroy() {
        stopTicker();
    }

    public void onTelemetrySnapshot(VehicleTelemetryService.Snapshot s) {
        this.lastSnap = s;
        renderHomeCard(s);
        if (isVehicleScreenActive) {
            if (gaugeRpm != null && !Float.isNaN(s.rpm)) gaugeRpm.setValue(s.rpm);
            if (gaugeBoost != null && !Float.isNaN(s.boostBar)) gaugeBoost.setValue(s.boostBar);
            if (gaugeOil != null) gaugeOil.setValue(s.oilTempC);
        }
    }

    public void onBluetoothPermissionGranted() {
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) {
            svc.applySourceMode();
            svc.triggerReconnect(true);
        }
    }

    private void startTicker() {
        mainHandler.removeCallbacks(uiTicker);
        mainHandler.post(uiTicker);
    }

    private void stopTicker() {
        mainHandler.removeCallbacks(uiTicker);
    }

    private void renderHomeCard(VehicleTelemetryService.Snapshot s) {
        if (tvHomeOil == null || tvHomeVolts == null) return;

        // Top-right Battery Voltage pill
        int dotRes = R.drawable.v2_dot_gray;
        if (s.isDemo) {
            dotRes = R.drawable.v2_dot_blue;
        } else if (s.elmConnected && s.ecuAwake) {
            dotRes = R.drawable.v2_dot_green;
        } else if (s.elmConnected || !Float.isNaN(s.mcuVolts)) {
            dotRes = R.drawable.v2_dot_amber;
        }
        if (dotHomeStatus != null) dotHomeStatus.setBackgroundResource(dotRes);

        if (Float.isNaN(s.volts)) {
            tvHomeVolts.setText("— V");
            tvHomeVolts.setTextColor(activity.getColor(R.color.v2_text_sec));
        } else {
            tvHomeVolts.setText(String.format(Locale.US, "%.1f V", s.volts));
            if (s.volts >= 13.3f) {
                tvHomeVolts.setTextColor(activity.getColor(R.color.v2_green));
            } else if (s.volts >= 12.0f) {
                tvHomeVolts.setTextColor(activity.getColor(R.color.v2_text));
            } else {
                tvHomeVolts.setTextColor(activity.getColor(R.color.v2_red));
            }
        }

        // Top-left: OLAJ — ALWAYS golden-amber (#FFC058) for instant recognition, red only on overheat
        if (Float.isNaN(s.oilTempC)) {
            tvHomeOil.setText("—");
            tvHomeOil.setTextColor(activity.getColor(R.color.v2_text_sec));
            if (tvHomeOilState != null) tvHomeOilState.setVisibility(View.GONE);
        } else {
            tvHomeOil.setText(String.valueOf(Math.round(s.oilTempC)));
            if (s.oilTempC > 120f) {
                tvHomeOil.setTextColor(activity.getColor(R.color.v2_red));
                if (tvHomeOilState != null) {
                    tvHomeOilState.setText("FORRÓ!");
                    tvHomeOilState.setTextColor(activity.getColor(R.color.v2_red));
                    tvHomeOilState.setVisibility(View.VISIBLE);
                }
            } else {
                tvHomeOil.setTextColor(0xFFFFC058);
                if (tvHomeOilState != null) {
                    if (s.oilTempC < 65f) {
                        tvHomeOilState.setText("HIDEG");
                        tvHomeOilState.setTextColor(0xFFFFC058);
                        tvHomeOilState.setVisibility(View.VISIBLE);
                    } else {
                        tvHomeOilState.setVisibility(View.GONE);
                    }
                }
            }
        }

        // Top-right: HŰTŐVÍZ — ALWAYS aqua-cyan (#56CCF2) for instant recognition, red only on overheat
        if (tvHomeCoolant != null) {
            if (Float.isNaN(s.coolantTempC)) {
                tvHomeCoolant.setText("—");
                tvHomeCoolant.setTextColor(activity.getColor(R.color.v2_text_sec));
                if (tvHomeCoolantState != null) tvHomeCoolantState.setVisibility(View.GONE);
            } else {
                tvHomeCoolant.setText(String.valueOf(Math.round(s.coolantTempC)));
                if (s.coolantTempC > 105f) {
                    tvHomeCoolant.setTextColor(activity.getColor(R.color.v2_red));
                    if (tvHomeCoolantState != null) {
                        tvHomeCoolantState.setText("FORRÓ!");
                        tvHomeCoolantState.setTextColor(activity.getColor(R.color.v2_red));
                        tvHomeCoolantState.setVisibility(View.VISIBLE);
                    }
                } else {
                    tvHomeCoolant.setTextColor(0xFF56CCF2);
                    if (tvHomeCoolantState != null) {
                        if (s.coolantTempC < 65f) {
                            tvHomeCoolantState.setText("HIDEG");
                            tvHomeCoolantState.setTextColor(0xFF56CCF2);
                            tvHomeCoolantState.setVisibility(View.VISIBLE);
                        } else {
                            tvHomeCoolantState.setVisibility(View.GONE);
                        }
                    }
                }
            }
        }

        // Bottom-left: TURBÓNYOMÁS
        if (tvHomeBoost != null) {
            if (Float.isNaN(s.boostBar)) {
                tvHomeBoost.setText("—");
                tvHomeBoost.setTextColor(activity.getColor(R.color.v2_text_sec));
            } else if (Math.abs(s.boostBar) < 0.015f) {
                tvHomeBoost.setText("0.00");
                tvHomeBoost.setTextColor(activity.getColor(R.color.v2_text));
            } else {
                tvHomeBoost.setText(String.format(Locale.US, "%+.2f", s.boostBar));
                tvHomeBoost.setTextColor(s.boostBar >= 1.5f
                        ? activity.getColor(R.color.v2_red)
                        : activity.getColor(R.color.v2_text));
            }
        }

        // Bottom-right: RAIL NYOMÁS
        if (tvHomeRail != null) {
            if (Float.isNaN(s.railPressureBar)) {
                tvHomeRail.setText("—");
                tvHomeRail.setTextColor(activity.getColor(R.color.v2_text_sec));
            } else {
                tvHomeRail.setText(String.valueOf(Math.round(s.railPressureBar)));
                tvHomeRail.setTextColor(activity.getColor(R.color.v2_text));
            }
        }
    }

    private void renderVehicleScreen(VehicleTelemetryService.Snapshot s, boolean fromTick) {
        if (gaugeRpm == null) return;

        long nowUp = SystemClock.uptimeMillis();
        float dt = (lastUiTickMs == 0L) ? 0.033f
                : Math.min(0.1f, Math.max(0.005f, (nowUp - lastUiTickMs) / 1000.0f));
        if (fromTick) lastUiTickMs = nowUp;

        smoothSpeed = smoothLerp(smoothSpeed, s.speedKmh, dt, 10f);
        smoothLoad = smoothLerp(smoothLoad, s.engineLoadPct, dt, 10f);
        smoothThrottle = smoothLerp(smoothThrottle, s.throttlePct, dt, 12f);
        smoothMap = smoothLerp(smoothMap, s.mapKpa, dt, 10f);
        smoothRail = smoothLerp(smoothRail, s.railPressureBar, dt, 10f);
        smoothMaf = smoothLerp(smoothMaf, s.mafGs, dt, 10f);

        // Status pill
        int dotRes = R.drawable.v2_dot_gray;
        String statusText;
        if (s.isDemo) {
            dotRes = R.drawable.v2_dot_blue;
            statusText = activity.getString(R.string.veh_status_demo);
        } else if (s.elmConnected) {
            String name = s.adapterName.isEmpty() ? "OBD2" : s.adapterName;
            if (!s.ecuAwake) {
                dotRes = R.drawable.v2_dot_amber;
                statusText = name + " • Gyújtásra vár";
            } else {
                dotRes = R.drawable.v2_dot_green;
                statusText = s.sampleHz >= 1.0f
                        ? String.format(Locale.US, "%s • %.0f Hz", name, s.sampleHz)
                        : name + (s.transportLabel.isEmpty() ? " • aktív" : " • " + s.transportLabel);
            }
        } else if (!Float.isNaN(s.mcuVolts)) {
            dotRes = R.drawable.v2_dot_amber;
            statusText = !s.elmStatusLabel.isEmpty() ? s.elmStatusLabel : "QF MCU aktív";
        } else if (!s.elmStatusLabel.isEmpty()) {
            dotRes = R.drawable.v2_dot_amber;
            statusText = s.elmStatusLabel;
        } else {
            statusText = activity.getString(R.string.veh_status_waiting);
        }
        if (dotStatus != null) dotStatus.setBackgroundResource(dotRes);
        if (tvStatus != null) tvStatus.setText(statusText);

        // Hero gauges
        gaugeRpm.setValue(s.rpm);
        gaugeRpm.setSubText(Float.isNaN(s.peakRpm) ? "érintés: nullázás"
                : String.format(Locale.US, "csúcs: %d rpm", Math.round(s.peakRpm / 10f) * 10));

        gaugeBoost.setValue(s.boostBar);
        gaugeBoost.setSubText(Float.isNaN(s.peakBoostBar) ? "érintés: nullázás"
                : String.format(Locale.US, "csúcs: %+.2f bar", s.peakBoostBar));

        gaugeOil.setValue(s.oilTempC);
        if (Float.isNaN(s.oilTempC)) {
            gaugeOil.setSubText("érintés: diagnosztika");
        } else {
            String tempState = s.oilTempC < 70f ? "Hideg" : (s.oilTempC <= 115f ? "Üzemi" : "Magas!");
            gaugeOil.setSubText(s.oilSourceLabel.isEmpty() ? (tempState + " hőfok")
                    : (tempState + " • " + s.oilSourceLabel));
        }

        // Row 1: Hűtővíz, Sebesség, Akkufeszültség, Common-Rail Nyomás
        setNumCard(tvCoolant, s.coolantTempC, 0);
        if (Float.isNaN(s.coolantTempC)) {
            tvCoolantSub.setText("OBD2");
            tvCoolant.setTextColor(activity.getColor(R.color.v2_text));
        } else if (s.coolantTempC < 70f) {
            tvCoolantSub.setText("Melegedés alatt");
            tvCoolant.setTextColor(0xFF5AC8FA);
        } else if (s.coolantTempC <= 105f) {
            tvCoolantSub.setText("Optimális");
            tvCoolant.setTextColor(activity.getColor(R.color.v2_green));
        } else {
            tvCoolantSub.setText("Túlmelegedés!");
            tvCoolant.setTextColor(activity.getColor(R.color.v2_red));
        }

        setNumCard(tvSpeed, smoothSpeed, 0);
        tvSpeedSub.setText(Float.isNaN(s.peakSpeedKmh) ? "OBD2 / CAN"
                : String.format(Locale.US, "max: %d km/h", Math.round(s.peakSpeedKmh)));

        setNumCard(tvVolts, s.volts, 1);
        if (Float.isNaN(s.volts)) {
            tvVoltsSub.setText("MCU / OBD2");
            tvVolts.setTextColor(activity.getColor(R.color.v2_text));
        } else {
            String crankTxt = Float.isNaN(s.lastCrankMinVolts) ? ""
                    : String.format(Locale.US, " • Ind: %.1fV", s.lastCrankMinVolts);
            if (s.volts >= 13.4f) {
                tvVoltsSub.setText("Töltés OK" + crankTxt);
                tvVolts.setTextColor(activity.getColor(R.color.v2_green));
            } else if (s.volts >= 12.0f) {
                tvVoltsSub.setText("Akku OK" + crankTxt);
                tvVolts.setTextColor(activity.getColor(R.color.v2_text));
            } else {
                tvVoltsSub.setText("Alacsony!" + crankTxt);
                tvVolts.setTextColor(activity.getColor(R.color.v2_red));
            }
        }

        setNumCard(tvRail, smoothRail, 0);
        if (Float.isNaN(smoothRail)) {
            tvRailSub.setText("Common-Rail (0123)");
            tvRail.setTextColor(activity.getColor(R.color.v2_text));
        } else if (smoothRail >= 220f && smoothRail <= 1700f) {
            tvRailSub.setText(smoothRail < 420f ? "Alapjárati nyomás" : "Nagynyomású kör");
            tvRail.setTextColor(activity.getColor(R.color.v2_green));
        } else {
            tvRailSub.setText("Nyomás eltérés");
            tvRail.setTextColor(activity.getColor(R.color.v2_yellow));
        }

        // Row 2: Motorterhelés, Légtömeg / EGR, Gázpedál / IAT, Szerviz & Állapot
        setNumCard(tvLoad, smoothLoad, 0);
        tvLoadSub.setText(Float.isNaN(smoothMap) ? "MAP: — kPa"
                : String.format(Locale.US, "MAP: %d kPa", Math.round(smoothMap)));

        setNumCard(tvMaf, smoothMaf, 1);
        if (Float.isNaN(s.egrPct)) {
            tvMafSub.setText("MAF (0110) • EGR: —");
        } else {
            tvMafSub.setText(String.format(Locale.US, "EGR: %.0f%%%s", s.egrPct,
                    Float.isNaN(s.egrErrPct) ? "" : String.format(Locale.US, " (Δ%+.0f%%)", s.egrErrPct)));
        }

        setNumCard(tvThrottle, smoothThrottle, 0);
        tvThrottleSub.setText(Float.isNaN(s.intakeTempC) ? "Szívó (IAT): — °C"
                : String.format(Locale.US, "Szívó (IAT): %d °C", Math.round(s.intakeTempC)));

        if (s.turboCooldownSec > 0) {
            tvStatusCard.setText("Hűtés: " + s.turboCooldownSec + " mp");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_yellow));
            tvStatusSub.setText("Turbó visszahűtés aktív!");
        } else if (s.doorBits > 0) {
            tvStatusCard.setText("Nyitott ajtó");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_yellow));
            tvStatusSub.setText("Kézifék: " + hbText(s.handbrake) + " • " + formatDoors(s.doorBits));
        } else if (Boolean.TRUE.equals(s.handbrake)) {
            tvStatusCard.setText("Kézifék behúzva");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_yellow));
            tvStatusSub.setText(buildShortMaintSummary(s.currentOdometerKm));
        } else {
            String maint = buildShortMaintSummary(s.currentOdometerKm);
            if (maint.startsWith("⚠")) {
                tvStatusCard.setText("Szerviz figyelmezt.");
                tvStatusCard.setTextColor(activity.getColor(R.color.v2_yellow));
            } else {
                tvStatusCard.setText(s.elmConnected || s.isDemo ? "Rendben" : "Diagnosztika");
                tvStatusCard.setTextColor(activity.getColor(s.elmConnected || s.isDemo
                        ? R.color.v2_green : R.color.v2_text_sec));
            }
            tvStatusSub.setText(maint);
        }
    }

    private String buildShortMaintSummary(float odoKm) {
        String exam = Prefs.getExamExpiryDate(activity);
        if (!exam.isEmpty()) {
            try {
                long days = ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(exam));
                if (days < 0) return "⚠ Műszaki lejárt (" + (-days) + " napja)!";
                if (days <= 30) return "⚠ Műszaki: " + days + " nap múlva lejár";
            } catch (Exception ignored) {
            }
        }
        int oilKm = Prefs.getOilChangeKm(activity);
        if (oilKm > 0 && odoKm > 0f) {
            int rem = (oilKm + Prefs.getOilIntervalKm(activity)) - Math.round(odoKm);
            if (rem < 0) return "⚠ Olajcsere esedékes (" + DiagnosticsController.fmtKm(-rem) + " km)!";
            if (rem <= 800) return "⚠ Olajcsere: " + DiagnosticsController.fmtKm(rem) + " km múlva";
            return "✓ Olajcsere: " + DiagnosticsController.fmtKm(rem) + " km hátra";
        }
        if (!exam.isEmpty()) {
            try {
                long days = ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(exam));
                return "✓ Műszaki érv.: " + days + " nap";
            } catch (Exception ignored) {
            }
        }
        return "Érintés: hibakódok & szerviz";
    }

    private void showSourceDialog() {
        String cur = Prefs.getVehicleSource(activity);
        String oilMode = Prefs.getOilMode(activity);
        String btName = Prefs.getObdBtName(activity);
        String savedMac = ObdDiscovery.normalizeMac(Prefs.getObdBtAddress(activity));
        boolean macLocked = Prefs.isObdMacLocked(activity) && savedMac != null;
        String btLabel = btName.isEmpty() ? "Automatikus (OBD|| / Vgate / ELM327)" : btName;

        String[] items = {
                (Prefs.VEH_SOURCE_OBD.equals(cur) ? "✓ " : "   ") + "Közvetlen OBD2 (Classic + BLE)",
                (Prefs.VEH_SOURCE_DEMO.equals(cur) ? "✓ " : "   ") + "Demó mód (élő szimuláció)",
                "OBD2 adapter keresése / választása: " + btLabel,
                macLocked
                        ? "🔒 Fix MAC zárolás: BE (" + savedMac + ")"
                        : "🔓 Fix MAC zárolás: KI (érintsd meg a zároláshoz)",
                "Olajhőfok mód: " + (Prefs.OIL_MODE_AUTO.equals(oilMode)
                        ? "Auto (Szenzor / CHT / Modell)" : "Csak fizikai szenzor"),
                "Egyedi Ford Mode 22 olaj PID…",
                "Diagnosztika & Hibakódok képernyő",
                "PID Diagnosztika & Sebesség",
                "Fejegység Bluetooth beállítások",
                "Csúcsértékek nullázása"
        };

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("OBD2 beállítások")
                .setItems(items, (d, which) -> {
                    VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                    switch (which) {
                        case 0:
                            Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_OBD);
                            if (svc != null) {
                                svc.clearObdValues();
                                String[] missing = ObdDiscovery.getMissingPermissions(activity);
                                if (missing.length > 0) {
                                    activity.requestPermissions(missing, REQ_BT_CONNECT);
                                } else {
                                    svc.applySourceMode();
                                }
                            }
                            break;
                        case 1:
                            Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_DEMO);
                            if (svc != null) {
                                svc.resetPeaks();
                                svc.applySourceMode();
                            }
                            break;
                        case 2:
                            showBtDevicePicker(false);
                            break;
                        case 3:
                            toggleFixedMacLock();
                            break;
                        case 4:
                            String nextMode = Prefs.OIL_MODE_AUTO.equals(oilMode)
                                    ? Prefs.OIL_MODE_SENSOR_ONLY : Prefs.OIL_MODE_AUTO;
                            Prefs.setOilMode(activity, nextMode);
                            if (svc != null) svc.clearOilIfSensorOnly();
                            Toast.makeText(activity, Prefs.OIL_MODE_AUTO.equals(nextMode)
                                    ? "Olajhőfok: Szenzor / CHT / Motorhő modell"
                                    : "Olajhőfok: Csak fizikai OBD2 szenzor", Toast.LENGTH_SHORT).show();
                            break;
                        case 5:
                            showCustomOilPidDialog();
                            break;
                        case 6:
                            activity.showScreen(MainActivity.SCREEN_DIAG);
                            break;
                        case 7:
                            showDiagnosticsDialog();
                            break;
                        case 8:
                            openHeadUnitBtSettings();
                            break;
                        case 9:
                            if (svc != null) svc.resetPeaks();
                            break;
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleFixedMacLock() {
        String savedMac = ObdDiscovery.normalizeMac(Prefs.getObdBtAddress(activity));
        boolean currentlyLocked = Prefs.isObdMacLocked(activity) && savedMac != null;
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (currentlyLocked) {
            new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Fix MAC zárolás aktív")
                    .setMessage("Jelenleg csak ehhez az adapterhez kapcsolódik keresés nélkül:\n"
                            + Prefs.getObdBtName(activity) + " (" + savedMac + ")")
                    .setPositiveButton("MAC módosítása", (d, w) -> showBtDevicePicker(false))
                    .setNeutralButton("Zárolás feloldása", (d, w) -> {
                        Prefs.setObdMacLocked(activity, false);
                        Toast.makeText(activity, "Fix MAC zárolás kikapcsolva.", Toast.LENGTH_SHORT).show();
                        if (svc != null) svc.triggerReconnect(false);
                    })
                    .setNegativeButton("Bezárás", null)
                    .show();
        } else if (savedMac != null) {
            Prefs.setObdMacLocked(activity, true);
            String label = Prefs.getObdBtName(activity);
            if (label.isEmpty()) label = savedMac;
            Toast.makeText(activity, "🔒 Zárolva erre: " + label + " (" + savedMac + ")", Toast.LENGTH_LONG).show();
            if (svc != null) svc.triggerReconnect(false);
        } else {
            showBtDevicePicker(false);
        }
    }

    private void showDiagnosticsDialog() {
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        String msg = svc != null ? svc.getDiagnosticsText() : "Szolgáltatás indul…";
        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("PID Diagnosztika & Sebesség")
                .setMessage(msg)
                .setPositiveButton("Újraszkennelés", (d, w) -> {
                    if (svc != null) svc.requestRescanOil();
                    Toast.makeText(activity, "Olaj/CHT PID újraszkennelés elindítva…", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Egyedi PID", (d, w) -> showCustomOilPidDialog())
                .setNegativeButton("Bezárás", null)
                .show();
    }

    private void showCustomOilPidDialog() {
        EditText input = new EditText(activity);
        input.setText(Prefs.getCustomOilPid(activity));
        input.setHint("pl. 2203F3 vagy 221310 (üres = auto)");
        input.setTextColor(activity.getColor(R.color.v2_text));
        input.setHintTextColor(activity.getColor(R.color.v2_text_sec));
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        int pad = activity.dp(16);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Egyedi Ford Mode 22 olaj PID")
                .setMessage("Add meg a 6 karakteres hex PID-et (pl. 2203F3, 221310, 22F45C), vagy hagyd üresen az automatikus kereséshez.")
                .setView(input)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    Prefs.setCustomOilPid(activity, input.getText().toString());
                    VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                    if (svc != null) svc.requestRescanOil();
                    Toast.makeText(activity, "PID mentve, újraszkennelés…", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showBtDevicePicker(boolean doActiveScan) {
        String[] missing = ObdDiscovery.getMissingPermissions(activity);
        if (missing.length > 0) {
            activity.requestPermissions(missing, REQ_BT_CONNECT);
            return;
        }
        BluetoothAdapter adapter = ObdDiscovery.getAdapter(activity);
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(activity, "Bluetooth bekapcsolása…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                ObdDiscovery.ensureBluetoothEnabled(activity, 5000L);
                mainHandler.post(() -> showBtDevicePicker(doActiveScan));
            }, "bt-enable").start();
            return;
        }

        if (doActiveScan) {
            Toast.makeText(activity, "OBD2 adapter keresése (Classic + BLE)…", Toast.LENGTH_LONG).show();
            new Thread(() -> {
                List<ObdDiscovery.Candidate> found = ObdDiscovery.collectCandidates(activity, true);
                mainHandler.post(() -> presentCandidateDialog(found));
            }, "obd-live-scan").start();
            return;
        }

        presentCandidateDialog(ObdDiscovery.collectCandidates(activity, false));
    }

    private void presentCandidateDialog(List<ObdDiscovery.Candidate> candidates) {
        List<String> labels = new ArrayList<>();
        List<String> addrs = new ArrayList<>();
        List<String> names = new ArrayList<>();

        labels.add("Automatikus (OBD|| / Vgate / ELM327 / BLE)");
        addrs.add("");
        names.add("");

        for (ObdDiscovery.Candidate c : candidates) {
            labels.add(c.name + " [" + c.sourceTag + "]  •  " + c.address);
            addrs.add(c.address);
            names.add(c.name);
        }

        labels.add("🔍 Élő keresés indítása (Classic + BLE)");
        addrs.add("__SCAN__");
        names.add("");

        labels.add("⌨️ MAC cím kézi megadása…");
        addrs.add("__MANUAL__");
        names.add("");

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("OBD2 adapter (Párosítva ≠ Connected!)")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    String addr = addrs.get(which);
                    if ("__SCAN__".equals(addr)) {
                        showBtDevicePicker(true);
                        return;
                    }
                    if ("__MANUAL__".equals(addr)) {
                        showManualMacDialog();
                        return;
                    }
                    Prefs.setObdBtAddress(activity, addr);
                    Prefs.setObdBtName(activity, names.get(which));
                    Prefs.setObdTransportChannel(activity, -1);
                    Prefs.setObdMacLocked(activity, !addr.isEmpty());
                    Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_OBD);
                    VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                    if (svc != null) svc.triggerReconnect(addr.isEmpty());
                    Toast.makeText(activity, addr.isEmpty()
                            ? "Automatikus keresés bekapcsolva"
                            : "🔒 Fix MAC zárolva: " + names.get(which), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showManualMacDialog() {
        EditText input = new EditText(activity);
        input.setText(Prefs.getObdBtAddress(activity));
        input.setHint("AA:BB:CC:DD:EE:FF");
        input.setTextColor(activity.getColor(R.color.v2_text));
        input.setHintTextColor(activity.getColor(R.color.v2_text_sec));
        input.setSingleLine(true);
        int pad = activity.dp(16);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("OBD2 adapter MAC cím")
                .setMessage("Add meg az OBD adapter Bluetooth MAC címét (pl. 00:1D:A5:68:98:8B).")
                .setView(input)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    String norm = ObdDiscovery.normalizeMac(input.getText().toString());
                    if (norm == null) {
                        Toast.makeText(activity, "Érvénytelen MAC cím!", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Prefs.setObdBtAddress(activity, norm);
                    Prefs.setObdBtName(activity, "Fix OBD2");
                    Prefs.setObdTransportChannel(activity, -1);
                    Prefs.setObdMacLocked(activity, true);
                    Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_OBD);
                    VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
                    if (svc != null) svc.triggerReconnect(false);
                    Toast.makeText(activity, "🔒 Fix MAC zárolva: " + norm, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void openHeadUnitBtSettings() {
        VehicleTelemetryService svc = VehicleTelemetryService.getInstance();
        if (svc != null) svc.notifyExternalAppLaunching(false);
        Toast.makeText(activity, "Tipp: OBD adaptereknél normális, hogy nincs 'Connected' – elég párosítani!", Toast.LENGTH_LONG).show();
        try {
            Intent qfBt = activity.getPackageManager().getLaunchIntentForPackage("com.qf.bluetooth");
            if (qfBt != null) {
                activity.startActivity(qfBt);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            activity.startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
        } catch (Throwable ignored) {
        }
    }

    private static float smoothLerp(float cur, float target, float dt, float rate) {
        if (Float.isNaN(target)) return Float.NaN;
        if (Float.isNaN(cur)) return target;
        float alpha = Math.min(1f, dt * rate);
        float next = cur + (target - cur) * alpha;
        return Math.abs(target - next) < 0.08f ? target : next;
    }

    private static void setNumCard(TextView tv, float val, int decimals) {
        if (tv == null) return;
        if (Float.isNaN(val)) tv.setText("—");
        else if (decimals <= 0) tv.setText(String.valueOf(Math.round(val)));
        else tv.setText(String.format(Locale.US, "%." + decimals + "f", val));
    }

    private static String hbText(Boolean hb) {
        return hb == null ? "—" : (hb ? "BE" : "KI");
    }

    private static String formatDoors(int bits) {
        if (bits < 0) return "—";
        if (bits == 0) return "Zárva";
        return Integer.bitCount(bits & 0xFC) + " nyitva";
    }
}
