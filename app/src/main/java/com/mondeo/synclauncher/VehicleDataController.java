package com.mondeo.synclauncher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import org.prowl.torque.remote.ITorqueService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Unified telemetry controller for the Vehicle Information screen.
 * Combines 4 live sources without root:
 *   1) Torque Pro Remote AIDL service (org.prowl.torque.remote.ITorqueService)
 *   2) Direct Bluetooth Classic ELM327 OBD2 SPP client (Elm327Client)
 *   3) Ossuret S6 / QF001 built-in MCU (battery volts, handbrake) + CAN-bus DATA_SHARE
 *   4) Optional Demo Mode simulation (for parked preview)
 */
public final class VehicleDataController implements QfMcuBridge.Listener {
    public static final int REQ_BT_CONNECT = 2201;

    private static final String ACTION_DATA_SHARE = "com.qf.vehicle.action.DATA_SHARE";
    private static final String EXTRA_DATA_SHARE = "extra_DATA_SHARE";
    private static final int SHARE_MAGIC = 0x2E;
    private static final int SHARE_BODY = 2;
    private static final int SHARE_DOORS = 3;

    private static final String TORQUE_ACTION = "org.prowl.torque.remote.ITorqueService";
    private static final String[] TORQUE_PACKAGES = {"org.prowl.torque", "org.prowl.torquefree"};

    private static final class TorquePidMap {
        String rpm;
        String speed;
        String coolant;
        String oilTemp;
        String oilUnit = "c";
        String boost;
        String boostUnit = "bar";
        String map;
        String mapUnit = "kpa";
        String baro;
        String load;
        String iat;
        String throttle;
        String fuel;
        String voltsCtrl;
        String voltsAdapter;
        boolean scanned = false;
        long lastScanMs = 0L;
    }

    private final Activity activity;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ScheduledExecutorService poller;
    private Elm327Client elmClient;

    private boolean isScreenActive = false;
    private boolean isResumed = false;
    private boolean shareReceiverRegistered = false;

    // Torque AIDL state
    private volatile ITorqueService torqueService = null;
    private boolean torqueBound = false;
    private boolean torqueConnectedToEcu = false;
    private String torqueBoundPkg = "";
    private String torqueProtocol = "";
    private final TorquePidMap pidMap = new TorquePidMap();
    private long lastTorqueBindAttemptMs = 0L;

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

    // Cached live values from Torque / ELM / Demo
    private volatile float obdRpm = Float.NaN;
    private volatile float obdBoost = Float.NaN;
    private volatile float obdMap = Float.NaN;
    private volatile float obdBaro = 101.3f;
    private volatile float obdOil = Float.NaN;
    private volatile float obdCoolant = Float.NaN;
    private volatile float obdSpeed = Float.NaN;
    private volatile float obdVolts = Float.NaN;
    private volatile float obdLoad = Float.NaN;
    private volatile float obdIat = Float.NaN;
    private volatile float obdThrottle = Float.NaN;
    private volatile float obdFuel = Float.NaN;
    private volatile String elmStatusLabel = "";
    private volatile boolean elmConnected = false;
    private volatile String elmProtocol = "";
    private volatile String oilPidSource = "";

    // Peaks (reset on tap)
    private float peakBoostBar = Float.NaN;
    private float peakRpm = Float.NaN;
    private float peakSpeedKmh = Float.NaN;

    // Demo mode state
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

    private final ServiceConnection torqueConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            torqueService = ITorqueService.Stub.asInterface(service);
            pidMap.scanned = false;
            pidMap.lastScanMs = 0L;
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            torqueService = null;
            torqueConnectedToEcu = false;
            torqueBound = false;
            pidMap.scanned = false;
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
                    elmProtocol = "";
                }
                mainHandler.post(VehicleDataController.this::renderUi);
            }

            @Override
            public void onReading(Elm327Client.Reading r) {
                if (torqueConnectedToEcu && !Prefs.VEH_SOURCE_ELM.equals(Prefs.getVehicleSource(activity))) {
                    return;
                }
                if (!Float.isNaN(r.rpm)) obdRpm = r.rpm;
                if (!Float.isNaN(r.boostBar)) obdBoost = r.boostBar;
                if (!Float.isNaN(r.mapKpa)) obdMap = r.mapKpa;
                if (!Float.isNaN(r.baroKpa)) obdBaro = r.baroKpa;
                if (!Float.isNaN(r.oilTempC)) obdOil = r.oilTempC;
                if (!Float.isNaN(r.coolantTempC)) obdCoolant = r.coolantTempC;
                if (!Float.isNaN(r.speedKmh)) obdSpeed = r.speedKmh;
                if (!Float.isNaN(r.batteryVolts)) obdVolts = r.batteryVolts;
                if (!Float.isNaN(r.engineLoadPct)) obdLoad = r.engineLoadPct;
                if (!Float.isNaN(r.intakeTempC)) obdIat = r.intakeTempC;
                if (!Float.isNaN(r.throttlePct)) obdThrottle = r.throttlePct;
                if (!Float.isNaN(r.fuelPct)) obdFuel = r.fuelPct;
                if (r.protocol != null && !r.protocol.isEmpty()) elmProtocol = r.protocol;
                if (r.oilPidUsed != null && !r.oilPidUsed.isEmpty()) oilPidSource = r.oilPidUsed;
                mainHandler.post(VehicleDataController.this::renderUi);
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

        View btnSource = root.findViewById(R.id.btn_vehicle_source);
        if (btnSource != null) {
            btnSource.setOnClickListener(v -> showSourceDialog());
        }

        View btnTorque = root.findViewById(R.id.btn_vehicle_torque);
        if (btnTorque != null) {
            btnTorque.setOnClickListener(v -> {
                // Release direct Bluetooth socket first so Torque can claim the ELM327 adapter
                elmClient.stop();
                elmConnected = false;
                AppResolver.launchSlotOrPick(activity, Slots.TORQUE, null);
            });
        }

        View cardRpm = root.findViewById(R.id.card_gauge_rpm);
        if (cardRpm != null) {
            cardRpm.setOnClickListener(v -> {
                peakRpm = Float.NaN;
                renderUi();
                Toast.makeText(activity, "Max fordulatszám nullázva", Toast.LENGTH_SHORT).show();
            });
        }

        View cardBoost = root.findViewById(R.id.card_gauge_boost);
        if (cardBoost != null) {
            cardBoost.setOnClickListener(v -> {
                peakBoostBar = Float.NaN;
                renderUi();
                Toast.makeText(activity, "Csúcs turbónyomás nullázva", Toast.LENGTH_SHORT).show();
            });
        }

        View cardOil = root.findViewById(R.id.card_gauge_oil);
        if (cardOil != null) {
            cardOil.setOnClickListener(v -> {
                if (Float.isNaN(getEffectiveOil())) {
                    showFordOilTipDialog();
                }
            });
        }

        View cardStatus = root.findViewById(R.id.card_veh_status);
        if (cardStatus != null) {
            cardStatus.setOnClickListener(v -> showSourceDialog());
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

        renderUi();
    }

    public void setScreenActive(boolean active) {
        this.isScreenActive = active;
        if (active && isResumed) {
            startTelemetry();
            renderUi();
        } else if (!active) {
            stopTelemetry();
        }
    }

    public void onResume() {
        isResumed = true;
        QfMcuBridge mcu = QfMcuBridge.getInstance(activity);
        mcu.start();
        mcu.addListener(this);
        registerShareReceiver();
        if (isScreenActive) {
            startTelemetry();
            renderUi();
        }
    }

    public void onPause() {
        isResumed = false;
        stopTelemetry();
        unregisterShareReceiver();
        QfMcuBridge.getInstance(activity).removeListener(this);
    }

    public void onDestroy() {
        stopTelemetry();
        unbindTorque();
        unregisterShareReceiver();
        QfMcuBridge.getInstance(activity).removeListener(this);
    }

    public void onBluetoothPermissionGranted() {
        if (isScreenActive && isResumed) {
            String src = Prefs.getVehicleSource(activity);
            if (Prefs.VEH_SOURCE_ELM.equals(src) || (Prefs.VEH_SOURCE_AUTO.equals(src) && !torqueConnectedToEcu)) {
                elmClient.start();
            }
            showBtDevicePicker();
        }
    }

    @Override
    public void onBatteryVoltage(float volts) {
        mcuVolts = volts;
        if (isScreenActive) {
            renderUi();
        }
    }

    @Override
    public void onHandbrake(boolean engaged) {
        mcuHandbrake = engaged;
        if (isScreenActive) {
            renderUi();
        }
    }

    private void startTelemetry() {
        if (poller != null) {
            return;
        }
        demoStartMs = SystemClock.elapsedRealtime();
        poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "vehicle-telemetry");
            t.setDaemon(true);
            return t;
        });
        poller.scheduleWithFixedDelay(this::pollTick, 0L, 250L, TimeUnit.MILLISECONDS);
    }

    private void stopTelemetry() {
        if (poller != null) {
            poller.shutdownNow();
            poller = null;
        }
        elmClient.stop();
        elmConnected = false;
        unbindTorque();
    }

    private void pollTick() {
        String mode = Prefs.getVehicleSource(activity);
        if (Prefs.VEH_SOURCE_DEMO.equals(mode)) {
            elmClient.stop();
            elmConnected = false;
            unbindTorque();
            updateDemoValues();
            mainHandler.post(this::renderUi);
            return;
        }

        if (Prefs.VEH_SOURCE_TORQUE.equals(mode) || Prefs.VEH_SOURCE_AUTO.equals(mode)) {
            pollTorque();
        } else {
            unbindTorque();
            torqueConnectedToEcu = false;
        }

        boolean wantElm = Prefs.VEH_SOURCE_ELM.equals(mode)
                || (Prefs.VEH_SOURCE_AUTO.equals(mode) && !torqueConnectedToEcu);

        if (wantElm) {
            if (!elmClient.isRunning() && Elm327Client.hasBtConnectPermission(activity)) {
                elmClient.start();
            }
        } else if (elmClient.isRunning()) {
            elmClient.stop();
            elmConnected = false;
        }

        mainHandler.post(this::renderUi);
    }

    private void pollTorque() {
        long now = SystemClock.elapsedRealtime();
        ITorqueService svc = torqueService;
        if (svc == null) {
            if (now - lastTorqueBindAttemptMs >= 4000L) {
                lastTorqueBindAttemptMs = now;
                mainHandler.post(this::tryBindTorque);
            }
            torqueConnectedToEcu = false;
            return;
        }

        try {
            boolean connected = svc.isConnectedToECU();
            torqueConnectedToEcu = connected;
            if (!connected) {
                return;
            }

            if (!pidMap.scanned || (pidMap.oilTemp == null && now - pidMap.lastScanMs > 20_000L)) {
                scanTorquePids(svc);
                pidMap.lastScanMs = now;
                pidMap.scanned = true;
            }

            try {
                String pName = svc.getProtocolName();
                if (pName != null && !pName.trim().isEmpty()) {
                    torqueProtocol = pName.trim();
                }
            } catch (RemoteException ignored) {
            }

            List<String> queryIds = new ArrayList<>();
            addIfSet(queryIds, pidMap.rpm);
            addIfSet(queryIds, pidMap.speed);
            addIfSet(queryIds, pidMap.coolant);
            addIfSet(queryIds, pidMap.oilTemp);
            addIfSet(queryIds, pidMap.boost);
            addIfSet(queryIds, pidMap.map);
            addIfSet(queryIds, pidMap.baro);
            addIfSet(queryIds, pidMap.load);
            addIfSet(queryIds, pidMap.iat);
            addIfSet(queryIds, pidMap.throttle);
            addIfSet(queryIds, pidMap.fuel);
            addIfSet(queryIds, pidMap.voltsCtrl);
            addIfSet(queryIds, pidMap.voltsAdapter);

            if (queryIds.isEmpty()) {
                return;
            }

            String[] arr = queryIds.toArray(new String[0]);
            float[] vals = svc.getPIDValues(arr);
            if (vals == null || vals.length != arr.length) {
                return;
            }

            float mapVal = Float.NaN;
            float baroVal = obdBaro;
            float boostVal = Float.NaN;
            float vCtrl = Float.NaN;
            float vAdp = Float.NaN;

            for (int i = 0; i < arr.length; i++) {
                String id = arr[i];
                float v = vals[i];
                if (Float.isNaN(v) || Float.isInfinite(v)) {
                    continue;
                }
                if (id.equals(pidMap.rpm)) {
                    if (v >= 0f && v <= 9000f) obdRpm = v;
                } else if (id.equals(pidMap.speed)) {
                    if (v >= 0f && v <= 350f) obdSpeed = v;
                } else if (id.equals(pidMap.coolant)) {
                    float c = toCelsius(v, "c");
                    if (c >= -40f && c <= 160f) obdCoolant = c;
                } else if (id.equals(pidMap.oilTemp)) {
                    float c = toCelsius(v, pidMap.oilUnit);
                    if (c >= -40f && c <= 180f) {
                        obdOil = c;
                        oilPidSource = "Torque";
                    }
                } else if (id.equals(pidMap.boost)) {
                    boostVal = toBar(v, pidMap.boostUnit);
                } else if (id.equals(pidMap.map)) {
                    mapVal = toKpa(v, pidMap.mapUnit);
                    if (mapVal >= 10f && mapVal <= 400f) obdMap = mapVal;
                } else if (id.equals(pidMap.baro)) {
                    float b = toKpa(v, "kpa");
                    if (b >= 70f && b <= 115f) {
                        baroVal = b;
                        obdBaro = b;
                    }
                } else if (id.equals(pidMap.load)) {
                    if (v >= 0f && v <= 100f) obdLoad = v;
                } else if (id.equals(pidMap.iat)) {
                    if (v >= -40f && v <= 140f) obdIat = v;
                } else if (id.equals(pidMap.throttle)) {
                    if (v >= 0f && v <= 100f) obdThrottle = v;
                } else if (id.equals(pidMap.fuel)) {
                    if (v >= 0f && v <= 100f) obdFuel = v;
                } else if (id.equals(pidMap.voltsCtrl)) {
                    if (v >= 5f && v <= 20f) vCtrl = v;
                } else if (id.equals(pidMap.voltsAdapter)) {
                    if (v >= 5f && v <= 20f) vAdp = v;
                }
            }

            if (!Float.isNaN(boostVal) && boostVal >= -1.0f && boostVal <= 3.5f) {
                obdBoost = boostVal;
            } else if (!Float.isNaN(mapVal)) {
                obdBoost = (mapVal - baroVal) / 100.0f;
            }

            if (!Float.isNaN(vCtrl)) {
                obdVolts = vCtrl;
            } else if (!Float.isNaN(vAdp)) {
                obdVolts = vAdp;
            }
        } catch (Throwable e) {
            torqueConnectedToEcu = false;
        }
    }

    private void scanTorquePids(ITorqueService svc) {
        try {
            String[] all = svc.listAllPIDs();
            if (all == null || all.length == 0) {
                return;
            }
            String[] infos = svc.getPIDInformation(all);
            String bestOilCandidate = null;
            int bestOilScore = 0;
            String bestOilUnit = "c";

            for (int i = 0; i < all.length; i++) {
                String id = all[i];
                if (id == null) continue;
                String base = id.split(",")[0].trim().toLowerCase(Locale.ROOT);
                String info = (infos != null && i < infos.length && infos[i] != null) ? infos[i] : "";
                String[] parts = info.split(",");
                String longName = parts.length > 0 ? parts[0].toLowerCase(Locale.ROOT) : "";
                String shortName = parts.length > 1 ? parts[1].toLowerCase(Locale.ROOT) : "";
                String unit = parts.length > 2 ? parts[2].trim().toLowerCase(Locale.ROOT) : "";

                if (pidMap.rpm == null && (base.equals("0c") || base.equals("010c"))) {
                    pidMap.rpm = id;
                } else if (pidMap.speed == null && (base.equals("0d") || base.equals("010d"))) {
                    pidMap.speed = id;
                } else if (pidMap.coolant == null && (base.equals("05") || base.equals("0105"))) {
                    pidMap.coolant = id;
                } else if (pidMap.map == null && (base.equals("0b") || base.equals("010b"))) {
                    pidMap.map = id;
                    pidMap.mapUnit = unit.isEmpty() ? "kpa" : unit;
                } else if (pidMap.baro == null && (base.equals("33") || base.equals("0133"))) {
                    pidMap.baro = id;
                } else if (pidMap.load == null && (base.equals("04") || base.equals("0104"))) {
                    pidMap.load = id;
                } else if (pidMap.iat == null && (base.equals("0f") || base.equals("010f"))) {
                    pidMap.iat = id;
                } else if (pidMap.throttle == null && (base.equals("11") || base.equals("0111"))) {
                    pidMap.throttle = id;
                } else if (pidMap.fuel == null && (base.equals("2f") || base.equals("012f"))) {
                    pidMap.fuel = id;
                } else if (pidMap.voltsCtrl == null && (base.equals("42") || base.equals("0142"))) {
                    pidMap.voltsCtrl = id;
                } else if (pidMap.voltsAdapter == null && base.equals("ff1238")) {
                    pidMap.voltsAdapter = id;
                } else if (pidMap.boost == null && base.equals("ff1202")) {
                    pidMap.boost = id;
                    pidMap.boostUnit = unit.isEmpty() ? "psi" : unit;
                }

                // Auto-discover standard or Ford Mode 22 Engine Oil Temperature PID
                int score = 0;
                if (base.equals("221310") || base.equals("22f45c") || base.equals("221e1c")) {
                    score = 100;
                } else if ((longName.contains("engine oil") && longName.contains("temp"))
                        || longName.contains("olajhő") || shortName.equals("eot")) {
                    score = 80;
                } else if (base.equals("5c") || base.equals("015c")) {
                    score = 60;
                } else if (longName.contains("oil") && longName.contains("temp")
                        && !longName.contains("trans") && !longName.contains("gear")) {
                    score = 70;
                }
                if (score > bestOilScore) {
                    bestOilScore = score;
                    bestOilCandidate = id;
                    bestOilUnit = unit.isEmpty() ? "c" : unit;
                }
            }

            if (bestOilCandidate != null) {
                pidMap.oilTemp = bestOilCandidate;
                pidMap.oilUnit = bestOilUnit;
            }
        } catch (Throwable ignored) {
        }
    }

    private void tryBindTorque() {
        if (torqueBound || !isResumed || !isScreenActive) {
            return;
        }
        for (String pkg : TORQUE_PACKAGES) {
            try {
                Intent intent = new Intent(TORQUE_ACTION);
                intent.setPackage(pkg);
                boolean ok = activity.bindService(intent, torqueConn, Context.BIND_AUTO_CREATE);
                if (ok) {
                    torqueBound = true;
                    torqueBoundPkg = pkg;
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void unbindTorque() {
        if (!torqueBound) {
            torqueService = null;
            return;
        }
        try {
            activity.unbindService(torqueConn);
        } catch (Throwable ignored) {
        }
        torqueBound = false;
        torqueService = null;
        torqueConnectedToEcu = false;
    }

    private void updateDemoValues() {
        float t = (SystemClock.elapsedRealtime() - demoStartMs) / 1000.0f;
        // Simulated gear-shift acceleration loop (12 s cycle)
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
        oilPidSource = "DEMÓ";
    }

    private float getEffectiveOil() {
        return obdOil;
    }

    private void renderUi() {
        if (gaugeRpm == null) {
            return;
        }

        String mode = Prefs.getVehicleSource(activity);
        boolean isDemo = Prefs.VEH_SOURCE_DEMO.equals(mode);
        boolean canFresh = (SystemClock.elapsedRealtime() - canBodyAtMs) < 10_000L;

        float rpm = !Float.isNaN(obdRpm) ? obdRpm : (canFresh ? canRpm : Float.NaN);
        float boost = obdBoost;
        float oil = obdOil;
        float coolant = obdCoolant;
        float speed = !Float.isNaN(obdSpeed) ? obdSpeed : (canFresh ? canSpeed : Float.NaN);
        float volts = !Float.isNaN(obdVolts) ? obdVolts : mcuVolts;
        float load = obdLoad;
        float iat = obdIat;
        float throttle = obdThrottle;
        float fuel = !Float.isNaN(obdFuel) ? obdFuel : canFuel;

        if (!Float.isNaN(rpm) && (Float.isNaN(peakRpm) || rpm > peakRpm)) {
            peakRpm = rpm;
        }
        if (!Float.isNaN(boost) && (Float.isNaN(peakBoostBar) || boost > peakBoostBar)) {
            peakBoostBar = boost;
        }
        if (!Float.isNaN(speed) && (Float.isNaN(peakSpeedKmh) || speed > peakSpeedKmh)) {
            peakSpeedKmh = speed;
        }

        // Status pill
        int dotRes = R.drawable.v2_dot_gray;
        String statusText;
        if (isDemo) {
            dotRes = R.drawable.v2_dot_blue;
            statusText = activity.getString(R.string.veh_status_demo);
        } else if (torqueConnectedToEcu) {
            dotRes = R.drawable.v2_dot_green;
            statusText = "Torque élő" + (torqueProtocol.isEmpty() ? "" : " • " + shortProto(torqueProtocol));
        } else if (elmConnected) {
            dotRes = R.drawable.v2_dot_green;
            statusText = elmStatusLabel.isEmpty() ? "OBD2 aktív" : elmStatusLabel;
        } else if (!Float.isNaN(mcuVolts) || canFresh) {
            dotRes = R.drawable.v2_dot_amber;
            statusText = "QF MCU / CAN aktív • OBD várakozás";
        } else if (!elmStatusLabel.isEmpty() && !Prefs.VEH_SOURCE_TORQUE.equals(mode)) {
            dotRes = R.drawable.v2_dot_amber;
            statusText = elmStatusLabel;
        } else {
            dotRes = R.drawable.v2_dot_gray;
            statusText = activity.getString(R.string.veh_status_waiting);
        }
        if (dotStatus != null) dotStatus.setBackgroundResource(dotRes);
        if (tvStatus != null) tvStatus.setText(statusText);

        // Hero gauges
        gaugeRpm.setValue(rpm);
        gaugeRpm.setSubText(Float.isNaN(peakRpm) ? "érintés: nullázás"
                : String.format(Locale.US, "csúcs: %d rpm", Math.round(peakRpm)));

        gaugeBoost.setValue(boost);
        gaugeBoost.setSubText(Float.isNaN(peakBoostBar) ? "érintés: nullázás"
                : String.format(Locale.US, "csúcs: %+.2f bar", peakBoostBar));

        gaugeOil.setValue(oil);
        if (Float.isNaN(oil)) {
            gaugeOil.setSubText("tipp: érintsd meg");
        } else if (oil < 70f) {
            gaugeOil.setSubText("Hideg motor" + (oilPidSource.isEmpty() ? "" : " • " + oilPidSource));
        } else if (oil <= 115f) {
            gaugeOil.setSubText("Üzemi hőfok" + (oilPidSource.isEmpty() ? "" : " • " + oilPidSource));
        } else {
            gaugeOil.setSubText("Magas olajhő!" + (oilPidSource.isEmpty() ? "" : " • " + oilPidSource));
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

        setNumCard(tvSpeed, speed, 0);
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

        setNumCard(tvLoad, load, 0);
        tvLoadSub.setText(Float.isNaN(obdMap) ? "MAP: — kPa"
                : String.format(Locale.US, "MAP: %d kPa", Math.round(obdMap)));

        setNumCard(tvIat, iat, 0);
        tvIatSub.setText("Szívócső (IAT)");

        setNumCard(tvThrottle, throttle, 0);
        tvThrottleSub.setText("Fojtószelep / Gáz");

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

        // Status card (Handbrake + Doors + Protocol)
        String hbStr = mcuHandbrake == null ? "—" : (mcuHandbrake ? "BE" : "KI");
        String doorStr = formatDoors(canDoorBits);
        if (canDoorBits > 0) {
            tvStatusCard.setText("Nyitott ajtó");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_yellow));
        } else if (Boolean.TRUE.equals(mcuHandbrake)) {
            tvStatusCard.setText("Kézifék behúzva");
            tvStatusCard.setTextColor(activity.getColor(R.color.v2_yellow));
        } else if (torqueConnectedToEcu || elmConnected || isDemo) {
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
        String btName = Prefs.getObdBtName(activity);
        String btLabel = btName.isEmpty() ? "Automatikus (ELM/OBD)" : btName;

        String[] items = {
                (Prefs.VEH_SOURCE_AUTO.equals(cur) ? "✓ " : "   ") + "Automatikus (Torque → Bluetooth OBD → MCU)",
                (Prefs.VEH_SOURCE_TORQUE.equals(cur) ? "✓ " : "   ") + "Csak Torque Pro (háttérszolgáltatás)",
                (Prefs.VEH_SOURCE_ELM.equals(cur) ? "✓ " : "   ") + "Közvetlen Bluetooth ELM327",
                (Prefs.VEH_SOURCE_DEMO.equals(cur) ? "✓ " : "   ") + "Demó mód (élő szimuláció)",
                "Bluetooth OBD2 adapter: " + btLabel,
                "Ford olajhőmérséklet beállítási tipp",
                "Csúcsértékek nullázása"
        };

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Adatforrás és OBD2 beállítások")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_AUTO);
                            clearObdValues();
                            renderUi();
                            break;
                        case 1:
                            Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_TORQUE);
                            clearObdValues();
                            renderUi();
                            break;
                        case 2:
                            Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_ELM);
                            clearObdValues();
                            if (!Elm327Client.hasBtConnectPermission(activity) && Build.VERSION.SDK_INT >= 31) {
                                activity.requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT_CONNECT);
                            }
                            renderUi();
                            break;
                        case 3:
                            Prefs.setVehicleSource(activity, Prefs.VEH_SOURCE_DEMO);
                            demoStartMs = SystemClock.elapsedRealtime();
                            peakBoostBar = Float.NaN;
                            peakRpm = Float.NaN;
                            peakSpeedKmh = Float.NaN;
                            renderUi();
                            break;
                        case 4:
                            showBtDevicePicker();
                            break;
                        case 5:
                            showFordOilTipDialog();
                            break;
                        case 6:
                            peakBoostBar = Float.NaN;
                            peakRpm = Float.NaN;
                            peakSpeedKmh = Float.NaN;
                            renderUi();
                            break;
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showBtDevicePicker() {
        if (!Elm327Client.hasBtConnectPermission(activity) && Build.VERSION.SDK_INT >= 31) {
            activity.requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT_CONNECT);
            return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(activity, "Kapcsold be a Bluetooth-t a fejegységen!", Toast.LENGTH_SHORT).show();
            return;
        }
        Set<BluetoothDevice> bonded;
        try {
            bonded = adapter.getBondedDevices();
        } catch (SecurityException e) {
            Toast.makeText(activity, "Bluetooth jogosultság szükséges.", Toast.LENGTH_SHORT).show();
            return;
        }

        List<String> labels = new ArrayList<>();
        List<String> addrs = new ArrayList<>();
        List<String> names = new ArrayList<>();
        labels.add("Automatikus felismerés (OBD / ELM / Vgate)");
        addrs.add("");
        names.add("");

        if (bonded != null) {
            for (BluetoothDevice dev : bonded) {
                String n;
                try {
                    n = dev.getName();
                } catch (SecurityException e) {
                    n = null;
                }
                if (n == null || n.trim().isEmpty()) n = dev.getAddress();
                labels.add(n + " (" + dev.getAddress() + ")");
                addrs.add(dev.getAddress());
                names.add(n);
            }
        }

        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Bluetooth OBD2 adapter választása")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    Prefs.setObdBtAddress(activity, addrs.get(which));
                    Prefs.setObdBtName(activity, names.get(which));
                    elmClient.stop();
                    elmConnected = false;
                    if (!Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(activity))
                            && !Prefs.VEH_SOURCE_TORQUE.equals(Prefs.getVehicleSource(activity))) {
                        elmClient.start();
                    }
                    Toast.makeText(activity, "Mentve: " + (names.get(which).isEmpty() ? "Automatikus" : names.get(which)),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showFordOilTipDialog() {
        new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Ford Mondeo MK4 – Olajhőmérséklet tipp")
                .setMessage("Sok Mondeo MK4 motorvezérlő nem adja ki az olajhőmérsékletet a sima 015C szabványon, csak Ford Mode 22-n.\n\n"
                        + "Ha Torque Pro-t használsz, így kapcsold be:\n"
                        + "1. Torque → Beállítások\n"
                        + "2. Extra PID-ek / érzékelők kezelése\n"
                        + "3. Menü (⋮) → Előre definiált készlet hozzáadása\n"
                        + "4. Válaszd a „Ford (Incl PowerStroke)” készletet!\n\n"
                        + "Ezután a Mondeo SYNC automatikusan felismeri és megjeleníti az olajhőfokot.")
                .setPositiveButton("Torque megnyitása", (d, w) -> {
                    elmClient.stop();
                    elmConnected = false;
                    AppResolver.launchSlotOrPick(activity, Slots.TORQUE, null);
                })
                .setNegativeButton("Rendben", null)
                .show();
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
        oilPidSource = "";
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

    private static void addIfSet(List<String> list, String id) {
        if (id != null && !id.isEmpty()) {
            list.add(id);
        }
    }

    private static float toCelsius(float v, String unit) {
        if (unit != null && unit.contains("f")) {
            return (v - 32.0f) * 5.0f / 9.0f;
        }
        return v;
    }

    private static float toBar(float v, String unit) {
        if (unit != null && unit.contains("psi")) {
            return v * 0.0689476f;
        }
        if (unit != null && unit.contains("kpa")) {
            return v / 100.0f;
        }
        return v;
    }

    private static float toKpa(float v, String unit) {
        if (unit != null && unit.contains("psi")) {
            return v * 6.89476f;
        }
        if (unit != null && unit.contains("bar")) {
            return v * 100.0f;
        }
        return v;
    }

    private static String shortProto(String proto) {
        String s = proto.replace("ISO ", "").replace("SAE ", "");
        return s.length() > 14 ? s.substring(0, 14) : s;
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
