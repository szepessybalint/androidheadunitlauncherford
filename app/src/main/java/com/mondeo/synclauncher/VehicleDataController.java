package com.mondeo.synclauncher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputFilter;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Unified telemetry controller for the Vehicle Information screen (v2.3).
 * Uses the dedicated high-speed YMOBD B02-V direct Bluetooth OBD2 client
 * alongside Ossuret S6 QF001 MCU/CAN data and optional Demo simulation,
 * with a 30 Hz UI smoothing ticker for OEM factory-cluster smoothness.
 */
public final class VehicleDataController implements QfMcuBridge.Listener {
    public static final int REQ_BT_CONNECT = 2201;

    private static final String ACTION_DATA_SHARE = "com.qf.vehicle.action.DATA_SHARE";
    private static final String EXTRA_DATA_SHARE = "extra_DATA_SHARE";
    private static final int SHARE_MAGIC = 0x2E;
    private static final int SHARE_BODY = 2;
    private static final int SHARE_DOORS = 3;
    private static final long UI_TICK_MS = 33L; // ~30 Hz smooth bottom cards & demo loop

    private final Activity activity;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Elm327Client elmClient;

    private boolean isScreenActive = false;
    private boolean isResumed = false;
    private boolean shareReceiverRegistered = false;

    // Cached live values from MCU / CAN
    private volatile float mcuVolts = Float.NaN;
    private volatile Boolean mcuHandbrake = null;
    private volatile float canSpeed = Float.NaN;
    private volatile float canRpm = Float.NaN;
    private volatile float canFuel = Float.NaN;
    private volatile float canRange = Float.NaN;
    private volatile float canInstantCons = Float.NaN;
    private volatile int canDoorBits = -1;
    private volatile long canBodyAtMs = 0L;

    // Target values from YMOBD B02-V / Demo
    private volatile float obdRpm = Float.NaN;
    private volatile float obdBoost = Float.NaN;
    private volatile float obdMap = Float.NaN;
    private volatile float obdOil = Float.NaN;
    private volatile float obdCoolant = Float.NaN;
    private volatile float obdSpeed = Float.NaN;
    private volatile float obdVolts = Float.NaN;
    private volatile float obdLoad = Float.NaN;
    private volatile float obdIat = Float.NaN;
    private volatile float obdThrottle = Float.NaN;
    private volatile float obdFuel = Float.NaN;

    // Smoothed values for fast numeric bottom cards
    private float smoothSpeed = Float.NaN;
    private float smoothLoad = Float.NaN;
    private float smoothThrottle = Float.NaN;
    private float smoothMap = Float.NaN;
    private long lastUiTickMs = 0L;

    private volatile boolean elmConnected = false;
    private volatile String elmStatusLabel = "";
    private volatile String adapterName = "";
    private volatile float sampleHz = 0f;
    private volatile String oilSourceLabel = "";
    private volatile boolean hasPhysicalOil = false;

    // Peaks (reset on tap)
    private float peakBoostBar = Float.NaN;
    private float peakRpm = Float.NaN;
    private float peakSpeedKmh = Float.NaN;

    private boolean permPromptShownOnce = false;
    private volatile boolean ecuAwake = false;
    private volatile String transportLabel = "";
    private long demoStartMs = 0L;

    // Bound UI views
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
    private TextView tvLoad;
    private TextView tvLoadSub;
    private TextView tvIat;
    private TextView tvIatSub;
    private TextView tvThrottle;
    private TextView tvThrottleSub;
    private TextView tvFuel;
    private TextView tvFuelUnit;
    private TextView tvFuelSub;
    private TextView tvStatusCard;
    private TextView tvStatusSub;

    private final Runnable uiTicker = new Runnable() {
        @Override
        public void run() {
            if (!isScreenActive || !isResumed) {
                return;
            }
            if (Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(activity))) {
                updateDemoValues();
            }
            renderUi(true);
            mainHandler.postDelayed(this, UI_TICK_MS);
        }
    };

    private final BroadcastReceiver dataShareReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            byte[] data = intent.getByteArrayExtra(EXTRA_DATA_SHARE);
            if (data == null || data.length < 2 || (data[0] & 0xFF) != SHARE_MAGIC) {
                return;
            }
            int type = data[1] & 0xFF;
            if (type == SHARE_DOORS && data.length >= 3) {
                canDoorBits = data[2] & 0xFF;
            } else if (type == SHARE_BODY && data.length >= 20) {
                boolean allEmpty = true;
                for (int i = 2; i < data.length; i++) {
                    int b = data[i] & 0xFF;
                    if (b != 0 && b != 0xFF) {
                        allEmpty = false;
                        break;
                    }
                }
                if (allEmpty) return;
                Integer spd = uBE(data, 7, 2);
                Integer rpm = uBE(data, 9, 2);
                Float fuel = tenths(data, 11, 2);
                Float range = tenths(data, 18, 2);
                Float inst = data.length >= 53 ? tenths(data, 51, 2) : null;
                if (spd != null) canSpeed = spd;
                if (rpm != null) canRpm = rpm;
                if (fuel != null) canFuel = fuel;
                if (range != null) canRange = range;
                if (inst != null) canInstantCons = inst;
                canBodyAtMs = SystemClock.elapsedRealtime();
            }
        }
    };

    public VehicleDataController(Activity activity) {
        this.activity = activity;
        this.elmClient = new Elm327Client(activity, new Elm327Client.Callback() {
            @Override
            public void onStateChanged(boolean connected, String statusLabel) {
                elmConnected = connected;
                elmStatusLabel = statusLabel;
                if (!connected) {
                    sampleHz = 0f;
                }
                if (isScreenActive) {
                    mainHandler.post(() -> renderUi(false));
                }
            }

            @Override
            public void onReading(Elm327Client.Reading r) {
                if (Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(activity))) {
                    return;
                }
                if (!Float.isNaN(r.rpm)) obdRpm = r.rpm;
                if (!Float.isNaN(r.boostBar)) obdBoost = r.boostBar;
                if (!Float.isNaN(r.mapKpa)) obdMap = r.mapKpa;
                obdOil = r.oilTempC;
                if (!Float.isNaN(r.coolantTempC)) obdCoolant = r.coolantTempC;
                if (!Float.isNaN(r.speedKmh)) obdSpeed = r.speedKmh;
                if (!Float.isNaN(r.batteryVolts)) obdVolts = r.batteryVolts;
                if (!Float.isNaN(r.engineLoadPct)) obdLoad = r.engineLoadPct;
                if (!Float.isNaN(r.intakeTempC)) obdIat = r.intakeTempC;
                if (!Float.isNaN(r.throttlePct)) obdThrottle = r.throttlePct;
                if (!Float.isNaN(r.fuelPct)) obdFuel = r.fuelPct;
                if (r.adapterName != null && !r.adapterName.isEmpty()) adapterName = r.adapterName;
                if (r.transportLabel != null) transportLabel = r.transportLabel;
                ecuAwake = r.ecuAwake;
                sampleHz = r.sampleHz;
                oilSourceLabel = r.oilSourceLabel != null ? r.oilSourceLabel : "";
                hasPhysicalOil = r.hasPhysicalOilSensor;

                if (isScreenActive) {
                    mainHandler.post(() -> {
                        if (gaugeRpm != null && !Float.isNaN(obdRpm)) gaugeRpm.setValue(obdRpm);
                        if (gaugeBoost != null && !Float.isNaN(obdBoost)) gaugeBoost.setValue(obdBoost);
                        if (gaugeOil != null) gaugeOil.setValue(obdOil);
                    });
                }
            }
        });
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
        tvLoad = root.findViewById(R.id.tv_veh_load);
        tvLoadSub = root.findViewById(R.id.tv_veh_load_sub);
        tvIat = root.findViewById(R.id.tv_veh_iat);
        tvIatSub = root.findViewById(R.id.tv_veh_iat_sub);
        tvThrottle = root.findViewById(R.id.tv_veh_throttle);
        tvThrottleSub = root.findViewById(R.id.tv_veh_throttle_sub);
        tvFuel = root.findViewById(R.id.tv_veh_fuel);
        tvFuelUnit = root.findViewById(R.id.tv_veh_fuel_unit);
        tvFuelSub = root.findViewById(R.id.tv_veh_fuel_sub);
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
                if (!elmConnected) {
                    elmClient.triggerReconnect(true);
                    Toast.makeText(activity, "OBD|| / YMOBD aktív keresés indítva…", Toast.LENGTH_SHORT).show();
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
            btnDiag.setOnClickListener(v -> showDiagnosticsDialog());
            btnDiag.setOnLongClickListener(v -> {
                AppPickerDialog.show(activity, Slots.TORQUE, null);
                return true;
            });
        }

        View cardRpm = root.findViewById(R.id.card_gauge_rpm);
        if (cardRpm != null) {
            cardRpm.setOnClickListener(v -> {
                peakRpm = Float.NaN;
                renderUi(false);
                Toast.makeText(activity, "Max fordulatszám nullázva", Toast.LENGTH_SHORT).show();
            });
        }

        View cardBoost = root.findViewById(R.id.card_gauge_boost);
        if (cardBoost != null) {
            cardBoost.setOnClickListener(v -> {
                peakBoostBar = Float.NaN;
                renderUi(false);
                Toast.makeText(activity, "Csúcs turbónyomás nullázva", Toast.LENGTH_SHORT).show();
            });
        }

        View cardOil = root.findViewById(R.id.card_gauge_oil);
        if (cardOil != null) {
            cardOil.setOnClickListener(v -> showDiagnosticsDialog());
        }

        View cardStatus = root.findViewById(R.id.card_veh_status);
        if (cardStatus != null) {
            cardStatus.setOnClickListener(v -> showDiagnosticsDialog());
        }

        // Seed cached QF MCU values immediately
        QfMcuBridge mcu = QfMcuBridge.getInstance(activity);
        float lastV = mcu.getLastBatteryVolts();
        if (!Float.isNaN(lastV)) {
            mcuVolts = lastV;
        }
        Boolean lastHb = mcu.getLastHandbrake();
        if (lastHb != null) {
            mcuHandbrake = lastHb;
        }

        renderUi(false);
    }

    public void setScreenActive(boolean active) {
        this.isScreenActive = active;
        elmClient.setHighSpeedMode(active);
        if (active && isResumed) {
            demoStartMs = SystemClock.elapsedRealtime();
            lastUiTickMs = SystemClock.uptimeMillis();
            startTicker();
            if (!permPromptShownOnce && Prefs.VEH_SOURCE_OBD.equals(Prefs.getVehicleSource(activity))) {
                String[] missing = ObdDiscovery.getMissingPermissions(activity);
                if (missing.length > 0) {
                    permPromptShownOnce = true;
                    activity.requestPermissions(missing, REQ_BT_CONNECT);
                }
            }
            ensureClientRunningIfNeeded();
            renderUi(false);
        } else {
            stopTicker();
        }
    }

    public void onResume() {
        isResumed = true;
        QfMcuBridge mcu = QfMcuBridge.getInstance(activity);
        mcu.start();
        mcu.addListener(this);
        registerShareReceiver();

        elmClient.setHighSpeedMode(isScreenActive);
        ensureClientRunningIfNeeded();

        if (isScreenActive) {
            lastUiTickMs = SystemClock.uptimeMillis();
            startTicker();
            renderUi(false);
        }
    }

    public void onPause() {
        isResumed = false;
        stopTicker();
        // Release Bluetooth socket when launcher pauses so external OBD apps can connect cleanly
        elmClient.stop();
        elmConnected = false;
        unregisterShareReceiver();
        QfMcuBridge.getInstance(activity).removeListener(this);
    }

    public void onDestroy() {
        stopTicker();
        elmClient.stop();
        unregisterShareReceiver();
        QfMcuBridge.getInstance(activity).removeListener(this);
    }

    public void onBluetoothPermissionGranted() {
        if (isResumed) {
            ensureClientRunningIfNeeded();
            elmClient.triggerReconnect(true);
            renderUi(false);
        }
    }

    @Override
    public void onBatteryVoltage(float volts) {
        mcuVolts = volts;
        if (isScreenActive) {
            renderUi(false);
        }
    }

    @Override
    public void onHandbrake(boolean engaged) {
        mcuHandbrake = engaged;
        if (isScreenActive) {
            renderUi(false);
        }
    }

    private void ensureClientRunningIfNeeded() {
        if (!isResumed) return;
        if (Prefs.VEH_SOURCE_OBD.equals(Prefs.getVehicleSource(activity))) {
            if (!elmClient.isRunning() && Elm327Client.hasBtConnectPermission(activity)) {
                elmClient.start();
            }
        } else {
            elmClient.stop();
            elmConnected = false;
        }
    }

    private void startTicker() {
        mainHandler.removeCallbacks(uiTicker);
        mainHandler.post(uiTicker);
    }

    private void stopTicker() {
        mainHandler.removeCallbacks(uiTicker);
    }

    private void updateDemoValues() {
        float t = (SystemClock.elapsedRealtime() - demoStartMs) / 1000.0f;
        float cycle = t % 12f;
        float gearFactor;
        if (cycle < 3.5f) {
            gearFactor = cycle / 3.5f;
        } else if (cycle < 7.0f) {
            gearFactor = 0.35f + ((cycle - 3.5f) / 3.5f) * 0.65f;
        } else if (cycle < 10.2f) {
            gearFactor = 0.48f + ((cycle - 7.0f) / 3.2f) * 0.45f;
        } else {
            gearFactor = 0.93f * (1f - (cycle - 10.2f) / 1.8f);
        }
        obdRpm = 840f + gearFactor * 3360f;
        obdBoost = -0.25f + Math.max(0f, gearFactor - 0.15f) * 1.92f;
        obdMap = 101f + obdBoost * 100f;
        obdOil = 91f + (float) Math.sin(t * 0.12f) * 3.5f;
        obdCoolant = 89f + (float) Math.sin(t * 0.08f) * 1.8f;
        obdSpeed = 12f + (cycle < 10.2f ? (cycle / 10.2f) * 104f : (1f - (cycle - 10.2f) / 1.8f) * 104f);
        obdVolts = 14.3f + (float) Math.sin(t * 0.4f) * 0.1f;
        obdLoad = 18f + gearFactor * 68f;
        obdIat = 28f + gearFactor * 14f;
        obdThrottle = 8f + gearFactor * 74f;
        obdFuel = 64f;
        sampleHz = 28.0f;
        oilSourceLabel = "DEMÓ";
        hasPhysicalOil = true;
    }

    private void renderUi(boolean fromTick) {
        if (gaugeRpm == null) {
            return;
        }

        long nowUp = SystemClock.uptimeMillis();
        float dt = (lastUiTickMs == 0L) ? 0.033f : Math.min(0.1f, Math.max(0.005f, (nowUp - lastUiTickMs) / 1000.0f));
        if (fromTick) {
            lastUiTickMs = nowUp;
        }

        boolean isDemo = Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(activity));
        boolean canFresh = (SystemClock.elapsedRealtime() - canBodyAtMs) < 10_000L;

        float rpm = !Float.isNaN(obdRpm) ? obdRpm : (canFresh ? canRpm : Float.NaN);
        float boost = obdBoost;
        float oil = obdOil;
        float coolant = obdCoolant;
        float targetSpeed = !Float.isNaN(obdSpeed) ? obdSpeed : (canFresh ? canSpeed : Float.NaN);
        float volts = !Float.isNaN(obdVolts) ? obdVolts : mcuVolts;
        float targetLoad = obdLoad;
        float iat = obdIat;
        float targetThrottle = obdThrottle;
        float fuel = !Float.isNaN(obdFuel) ? obdFuel : canFuel;

        // Smooth fast bottom metric cards at 30 Hz
        smoothSpeed = smoothLerp(smoothSpeed, targetSpeed, dt, 10f);
        smoothLoad = smoothLerp(smoothLoad, targetLoad, dt, 10f);
        smoothThrottle = smoothLerp(smoothThrottle, targetThrottle, dt, 12f);
        smoothMap = smoothLerp(smoothMap, obdMap, dt, 10f);

        if (!Float.isNaN(rpm) && (Float.isNaN(peakRpm) || rpm > peakRpm)) {
            peakRpm = rpm;
        }
        if (!Float.isNaN(boost) && (Float.isNaN(peakBoostBar) || boost > peakBoostBar)) {
            peakBoostBar = boost;
        }
        if (!Float.isNaN(targetSpeed) && (Float.isNaN(peakSpeedKmh) || targetSpeed > peakSpeedKmh)) {
            peakSpeedKmh = targetSpeed;
        }

        // Status pill with live Hz
        int dotRes = R.drawable.v2_dot_gray;
        String statusText;
        if (isDemo) {
            dotRes = R.drawable.v2_dot_blue;
            statusText = activity.getString(R.string.veh_status_demo);
        } else if (elmConnected) {
            String name = adapterName.isEmpty() ? "OBD2" : adapterName;
            if (!ecuAwake) {
                dotRes = R.drawable.v2_dot_amber;
                statusText = name + " • Gyújtásra vár";
            } else {
                dotRes = R.drawable.v2_dot_green;
                if (sampleHz >= 1.0f) {
                    statusText = String.format(Locale.US, "%s • %.0f Hz", name, sampleHz);
                } else {
                    statusText = name + (transportLabel.isEmpty() ? " • aktív" : " • " + transportLabel);
                }
            }
        } else if (!Float.isNaN(mcuVolts) || canFresh) {
            dotRes = R.drawable.v2_dot_amber;
            statusText = !elmStatusLabel.isEmpty() ? elmStatusLabel : "QF MCU / CAN aktív";
        } else if (!elmStatusLabel.isEmpty()) {
            dotRes = R.drawable.v2_dot_amber;
            statusText = elmStatusLabel;
        } else {
            dotRes = R.drawable.v2_dot_gray;
            statusText = activity.getString(R.string.veh_status_waiting);
        }
        if (dotStatus != null) dotStatus.setBackgroundResource(dotRes);
        if (tvStatus != null) tvStatus.setText(statusText);

        // Hero gauges (smooth 60 FPS spring interpolation inside ArcGaugeView)
        gaugeRpm.setValue(rpm);
        gaugeRpm.setSubText(Float.isNaN(peakRpm) ? "érintés: nullázás"
                : String.format(Locale.US, "csúcs: %d rpm", Math.round(peakRpm / 10f) * 10));

        gaugeBoost.setValue(boost);
        gaugeBoost.setSubText(Float.isNaN(peakBoostBar) ? "érintés: nullázás"
                : String.format(Locale.US, "csúcs: %+.2f bar", peakBoostBar));

        gaugeOil.setValue(oil);
        if (Float.isNaN(oil)) {
            gaugeOil.setSubText("érintés: diagnosztika");
        } else {
            String tempState = oil < 70f ? "Hideg" : (oil <= 115f ? "Üzemi" : "Magas!");
            if (oilSourceLabel.isEmpty()) {
                gaugeOil.setSubText(tempState + " hőfok");
            } else {
                gaugeOil.setSubText(tempState + " • " + oilSourceLabel);
            }
        }

        // Bottom 8 cards
        setNumCard(tvCoolant, coolant, 0);
        if (Float.isNaN(coolant)) {
            tvCoolantSub.setText("OBD2");
            tvCoolant.setTextColor(activity.getColor(R.color.v2_text));
        } else if (coolant < 70f) {
            tvCoolantSub.setText("Melegedés alatt");
            tvCoolant.setTextColor(0xFF5AC8FA);
        } else if (coolant <= 105f) {
            tvCoolantSub.setText("Optimális");
            tvCoolant.setTextColor(activity.getColor(R.color.v2_green));
        } else {
            tvCoolantSub.setText("Túlmelegedés!");
            tvCoolant.setTextColor(activity.getColor(R.color.v2_red));
        }

        setNumCard(tvSpeed, smoothSpeed, 0);
        tvSpeedSub.setText(Float.isNaN(peakSpeedKmh) ? "OBD2 / CAN"
                : String.format(Locale.US, "max: %d km/h", Math.round(peakSpeedKmh)));

        setNumCard(tvVolts, volts, 1);
        if (Float.isNaN(volts)) {
            tvVoltsSub.setText("MCU / OBD2");
            tvVolts.setTextColor(activity.getColor(R.color.v2_text));
        } else if (volts >= 13.4f) {
            tvVoltsSub.setText("Töltés aktív" + (!Float.isNaN(obdVolts) ? " (OBD)" : " (MCU)"));
            tvVolts.setTextColor(activity.getColor(R.color.v2_green));
        } else if (volts >= 12.0f) {
            tvVoltsSub.setText("Akkumulátor OK" + (!Float.isNaN(obdVolts) ? " (OBD)" : " (MCU)"));
            tvVolts.setTextColor(activity.getColor(R.color.v2_text));
        } else {
            tvVoltsSub.setText("Alacsony feszültség!");
            tvVolts.setTextColor(activity.getColor(R.color.v2_red));
        }

        setNumCard(tvLoad, smoothLoad, 0);
        tvLoadSub.setText(Float.isNaN(smoothMap) ? "MAP: — kPa"
                : String.format(Locale.US, "MAP: %d kPa", Math.round(smoothMap)));

        setNumCard(tvIat, iat, 0);
        tvIatSub.setText("Szívócső (IAT)");

        setNumCard(tvThrottle, smoothThrottle, 0);
        tvThrottleSub.setText("Gázpedál / Szelep");

        boolean fuelIsLiters = Float.isNaN(obdFuel) && !Float.isNaN(canFuel);
        setNumCard(tvFuel, fuel, fuelIsLiters ? 1 : 0);
        tvFuelUnit.setText(fuelIsLiters ? "L" : "%");
        if (!Float.isNaN(canRange)) {
            tvFuelSub.setText(String.format(Locale.US, "Hatótáv: %.0f km", canRange));
        } else if (!Float.isNaN(canInstantCons)) {
            tvFuelSub.setText(String.format(Locale.US, "Fogyasztás: %.1f L/100", canInstantCons));
        } else {
            tvFuelSub.setText("Hatótáv: —");
        }

        String hbStr = mcuHandbrake == null ? "—" : (mcuHandbrake ? "BE" : "KI");
        String doorStr = formatDoors(canDoorBits);
        if (canDoorBits > 0) {
            tvStatusCard.setText("Nyitott ajtó");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_yellow));
        } else if (Boolean.TRUE.equals(mcuHandbrake)) {
            tvStatusCard.setText("Kézifék behúzva");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_yellow));
        } else if (elmConnected || isDemo) {
            tvStatusCard.setText("Kapcsolódva");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_green));
        } else {
            tvStatusCard.setText("Készenlét");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_text_sec));
        }
        tvStatusSub.setText("Kézifék: " + hbStr + " • Ajtók: " + doorStr);
    }

    private void showSourceDialog() {
        String cur = Prefs.getVehicleSource(activity);
        String oilMode = Prefs.getOilMode(activity);
        String btName = Prefs.getObdBtName(activity);
        String savedMac = ObdDiscovery.normalizeMac(Prefs.getObdBtAddress(activity));
        boolean macLocked = Prefs.isObdMacLocked(activity) && savedMac != null;
        String btLabel = btName.isEmpty() ? "Automatikus (OBD|| / Vgate / YMOBD)" : btName;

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
                "PID Diagnosztika & Sebesség",
                "Fejegység Bluetooth beállítások",
                "Csúcsértékek nullázása"
        };

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("OBD2 beállítások")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_OBD);
                            clearObdValues();
                            String[] missing = ObdDiscovery.getMissingPermissions(activity);
                            if (missing.length > 0) {
                                activity.requestPermissions(missing, REQ_BT_CONNECT);
                            } else {
                                elmClient.stop();
                                elmClient.start();
                            }
                            renderUi(false);
                            break;
                        case 1:
                            Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_DEMO);
                            elmClient.stop();
                            elmConnected = false;
                            demoStartMs = SystemClock.elapsedRealtime();
                            peakBoostBar = Float.NaN;
                            peakRpm = Float.NaN;
                            peakSpeedKmh = Float.NaN;
                            renderUi(false);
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
                            if (Prefs.OIL_MODE_SENSOR_ONLY.equals(nextMode) && !hasPhysicalOil) {
                                obdOil = Float.NaN;
                            }
                            Toast.makeText(activity, Prefs.OIL_MODE_AUTO.equals(nextMode)
                                    ? "Olajhőfok: Szenzor / CHT / Motorhő modell"
                                    : "Olajhőfok: Csak fizikai OBD2 szenzor", Toast.LENGTH_SHORT).show();
                            renderUi(false);
                            break;
                        case 5:
                            showCustomOilPidDialog();
                            break;
                        case 6:
                            showDiagnosticsDialog();
                            break;
                        case 7:
                            openHeadUnitBtSettings();
                            break;
                        case 8:
                            peakBoostBar = Float.NaN;
                            peakRpm = Float.NaN;
                            peakSpeedKmh = Float.NaN;
                            renderUi(false);
                            break;
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleFixedMacLock() {
        String savedMac = ObdDiscovery.normalizeMac(Prefs.getObdBtAddress(activity));
        boolean currentlyLocked = Prefs.isObdMacLocked(activity) && savedMac != null;
        if (currentlyLocked) {
            new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Fix MAC zárolás aktív")
                    .setMessage("Jelenleg csak ehhez az adapterhez kapcsolódik keresés nélkül:\n"
                            + Prefs.getObdBtName(activity) + " (" + savedMac + ")")
                    .setPositiveButton("MAC módosítása", (d, w) -> showBtDevicePicker(false))
                    .setNeutralButton("Zárolás feloldása", (d, w) -> {
                        Prefs.setObdMacLocked(activity, false);
                        Toast.makeText(activity, "Fix MAC zárolás kikapcsolva (automatikus keresés).", Toast.LENGTH_SHORT).show();
                        elmClient.triggerReconnect(false);
                    })
                    .setNegativeButton("Bezárás", null)
                    .show();
        } else if (savedMac != null) {
            Prefs.setObdMacLocked(activity, true);
            String label = Prefs.getObdBtName(activity);
            if (label.isEmpty()) label = savedMac;
            Toast.makeText(activity, "🔒 Zárolva erre: " + label + " (" + savedMac + ")", Toast.LENGTH_LONG).show();
            elmClient.triggerReconnect(false);
        } else {
            showBtDevicePicker(false);
        }
    }

    private void showDiagnosticsDialog() {
        String msg = elmClient.getDiagnosticsText();
        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("PID Diagnosztika & Sebesség")
                .setMessage(msg)
                .setPositiveButton("Újraszkennelés", (d, w) -> {
                    elmClient.requestRescanOil();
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
        int pad = Math.round(activity.getResources().getDisplayMetrics().density * 16);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Egyedi Ford Mode 22 olaj PID")
                .setMessage("Add meg a 6 karakteres hex PID-et (pl. 2203F3, 221310, 22F45C), vagy hagyd üresen az automatikus kereséshez.")
                .setView(input)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    Prefs.setCustomOilPid(activity, input.getText().toString());
                    elmClient.requestRescanOil();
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
            Toast.makeText(activity, "OBD|| / YMOBD keresése (Classic + BLE)…", Toast.LENGTH_LONG).show();
            new Thread(() -> {
                List<ObdDiscovery.Candidate> found = ObdDiscovery.collectCandidates(activity, true);
                mainHandler.post(() -> presentCandidateDialog(found));
            }, "obd-live-scan").start();
            return;
        }

        List<ObdDiscovery.Candidate> paired = ObdDiscovery.collectCandidates(activity, false);
        presentCandidateDialog(paired);
    }

    private void presentCandidateDialog(List<ObdDiscovery.Candidate> candidates) {
        List<String> labels = new ArrayList<>();
        List<String> addrs = new ArrayList<>();
        List<String> names = new ArrayList<>();

        labels.add("Automatikus (OBD|| / YMOBD / QF-BT / BLE)");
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
                    elmClient.triggerReconnect(addr.isEmpty());
                    Toast.makeText(activity, addr.isEmpty()
                            ? "Automatikus keresés bekapcsolva"
                            : "🔒 Fix MAC zárolva: " + names.get(which),
                            Toast.LENGTH_SHORT).show();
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
        int pad = Math.round(activity.getResources().getDisplayMetrics().density * 16);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("OBD2 adapter MAC cím")
                .setMessage("Add meg az OBD|| adapter Bluetooth MAC címét (pl. 00:1D:A5:68:98:8B). Ezt a fejegység BT menüjében láthatod.")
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
                    elmClient.triggerReconnect(false);
                    Toast.makeText(activity, "🔒 Fix MAC zárolva: " + norm, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void openHeadUnitBtSettings() {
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

    private void clearObdValues() {
        obdRpm = Float.NaN;
        obdBoost = Float.NaN;
        obdMap = Float.NaN;
        obdOil = Float.NaN;
        obdCoolant = Float.NaN;
        obdSpeed = Float.NaN;
        obdVolts = Float.NaN;
        obdLoad = Float.NaN;
        obdIat = Float.NaN;
        obdThrottle = Float.NaN;
        obdFuel = Float.NaN;
        smoothSpeed = Float.NaN;
        smoothLoad = Float.NaN;
        smoothThrottle = Float.NaN;
        smoothMap = Float.NaN;
        oilSourceLabel = "";
        hasPhysicalOil = false;
        sampleHz = 0f;
    }

    private void registerShareReceiver() {
        if (shareReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter(ACTION_DATA_SHARE);
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(dataShareReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            activity.registerReceiver(dataShareReceiver, filter);
        }
        shareReceiverRegistered = true;
    }

    private void unregisterShareReceiver() {
        if (!shareReceiverRegistered) {
            return;
        }
        try {
            activity.unregisterReceiver(dataShareReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        shareReceiverRegistered = false;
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
        if (Float.isNaN(val)) {
            tv.setText("—");
        } else if (decimals <= 0) {
            tv.setText(String.valueOf(Math.round(val)));
        } else {
            tv.setText(String.format(Locale.US, "%." + decimals + "f", val));
        }
    }

    private static String formatDoors(int bits) {
        if (bits < 0) return "—";
        if (bits == 0) return "Zárva";
        int count = Integer.bitCount(bits & 0xFC);
        return count + " nyitva";
    }

    private static Integer uBE(byte[] d, int off, int n) {
        if (off + n > d.length) return null;
        int v = 0;
        for (int k = 0; k < n; k++) {
            v = (v << 8) | (d[off + k] & 0xFF);
        }
        int allOnes = (1 << (8 * n)) - 1;
        return v == allOnes ? null : v;
    }

    private static Float tenths(byte[] d, int off, int n) {
        Integer v = uBE(d, off, n);
        return v == null ? null : v / 10.0f;
    }
}
