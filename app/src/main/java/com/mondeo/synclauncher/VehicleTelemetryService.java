package com.mondeo.synclauncher;

import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Persistent foreground telemetry service for Mondeo SYNC Launcher v3.0.
 * Keeps OBD2 + QF001 MCU monitoring alive behind ZLink/CarPlay so smart engine alerts,
 * turbo cooldown countdowns, cranking battery capture, odometer accumulation, and
 * headlight-triggered night dimming work seamlessly across the entire head unit.
 */
public class VehicleTelemetryService extends Service implements QfMcuBridge.Listener {
    public static final String ACTION_DATA_SHARE = "com.qf.vehicle.action.DATA_SHARE";
    public static final String EXTRA_DATA_SHARE = "extra_DATA_SHARE";
    public static final String ACTION_HEADLIGHT = "com.qf.action.headlight_state";
    public static final String EXTRA_HEADLIGHT = "extra_headlight_state";
    public static final String ACTION_ZLINK = "com.zjinnova.zlink";

    private static final int EXT_NONE = 0;
    private static final int EXT_CARPLAY = 1;
    private static final int EXT_OTHER = 2;

    private static final String CHANNEL_ID = "mondeo_telemetry";
    private static final int NOTIF_ID = 3001;
    private static final int SHARE_MAGIC = 0x2E;
    private static final int SHARE_BODY = 2;
    private static final int SHARE_DOORS = 3;

    public interface TelemetryListener {
        void onTelemetrySnapshot(Snapshot s);
        void onHeadlightChanged(boolean headlightsOn);
    }

    public static final class Snapshot {
        public boolean isDemo = false;
        public boolean elmConnected = false;
        public boolean ecuAwake = false;
        public String elmStatusLabel = "";
        public String adapterName = "";
        public String transportLabel = "";
        public String oilSourceLabel = "";
        public boolean hasPhysicalOil = false;
        public float sampleHz = 0f;

        public float rpm = Float.NaN;
        public float boostBar = Float.NaN;
        public float mapKpa = Float.NaN;
        public float baroKpa = 101.3f;
        public float oilTempC = Float.NaN;
        public float coolantTempC = Float.NaN;
        public float speedKmh = Float.NaN;
        public float volts = Float.NaN;
        public float obdVolts = Float.NaN;
        public float mcuVolts = Float.NaN;
        public float railPressureBar = Float.NaN;
        public float mafGs = Float.NaN;
        public float egrPct = Float.NaN;
        public float egrErrPct = Float.NaN;
        public float engineLoadPct = Float.NaN;
        public float intakeTempC = Float.NaN;
        public float throttlePct = Float.NaN;
        public float fuelPct = Float.NaN;
        public float canRangeKm = Float.NaN;
        public float canInstantCons = Float.NaN;
        public boolean fuelIsLiters = false;
        public Boolean handbrake = null;
        public int doorBits = -1;

        public float peakRpm = Float.NaN;
        public float peakBoostBar = Float.NaN;
        public float peakSpeedKmh = Float.NaN;

        // v3.2 Performance & Sprint metrics
        public float powerHp = Float.NaN;
        public float powerKw = Float.NaN;
        public float peakPowerHp = Float.NaN;
        public float torqueNm = Float.NaN;
        public float peakTorqueNm = Float.NaN;
        public float zeroToHundredSec = Float.NaN;
        public boolean zeroToHundredRunning = false;
        public float eightyToOneTwentySec = Float.NaN;
        public boolean eightyToOneTwentyRunning = false;

        public float lastCrankMinVolts = Float.NaN;
        public float turboHeatScore = 0f;
        public int turboCooldownSec = 0;
        public boolean headlightsOn = false;
        public float currentOdometerKm = 0f;
    }

    private static volatile VehicleTelemetryService instance = null;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<TelemetryListener> listeners = new CopyOnWriteArrayList<>();

    private Elm327Client elmClient;
    private OverlayAlertManager overlayAlerts;
    private CarPlayHudManager carPlayHud;
    private boolean receiversRegistered = false;
    private boolean pausedForExternalObd = false;
    private boolean uiHighSpeed = false;
    private boolean launcherInForeground = false;
    private boolean zlinkBroadcastVisible = false;
    private int externalLaunchKind = EXT_NONE;
    private String liveForegroundPkg = "";
    private long lastUsageQueryMs = 0L;

    // Live cached values
    private volatile float mcuVolts = Float.NaN;
    private volatile Boolean mcuHandbrake = null;
    private volatile float canSpeed = Float.NaN;
    private volatile float canRpm = Float.NaN;
    private volatile float canFuel = Float.NaN;
    private volatile float canRange = Float.NaN;
    private volatile float canInstantCons = Float.NaN;
    private volatile int canDoorBits = -1;
    private volatile long canBodyAtMs = 0L;
    private volatile boolean headlightsOn = false;

    private volatile boolean elmConnected = false;
    private volatile boolean ecuAwake = false;
    private volatile String elmStatusLabel = "";
    private volatile String adapterName = "";
    private volatile String transportLabel = "";
    private volatile String oilSourceLabel = "";
    private volatile boolean hasPhysicalOil = false;
    private volatile float sampleHz = 0f;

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
    private volatile float obdRail = Float.NaN;
    private volatile float obdMaf = Float.NaN;
    private volatile float obdEgr = Float.NaN;
    private volatile float obdEgrErr = Float.NaN;

    private float peakRpm = Float.NaN;
    private float peakBoostBar = Float.NaN;
    private float peakSpeedKmh = Float.NaN;

    // v3.2 Performance & Sprint state
    private float curPowerHp = Float.NaN;
    private float curPowerKw = Float.NaN;
    private float peakPowerHp = Float.NaN;
    private float curTorqueNm = Float.NaN;
    private float peakTorqueNm = Float.NaN;
    private long stopHoldStartMs = 0L;
    private boolean sprint0100Armed = false;
    private boolean sprint0100Running = false;
    private long sprint0100StartMs = 0L;
    private float sprint0100PeakSpd = 0f;
    private float last0100Sec = Float.NaN;
    private boolean sprint80120Armed = false;
    private boolean sprint80120Running = false;
    private long sprint80120StartMs = 0L;
    private float last80120Sec = Float.NaN;

    // Smart engine state
    private long lastEngineTickMs = 0L;
    private float accumulatedUnsavedKm = 0f;
    private float odoKmMem = 0f;
    private float prevRpmForCrank = Float.NaN;
    private float preStartMinVolts = Float.NaN;
    private long engineStartedAtMs = 0L;
    private boolean sawColdEngineThisDrive = false;
    private boolean warmupAlertSentThisDrive = false;
    private long coldHighRpmStartMs = 0L;
    private long lastColdRpmAlertMs = 0L;
    private long overheatStartMs = 0L;
    private long lastOverheatAlertMs = 0L;
    private long chargeFaultStartMs = 0L;
    private long lastChargeAlertMs = 0L;
    private float turboHeatScore = 0f;
    private float maxDriveSpeedThisTrip = 0f;
    private long idleStopStartMs = 0L;
    private int turboCooldownSec = 0;
    private long lastTurboTickMs = 0L;
    private boolean maintAlertCheckedToday = false;

    // Demo mode state
    private long demoStartMs = 0L;
    private boolean demoDtcsCleared = false;
    private long lastNotifUpdateMs = 0L;

    private final BroadcastReceiver systemReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (ACTION_HEADLIGHT.equals(action)) {
                boolean on = intent.getBooleanExtra(EXTRA_HEADLIGHT, false);
                if (on != headlightsOn) {
                    headlightsOn = on;
                    if (carPlayHud != null) carPlayHud.setHeadlightsOn(headlightsOn);
                    for (TelemetryListener l : listeners) {
                        l.onHeadlightChanged(headlightsOn);
                    }
                    notifyListeners();
                }
            } else if (ACTION_ZLINK.equals(action)) {
                String st = intent.getStringExtra("status");
                if (st == null) st = intent.getStringExtra("command");
                if (st != null) {
                    String up = st.toUpperCase(Locale.ROOT);
                    if (up.contains("MAIN_PAGE_SHOW") || up.equals("ENTER") || up.contains("CONNECT_OK")) {
                        zlinkBroadcastVisible = true;
                        externalLaunchKind = EXT_CARPLAY;
                        if (!launcherInForeground) {
                            maybeShowCarPlayHud(false);
                        }
                    } else if (up.contains("MAIN_PAGE_HIDDEN") || up.contains("EXIT") || up.contains("DISCONNECT")) {
                        zlinkBroadcastVisible = false;
                        if (carPlayHud != null && !carPlayHud.isPreviewMode()) {
                            carPlayHud.hide();
                        }
                    }
                }
            } else if (ACTION_DATA_SHARE.equals(action)) {
                byte[] data = intent.getByteArrayExtra(EXTRA_DATA_SHARE);
                if (data == null || data.length < 2 || (data[0] & 0xFF) != SHARE_MAGIC) return;
                int type = data[1] & 0xFF;
                if (type == SHARE_DOORS && data.length >= 3) {
                    canDoorBits = data[2] & 0xFF;
                    notifyListeners();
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
        }
    };

    private final Runnable supervisorTick = new Runnable() {
        @Override
        public void run() {
            if (Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(VehicleTelemetryService.this))) {
                updateDemoValues();
            }
            pollZlinkForegroundVisibility();
            evaluateSmartEngines();
            maybeUpdateNotification();
            if (Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(VehicleTelemetryService.this))
                    || turboCooldownSec > 0) {
                notifyListeners();
            }
            mainHandler.postDelayed(this, Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(VehicleTelemetryService.this))
                    ? 100L : 500L);
        }
    };

    public static boolean hasUsageStatsPermission(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName())
                    : appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isZlinkPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.contains("zlink") || lower.contains("zjinnova");
    }

    private void pollZlinkForegroundVisibility() {
        if (carPlayHud == null || carPlayHud.isPreviewMode()) return;
        if (!Prefs.isCarplayHudEnabled(this) || !OverlayAlertManager.canDrawOverlays(this)) {
            if (carPlayHud.isShowing()) carPlayHud.hide();
            return;
        }
        if (launcherInForeground) {
            if (carPlayHud.isShowing()) carPlayHud.hide();
            return;
        }

        if (hasUsageStatsPermission(this)) {
            try {
                UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
                if (usm != null) {
                    long now = System.currentTimeMillis();
                    if (lastUsageQueryMs == 0L) {
                        List<UsageStats> stats = usm.queryUsageStats(
                                UsageStatsManager.INTERVAL_DAILY, now - 15 * 60_000L, now);
                        long latest = 0L;
                        String best = "";
                        if (stats != null) {
                            for (UsageStats u : stats) {
                                if (u.getLastTimeUsed() > latest) {
                                    latest = u.getLastTimeUsed();
                                    best = u.getPackageName();
                                }
                            }
                        }
                        if (!best.isEmpty()) liveForegroundPkg = best;
                        lastUsageQueryMs = now - 2000L;
                    } else {
                        UsageEvents events = usm.queryEvents(lastUsageQueryMs, now);
                        UsageEvents.Event ev = new UsageEvents.Event();
                        while (events != null && events.hasNextEvent()) {
                            events.getNextEvent(ev);
                            int type = ev.getEventType();
                            if (type == UsageEvents.Event.MOVE_TO_FOREGROUND
                                    || (Build.VERSION.SDK_INT >= 29 && type == UsageEvents.Event.ACTIVITY_RESUMED)) {
                                String p = ev.getPackageName();
                                if (p != null && !p.isEmpty()) {
                                    liveForegroundPkg = p;
                                }
                            }
                        }
                        lastUsageQueryMs = now;
                    }
                    // Strictly ONLY show over ZLink — hide immediately over every other app!
                    if (isZlinkPackage(liveForegroundPkg)) {
                        if (!carPlayHud.isShowing()) maybeShowCarPlayHud(false);
                    } else {
                        if (carPlayHud.isShowing()) carPlayHud.hide();
                    }
                    return;
                }
            } catch (RuntimeException ignored) {
            }
        }

        // Strict fallback without Usage Access: ONLY show on explicit ZLink broadcast or CarPlay slot launch
        if (zlinkBroadcastVisible || externalLaunchKind == EXT_CARPLAY) {
            if (!carPlayHud.isShowing()) maybeShowCarPlayHud(false);
        } else if (carPlayHud.isShowing()) {
            carPlayHud.hide();
        }
    }

    public static VehicleTelemetryService getInstance() {
        return instance;
    }

    public static void ensureStarted(Context context) {
        try {
            Intent i = new Intent(context.getApplicationContext(), VehicleTelemetryService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.getApplicationContext().startForegroundService(i);
            } else {
                context.getApplicationContext().startService(i);
            }
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        overlayAlerts = new OverlayAlertManager(this);
        carPlayHud = new CarPlayHudManager(this, new CarPlayHudManager.HostCallbacks() {
            @Override
            public void onModeChanged(String mode, boolean showing) {
                syncElmHighSpeed();
            }

            @Override
            public void onResetPeaksRequested() {
                resetPeaks();
            }

            @Override
            public void onReturnToLauncherRequested() {
                externalLaunchKind = EXT_NONE;
                Intent home = new Intent(VehicleTelemetryService.this, MainActivity.class);
                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(home);
            }
        });
        odoKmMem = Prefs.getCurrentOdometerKm(this);
        demoStartMs = SystemClock.elapsedRealtime();
        lastEngineTickMs = SystemClock.elapsedRealtime();

        String hlProp = QfMcuBridge.getProp("sys.qf.vehicle.headlight_state", "false");
        headlightsOn = "true".equalsIgnoreCase(hlProp) || "1".equals(hlProp);

        createNotificationChannel();
        startForegroundSafe("Mondeo 2.0 TDCi • OBD2 készenlét");

        QfMcuBridge mcu = QfMcuBridge.getInstance(this);
        mcu.start();
        mcu.addListener(this);
        float lastV = mcu.getLastBatteryVolts();
        if (!Float.isNaN(lastV)) mcuVolts = lastV;
        Boolean lastHb = mcu.getLastHandbrake();
        if (lastHb != null) mcuHandbrake = lastHb;

        elmClient = new Elm327Client(this, new Elm327Client.Callback() {
            @Override
            public void onStateChanged(boolean connected, String statusLabel) {
                elmConnected = connected;
                elmStatusLabel = statusLabel;
                if (!connected) {
                    sampleHz = 0f;
                    ecuAwake = false;
                }
                notifyListeners();
                maybeUpdateNotification();
            }

            @Override
            public void onReading(Elm327Client.Reading r) {
                if (Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(VehicleTelemetryService.this))) {
                    return;
                }
                if (!Float.isNaN(r.rpm)) obdRpm = r.rpm;
                if (!Float.isNaN(r.boostBar)) obdBoost = r.boostBar;
                if (!Float.isNaN(r.mapKpa)) obdMap = r.mapKpa;
                obdBaro = r.baroKpa;
                obdOil = r.oilTempC;
                if (!Float.isNaN(r.coolantTempC)) obdCoolant = r.coolantTempC;
                if (!Float.isNaN(r.speedKmh)) obdSpeed = r.speedKmh;
                if (!Float.isNaN(r.batteryVolts)) obdVolts = r.batteryVolts;
                if (!Float.isNaN(r.engineLoadPct)) obdLoad = r.engineLoadPct;
                if (!Float.isNaN(r.intakeTempC)) obdIat = r.intakeTempC;
                if (!Float.isNaN(r.throttlePct)) obdThrottle = r.throttlePct;
                if (!Float.isNaN(r.fuelPct)) obdFuel = r.fuelPct;
                if (!Float.isNaN(r.railPressureBar)) obdRail = r.railPressureBar;
                if (!Float.isNaN(r.mafGs)) obdMaf = r.mafGs;
                if (!Float.isNaN(r.egrPct)) obdEgr = r.egrPct;
                if (!Float.isNaN(r.egrErrPct)) obdEgrErr = r.egrErrPct;
                if (r.adapterName != null && !r.adapterName.isEmpty()) adapterName = r.adapterName;
                if (r.transportLabel != null) transportLabel = r.transportLabel;
                ecuAwake = r.ecuAwake;
                sampleHz = r.sampleHz;
                oilSourceLabel = r.oilSourceLabel != null ? r.oilSourceLabel : "";
                hasPhysicalOil = r.hasPhysicalOilSensor;

                recordPeaks(obdRpm, obdBoost, obdSpeed);
                updatePerformanceAndSprints(obdRpm, obdLoad, obdBoost, obdThrottle, obdSpeed);
                notifyListeners();
            }
        });

        registerReceivers();
        applySourceMode();
        mainHandler.post(supervisorTick);
        mainHandler.postDelayed(this::maybeShowDailyMaintenanceAlert, 4500L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!pausedForExternalObd) {
            applySourceMode();
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        persistOdometerIfDirty(true);
        if (elmClient != null) elmClient.stop();
        if (carPlayHud != null) carPlayHud.destroy();
        if (overlayAlerts != null) overlayAlerts.destroy();
        unregisterReceivers();
        QfMcuBridge.getInstance(this).removeListener(this);
        instance = null;
    }

    /* ===== Public Control API ===== */
    public void addListener(TelemetryListener l) {
        if (l != null && !listeners.contains(l)) {
            listeners.add(l);
            l.onHeadlightChanged(headlightsOn);
            l.onTelemetrySnapshot(buildSnapshot());
        }
    }

    public void removeListener(TelemetryListener l) {
        listeners.remove(l);
    }

    public void setInAppAlertFallback(OverlayAlertManager.InAppFallback fallback) {
        if (overlayAlerts != null) {
            overlayAlerts.setInAppFallback(fallback);
        }
    }

    public void setUiHighSpeed(boolean active) {
        this.uiHighSpeed = active;
        syncElmHighSpeed();
    }

    private void syncElmHighSpeed() {
        if (elmClient != null) {
            boolean hudFast = carPlayHud != null && carPlayHud.isExpandedShowing();
            elmClient.setHighSpeedMode(uiHighSpeed || hudFast);
        }
    }

    public void onLauncherResumed() {
        launcherInForeground = true;
        externalLaunchKind = EXT_NONE;
        if (carPlayHud != null && !carPlayHud.isPreviewMode()) {
            carPlayHud.hide();
        }
        syncElmHighSpeed();
    }

    public void notifyExternalAppLaunching(boolean isCarPlayApp) {
        externalLaunchKind = isCarPlayApp ? EXT_CARPLAY : EXT_OTHER;
        if (!isCarPlayApp && carPlayHud != null) {
            carPlayHud.hide();
        }
    }

    public void onLauncherStopped() {
        launcherInForeground = false;
        // Strictly ZLink-only: never pop up over arbitrary non-ZLink apps (EXT_NONE)
        if (hasUsageStatsPermission(this)) {
            pollZlinkForegroundVisibility();
        } else if (externalLaunchKind == EXT_CARPLAY || zlinkBroadcastVisible) {
            maybeShowCarPlayHud(false);
        } else if (carPlayHud != null) {
            carPlayHud.hide();
        }
        syncElmHighSpeed();
    }

    public void onCarPlayHudSettingChanged() {
        if (!Prefs.isCarplayHudEnabled(this)) {
            if (carPlayHud != null) carPlayHud.hide();
        } else {
            pollZlinkForegroundVisibility();
        }
    }

    public void refreshCarPlayHudTheme() {
        if (carPlayHud != null) {
            carPlayHud.setHeadlightsOn(headlightsOn);
            carPlayHud.refreshTheme();
        }
    }

    public void resetCarPlayHudPositions() {
        if (carPlayHud != null) {
            carPlayHud.resetPositions();
        } else {
            Prefs.resetCarplaySlotPositions(this);
        }
    }

    public void showCarPlayHudPreview() {
        if (carPlayHud != null) {
            carPlayHud.setHeadlightsOn(headlightsOn);
            carPlayHud.showSidebar(true, Prefs.CP_HUD_SPLIT);
        }
    }

    private void maybeShowCarPlayHud(boolean asPreview) {
        if (carPlayHud == null) return;
        if (!asPreview && !Prefs.isCarplayHudEnabled(this)) return;
        if (!OverlayAlertManager.canDrawOverlays(this)) return;
        carPlayHud.setHeadlightsOn(headlightsOn);
        carPlayHud.showSidebar(asPreview, asPreview ? Prefs.CP_HUD_SPLIT : Prefs.CP_HUD_PILL);
    }

    public void setHealthTestFastRail(boolean active) {
        if (elmClient != null) {
            elmClient.setHealthTestFastRail(active);
        }
    }

    public void resumeFromExternalObdApp() {
        pausedForExternalObd = false;
        applySourceMode();
    }

    public void pauseForExternalObdApp() {
        pausedForExternalObd = true;
        if (elmClient != null) {
            elmClient.stop();
        }
        elmConnected = false;
        notifyListeners();
    }

    public void applySourceMode() {
        if (pausedForExternalObd) return;
        if (Prefs.VEH_SOURCE_OBD.equals(Prefs.getVehicleSource(this))) {
            if (!elmClient.isRunning() && Elm327Client.hasBtConnectPermission(this)) {
                elmClient.setHighSpeedMode(uiHighSpeed);
                elmClient.start();
            }
        } else {
            elmClient.stop();
            elmConnected = false;
            demoStartMs = SystemClock.elapsedRealtime();
            notifyListeners();
        }
    }

    public void triggerReconnect(boolean activeScan) {
        pausedForExternalObd = false;
        if (elmClient != null) {
            if (!elmClient.isRunning() && Elm327Client.hasBtConnectPermission(this)) {
                elmClient.start();
            } else {
                elmClient.triggerReconnect(activeScan);
            }
        }
    }

    public void clearObdValues() {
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
        obdRail = Float.NaN;
        obdMaf = Float.NaN;
        obdEgr = Float.NaN;
        obdEgrErr = Float.NaN;
        resetPeaks();
        notifyListeners();
    }

    public void resetPeaks() {
        peakRpm = Float.NaN;
        peakBoostBar = Float.NaN;
        peakSpeedKmh = Float.NaN;
        peakPowerHp = Float.NaN;
        peakTorqueNm = Float.NaN;
        last0100Sec = Float.NaN;
        last80120Sec = Float.NaN;
        sprint0100Running = false;
        sprint80120Running = false;
        notifyListeners();
    }

    public void resetPeakRpm() { peakRpm = Float.NaN; notifyListeners(); }
    public void resetPeakBoost() { peakBoostBar = Float.NaN; notifyListeners(); }

    public void clearOilIfSensorOnly() {
        if (Prefs.OIL_MODE_SENSOR_ONLY.equals(Prefs.getOilMode(this)) && !hasPhysicalOil) {
            obdOil = Float.NaN;
            notifyListeners();
        }
    }

    public void requestRescanOil() {
        if (elmClient != null) elmClient.requestRescanOil();
    }

    public String getDiagnosticsText() {
        return elmClient != null ? elmClient.getDiagnosticsText() : "Szolgáltatás indul…";
    }

    public void setManualOdometerKm(float km) {
        odoKmMem = Math.max(0f, km);
        accumulatedUnsavedKm = 0f;
        Prefs.setCurrentOdometerKm(this, odoKmMem);
        notifyListeners();
    }

    public float getCurrentOdometerKm() {
        return odoKmMem;
    }

    public boolean isHeadlightsOn() {
        return headlightsOn;
    }

    public void showTestOverlayAlert() {
        overlayAlerts.showOrUpdateAlert("test", OverlayAlertManager.SEV_INFO_GREEN,
                "✓ Mondeo SYNC értesítés teszt",
                "A motor-, töltés- és turbóvédelmi figyelmeztetések CarPlay felett is itt jelennek meg.",
                5000L);
    }

    public void requestDtcScan(Elm327Client.DtcScanCallback cb) {
        if (Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(this))) {
            mainHandler.postDelayed(() -> {
                List<Elm327Client.RawDtc> demo = new ArrayList<>();
                if (!demoDtcsCleared) {
                    demo.add(new Elm327Client.RawDtc("P0299", false));
                    demo.add(new Elm327Client.RawDtc("P0490", true));
                }
                cb.onResult(new Elm327Client.DtcScanResult(true, !demoDtcsCleared, demo.size(), demo,
                        demo.isEmpty() ? "A motorvezérlő hibamentes (Demó)." : "Demó minta hibakódok betöltve."));
            }, 600L);
            return;
        }
        elmClient.requestDtcScan(r -> mainHandler.post(() -> cb.onResult(r)));
    }

    public void requestDtcClear(Elm327Client.DtcClearCallback cb) {
        if (Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(this))) {
            demoDtcsCleared = true;
            mainHandler.postDelayed(() -> cb.onResult(true, "Demó hibakódok törölve."), 400L);
            return;
        }
        elmClient.requestDtcClear((ok, msg) -> mainHandler.post(() -> cb.onResult(ok, msg)));
    }

    /* ===== QF001 MCU Listener ===== */
    @Override
    public void onBatteryVoltage(float volts) {
        mcuVolts = volts;
        notifyListeners();
    }

    @Override
    public void onHandbrake(boolean engaged) {
        mcuHandbrake = engaged;
        notifyListeners();
    }

    public Snapshot buildSnapshot() {
        Snapshot s = new Snapshot();
        boolean isDemo = Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(this));
        boolean canFresh = (SystemClock.elapsedRealtime() - canBodyAtMs) < 10_000L;

        s.isDemo = isDemo;
        s.elmConnected = elmConnected;
        s.ecuAwake = isDemo || ecuAwake;
        s.elmStatusLabel = elmStatusLabel;
        s.adapterName = adapterName;
        s.transportLabel = transportLabel;
        s.oilSourceLabel = oilSourceLabel;
        s.hasPhysicalOil = hasPhysicalOil;
        s.sampleHz = sampleHz;

        s.rpm = !Float.isNaN(obdRpm) ? obdRpm : (canFresh ? canRpm : Float.NaN);
        s.boostBar = obdBoost;
        s.mapKpa = obdMap;
        s.baroKpa = obdBaro;
        s.oilTempC = obdOil;
        s.coolantTempC = obdCoolant;
        s.speedKmh = !Float.isNaN(obdSpeed) ? obdSpeed : (canFresh ? canSpeed : Float.NaN);
        s.obdVolts = obdVolts;
        s.mcuVolts = mcuVolts;
        s.volts = !Float.isNaN(obdVolts) ? obdVolts : mcuVolts;
        s.railPressureBar = obdRail;
        s.mafGs = obdMaf;
        s.egrPct = obdEgr;
        s.egrErrPct = obdEgrErr;
        s.engineLoadPct = obdLoad;
        s.intakeTempC = obdIat;
        s.throttlePct = obdThrottle;
        s.fuelIsLiters = Float.isNaN(obdFuel) && !Float.isNaN(canFuel);
        s.fuelPct = !Float.isNaN(obdFuel) ? obdFuel : canFuel;
        s.canRangeKm = canRange;
        s.canInstantCons = canInstantCons;
        s.handbrake = mcuHandbrake;
        s.doorBits = canDoorBits;

        s.peakRpm = peakRpm;
        s.peakBoostBar = peakBoostBar;
        s.peakSpeedKmh = peakSpeedKmh;

        s.powerHp = curPowerHp;
        s.powerKw = curPowerKw;
        s.peakPowerHp = peakPowerHp;
        s.torqueNm = curTorqueNm;
        s.peakTorqueNm = peakTorqueNm;
        s.zeroToHundredSec = last0100Sec;
        s.zeroToHundredRunning = sprint0100Running;
        s.eightyToOneTwentySec = last80120Sec;
        s.eightyToOneTwentyRunning = sprint80120Running;

        s.lastCrankMinVolts = Prefs.getLastCrankMinVolts(this);
        s.turboHeatScore = turboHeatScore;
        s.turboCooldownSec = turboCooldownSec;
        s.headlightsOn = headlightsOn;
        s.currentOdometerKm = odoKmMem;
        return s;
    }

    private void notifyListeners() {
        final Snapshot snap = buildSnapshot();
        if (carPlayHud != null && carPlayHud.isShowing()) {
            carPlayHud.updateSnapshot(snap);
        }
        if (listeners.isEmpty()) return;
        mainHandler.post(() -> {
            for (TelemetryListener l : listeners) {
                l.onTelemetrySnapshot(snap);
            }
        });
    }

    private void updatePerformanceAndSprints(float rpm, float load, float boost, float throttle, float speed) {
        // 1) Estimated 2.0 TDCi Torque (Nm) & Power (kW / LE)
        if (Float.isNaN(rpm) || rpm < 500f) {
            curTorqueNm = 0f;
            curPowerKw = 0f;
            curPowerHp = 0f;
        } else if (!Float.isNaN(throttle) && throttle < 1.5f && !Float.isNaN(load) && load < 8f && rpm > 1100f) {
            // Engine braking / overrun fuel cut
            curTorqueNm = 0f;
            curPowerKw = 0f;
            curPowerHp = 0f;
        } else {
            float curve;
            if (rpm < 1000f) curve = 0.42f;
            else if (rpm < 1750f) curve = 0.42f + ((rpm - 1000f) / 750f) * 0.58f;
            else if (rpm <= 2600f) curve = 1.00f;
            else if (rpm <= 4000f) curve = 1.00f - ((rpm - 2600f) / 1400f) * 0.23f;
            else if (rpm <= 4800f) curve = 0.77f - ((rpm - 4000f) / 800f) * 0.27f;
            else curve = 0.50f;

            float loadFrac = Float.isNaN(load) ? Float.NaN : Math.max(0f, Math.min(1.08f, (load - 10f) / 90f));
            float boostFrac = Float.isNaN(boost) ? Float.NaN
                    : Math.max(0.15f, Math.min(1.20f, 0.32f + (Math.max(0f, boost) / 1.35f) * 0.70f));
            float eff;
            if (!Float.isNaN(loadFrac) && !Float.isNaN(boostFrac)) eff = 0.58f * loadFrac + 0.42f * boostFrac;
            else if (!Float.isNaN(loadFrac)) eff = loadFrac;
            else if (!Float.isNaN(boostFrac)) eff = boostFrac;
            else eff = 0.15f;

            curTorqueNm = 345f * curve * eff;
            curPowerKw = (curTorqueNm * rpm) / 9549.0f;
            curPowerHp = curPowerKw * 1.35962f;
            if (Float.isNaN(peakTorqueNm) || curTorqueNm > peakTorqueNm) peakTorqueNm = curTorqueNm;
            if (Float.isNaN(peakPowerHp) || curPowerHp > peakPowerHp) peakPowerHp = curPowerHp;
        }

        // 2) Automatic 0–100 km/h & 80–120 km/h stopwatches
        if (Float.isNaN(speed)) return;
        long now = SystemClock.elapsedRealtime();

        if (speed <= 2.0f) {
            if (stopHoldStartMs == 0L) stopHoldStartMs = now;
            if (now - stopHoldStartMs >= 700L) {
                sprint0100Armed = true;
                sprint0100Running = false;
            }
        } else {
            stopHoldStartMs = 0L;
            if (sprint0100Armed && !sprint0100Running && speed > 2.5f && speed < 30f) {
                sprint0100Armed = false;
                sprint0100Running = true;
                sprint0100StartMs = now;
                sprint0100PeakSpd = speed;
            }
        }
        if (sprint0100Running) {
            if (speed > sprint0100PeakSpd) sprint0100PeakSpd = speed;
            long elapsed = now - sprint0100StartMs;
            if (speed >= 100.0f && elapsed <= 25_000L) {
                last0100Sec = elapsed / 1000.0f;
                sprint0100Running = false;
            } else if (elapsed > 25_000L || speed < sprint0100PeakSpd - 4.0f) {
                sprint0100Running = false;
            }
        }

        if (speed <= 78.5f) {
            sprint80120Armed = true;
            sprint80120Running = false;
        } else if (sprint80120Armed && !sprint80120Running && speed >= 80.0f && speed < 92.0f) {
            sprint80120Armed = false;
            sprint80120Running = true;
            sprint80120StartMs = now;
        }
        if (sprint80120Running) {
            long elapsed = now - sprint80120StartMs;
            if (speed >= 120.0f && elapsed <= 22_000L) {
                last80120Sec = elapsed / 1000.0f;
                sprint80120Running = false;
            } else if (elapsed > 22_000L || speed < 77.0f) {
                sprint80120Running = false;
            }
        }
    }

    private void recordPeaks(float rpm, float boost, float speed) {
        if (!Float.isNaN(rpm) && (Float.isNaN(peakRpm) || rpm > peakRpm)) peakRpm = rpm;
        if (!Float.isNaN(boost) && (Float.isNaN(peakBoostBar) || boost > peakBoostBar)) peakBoostBar = boost;
        if (!Float.isNaN(speed) && (Float.isNaN(peakSpeedKmh) || speed > peakSpeedKmh)) peakSpeedKmh = speed;
    }

    /* ===== Real-Time Smart Engines (#2, #7, #14, #15) ===== */
    private void evaluateSmartEngines() {
        long now = SystemClock.elapsedRealtime();
        float dtSec = (lastEngineTickMs == 0L) ? 0.5f : Math.min(3.0f, Math.max(0.05f, (now - lastEngineTickMs) / 1000.0f));
        lastEngineTickMs = now;

        boolean isDemo = Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(this));
        boolean canFresh = (now - canBodyAtMs) < 10_000L;
        float rpm = !Float.isNaN(obdRpm) ? obdRpm : (canFresh ? canRpm : Float.NaN);
        float speed = !Float.isNaN(obdSpeed) ? obdSpeed : (canFresh ? canSpeed : Float.NaN);
        float volts = !Float.isNaN(obdVolts) ? obdVolts : mcuVolts;
        float coolant = obdCoolant;
        float oil = obdOil;
        float boost = obdBoost;
        float load = obdLoad;

        // 1) Auto odometer integration (#7) — real OBD/CAN mode only
        if (!isDemo && odoKmMem > 0f && !Float.isNaN(speed) && speed > 1.5f && speed < 260f) {
            float dKm = speed * (dtSec / 3600.0f);
            odoKmMem += dKm;
            accumulatedUnsavedKm += dKm;
            if (accumulatedUnsavedKm >= 0.25f) {
                persistOdometerIfDirty(false);
            }
        }
        if (!Float.isNaN(speed) && speed > maxDriveSpeedThisTrip) {
            maxDriveSpeedThisTrip = speed;
        }

        // 2) Winter Cranking Battery Health capture (#15)
        if (!isDemo && !Float.isNaN(rpm)) {
            if (rpm < 350f) {
                if (!Float.isNaN(volts) && volts >= 5.5f && volts <= 13.8f) {
                    if (Float.isNaN(preStartMinVolts) || volts < preStartMinVolts) {
                        preStartMinVolts = volts;
                    }
                }
                engineStartedAtMs = 0L;
                warmupAlertSentThisDrive = false;
                sawColdEngineThisDrive = false;
                if (turboCooldownSec > 0) {
                    turboCooldownSec = 0;
                    overlayAlerts.dismiss("turbo_timer");
                }
                persistOdometerIfDirty(false);
            } else if (rpm > 650f && (Float.isNaN(prevRpmForCrank) || prevRpmForCrank < 350f)) {
                engineStartedAtMs = now;
                if (!Float.isNaN(coolant) && coolant < 62f) {
                    sawColdEngineThisDrive = true;
                }
                if (!Float.isNaN(preStartMinVolts) && preStartMinVolts < 12.1f) {
                    Prefs.setLastCrankMinVolts(this, preStartMinVolts, System.currentTimeMillis());
                    if (Prefs.isSmartAlertsEnabled(this) && preStartMinVolts < 9.6f) {
                        overlayAlerts.showOrUpdateAlert("crank_low",
                                OverlayAlertManager.SEV_WARN_AMBER,
                                String.format(Locale.US, "🔋 Gyenge indítási akku (%.1f V)", preStartMinVolts),
                                "Téli hidegindításnál töltés vagy akkucsere javasolt!",
                                6500L);
                    }
                }
                preStartMinVolts = Float.NaN;
            }
            prevRpmForCrank = rpm;
        }

        if (!Prefs.isSmartAlertsEnabled(this) || isDemo) {
            return;
        }

        // 3) Smart Engine Alerts (#2)
        // Cold engine high RPM (> 2900 RPM when coolant < 65°C or oil < 58°C)
        boolean engineCold = (!Float.isNaN(coolant) && coolant < 65f)
                || (!Float.isNaN(oil) && oil < 58f);
        if (engineCold && !Float.isNaN(rpm) && rpm > 2900f) {
            if (coldHighRpmStartMs == 0L) coldHighRpmStartMs = now;
            if (now - coldHighRpmStartMs >= 1500L && now - lastColdRpmAlertMs >= 60_000L) {
                lastColdRpmAlertMs = now;
                overlayAlerts.showOrUpdateAlert("cold_rpm",
                        OverlayAlertManager.SEV_WARN_AMBER,
                        "Hideg motor! Kíméld a fordulatot",
                        String.format(Locale.US, "Vízhő: %s • Olaj: %s",
                                fmtTemp(coolant), fmtTemp(oil)),
                        5500L);
            }
        } else {
            coldHighRpmStartMs = 0L;
        }

        // Warmup ready (once per cold drive)
        if (!Float.isNaN(coolant) && coolant < 62f && !Float.isNaN(rpm) && rpm > 600f) {
            sawColdEngineThisDrive = true;
        }
        if (sawColdEngineThisDrive && !warmupAlertSentThisDrive
                && !Float.isNaN(coolant) && coolant >= 80f
                && (Float.isNaN(oil) || oil >= 75f)) {
            warmupAlertSentThisDrive = true;
            overlayAlerts.showOrUpdateAlert("warmup_ok",
                    OverlayAlertManager.SEV_INFO_GREEN,
                    "Motor üzemkész",
                    String.format(Locale.US, "Elérte az üzemi hőfokot (Vízhő: %s • Olaj: %s)",
                            fmtTemp(coolant), fmtTemp(oil)),
                    5000L);
        }

        // Overheating danger
        boolean tooHot = (!Float.isNaN(coolant) && coolant >= 106f)
                || (!Float.isNaN(oil) && oil >= 126f);
        if (tooHot) {
            if (overheatStartMs == 0L) overheatStartMs = now;
            if (now - overheatStartMs >= 2000L && now - lastOverheatAlertMs >= 45_000L) {
                lastOverheatAlertMs = now;
                overlayAlerts.showOrUpdateAlert("overheat",
                        OverlayAlertManager.SEV_CRIT_RED,
                        "TÚLMELEGEDÉS VESZÉLY!",
                        String.format(Locale.US, "Csökkentsd a terhelést! Vízhő: %s • Olaj: %s",
                                fmtTemp(coolant), fmtTemp(oil)),
                        7500L);
            }
        } else {
            overheatStartMs = 0L;
        }

        // Alternator / Smart Charge fault (engine running > 12 s)
        boolean runningStable = !Float.isNaN(rpm) && rpm > 650f
                && (engineStartedAtMs == 0L || (now - engineStartedAtMs) >= 12_000L);
        if (runningStable && !Float.isNaN(volts) && (volts < 12.6f || volts > 15.3f)) {
            if (chargeFaultStartMs == 0L) chargeFaultStartMs = now;
            if (now - chargeFaultStartMs >= 4000L && now - lastChargeAlertMs >= 90_000L) {
                lastChargeAlertMs = now;
                overlayAlerts.showOrUpdateAlert("charge_fault",
                        OverlayAlertManager.SEV_CRIT_RED,
                        String.format(Locale.US, "Töltéshiba! (%.1f V)", volts),
                        "Ellenőrizd a generátort (Smart Charge normál: 13.6–14.9 V).",
                        7000L);
            }
        } else {
            chargeFaultStartMs = 0L;
        }

        // 4) Turbo Cooldown Assistant ("Turbo Timer", #14)
        boolean hardLoad = (!Float.isNaN(rpm) && rpm > 2500f)
                || (!Float.isNaN(boost) && boost > 0.80f)
                || (!Float.isNaN(load) && load > 65f);
        if (hardLoad) {
            float heatRate = 1.6f
                    + (!Float.isNaN(boost) && boost > 0.8f ? (boost - 0.8f) * 2.2f : 0f)
                    + (!Float.isNaN(load) && load > 65f ? (load - 65f) * 0.04f : 0f);
            turboHeatScore = Math.min(100f, turboHeatScore + heatRate * dtSec);
        } else {
            float coolRate = turboHeatScore / 95f;
            turboHeatScore = Math.max(0f, turboHeatScore - Math.max(0.35f, coolRate) * dtSec);
        }

        boolean atIdleStop = !Float.isNaN(speed) && speed <= 3.0f
                && !Float.isNaN(rpm) && rpm >= 620f && rpm <= 1080f;

        if (turboCooldownSec > 0) {
            if (!Float.isNaN(speed) && speed > 8.0f) {
                turboCooldownSec = 0;
                overlayAlerts.dismiss("turbo_timer");
            } else if (now - lastTurboTickMs >= 1000L) {
                lastTurboTickMs = now;
                turboCooldownSec--;
                if (turboCooldownSec <= 0) {
                    turboHeatScore = 0f;
                    overlayAlerts.showOrUpdateAlert("turbo_timer",
                            OverlayAlertManager.SEV_INFO_GREEN,
                            "Turbó visszahűlt",
                            "A motor most már biztonságosan leállítható.",
                            5000L);
                } else {
                    overlayAlerts.showOrUpdateAlert("turbo_timer",
                            OverlayAlertManager.SEV_WARN_AMBER,
                            "Turbó visszahűtés javasolt: " + turboCooldownSec + " mp",
                            "Nagy terhelés után hagyd alapjáraton járni leállítás előtt.",
                            0L);
                }
            }
        } else if (turboHeatScore >= 45f && maxDriveSpeedThisTrip > 25f && atIdleStop) {
            if (idleStopStartMs == 0L) idleStopStartMs = now;
            if (now - idleStopStartMs >= 2500L) {
                turboCooldownSec = Math.max(20, Math.min(35, Math.round(turboHeatScore * 0.42f)));
                lastTurboTickMs = now;
                maxDriveSpeedThisTrip = 0f;
                idleStopStartMs = 0L;
                overlayAlerts.showOrUpdateAlert("turbo_timer",
                        OverlayAlertManager.SEV_WARN_AMBER,
                        "Turbó visszahűtés javasolt: " + turboCooldownSec + " mp",
                        "Nagy terhelés után hagyd alapjáraton járni leállítás előtt.",
                        0L);
            }
        } else {
            idleStopStartMs = 0L;
        }
    }

    private void maybeShowDailyMaintenanceAlert() {
        if (maintAlertCheckedToday || !Prefs.isSmartAlertsEnabled(this)) return;
        maintAlertCheckedToday = true;

        long today = LocalDate.now().toEpochDay();
        if (Prefs.getLastMaintAlertDay(this) == today) return;

        List<String> msgs = new ArrayList<>();
        String examDate = Prefs.getExamExpiryDate(this);
        if (!examDate.isEmpty()) {
            try {
                long days = ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(examDate));
                if (days < 0) msgs.add("Műszaki vizsga lejárt (" + (-days) + " napja)!");
                else if (days <= 30) msgs.add("Műszaki vizsga " + days + " nap múlva lejár.");
            } catch (Exception ignored) {
            }
        }

        int lastOilKm = Prefs.getOilChangeKm(this);
        if (lastOilKm > 0 && odoKmMem > 0f) {
            int rem = (lastOilKm + Prefs.getOilIntervalKm(this)) - Math.round(odoKmMem);
            if (rem < 0) msgs.add("Olajcsere esedékes volt (" + (-rem) + " km túllépés)!");
            else if (rem <= 800) msgs.add("Olajcsere " + rem + " km múlva esedékes.");
        }

        if (!msgs.isEmpty()) {
            Prefs.setLastMaintAlertDay(this, today);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < msgs.size(); i++) {
                if (i > 0) sb.append(" • ");
                sb.append(msgs.get(i));
            }
            overlayAlerts.showOrUpdateAlert("maint_daily",
                    OverlayAlertManager.SEV_WARN_AMBER,
                    "Szerviz emlékeztető",
                    sb.toString(),
                    7000L);
        }
    }

    private void persistOdometerIfDirty(boolean force) {
        if (accumulatedUnsavedKm > 0.05f || (force && accumulatedUnsavedKm > 0f)) {
            Prefs.setCurrentOdometerKm(this, odoKmMem);
            accumulatedUnsavedKm = 0f;
        }
    }

    private void updateDemoValues() {
        float t = (SystemClock.elapsedRealtime() - demoStartMs) / 1000.0f;
        float cycle = t % 12f;
        float gearFactor;
        if (cycle < 3.5f) gearFactor = cycle / 3.5f;
        else if (cycle < 7.0f) gearFactor = 0.35f + ((cycle - 3.5f) / 3.5f) * 0.65f;
        else if (cycle < 10.2f) gearFactor = 0.48f + ((cycle - 7.0f) / 3.2f) * 0.45f;
        else gearFactor = 0.93f * (1f - (cycle - 10.2f) / 1.8f);

        obdRpm = 840f + gearFactor * 3360f;
        obdBoost = -0.15f + Math.max(0f, gearFactor - 0.12f) * 1.72f;
        obdMap = 101f + obdBoost * 100f;
        obdOil = 91f + (float) Math.sin(t * 0.12f) * 3.5f;
        obdCoolant = 89f + (float) Math.sin(t * 0.08f) * 1.8f;
        obdSpeed = 12f + (cycle < 10.2f ? (cycle / 10.2f) * 104f : (1f - (cycle - 10.2f) / 1.8f) * 104f);
        obdVolts = 14.3f + (float) Math.sin(t * 0.4f) * 0.12f;
        obdLoad = 18f + gearFactor * 68f;
        obdIat = 28f + gearFactor * 14f;
        obdThrottle = 8f + gearFactor * 74f;
        obdFuel = 64f;
        obdRail = 295f + gearFactor * 1120f + (float) Math.sin(t * 7.3f) * 6.5f;
        obdMaf = 12.5f + gearFactor * 92f;
        obdEgr = Math.max(0f, 38f - gearFactor * 36f);
        obdEgrErr = (float) Math.sin(t * 1.2f) * 2.5f;
        sampleHz = 10.0f;
        oilSourceLabel = "DEMÓ";
        hasPhysicalOil = true;
        ecuAwake = true;
        recordPeaks(obdRpm, obdBoost, obdSpeed);
        updatePerformanceAndSprints(obdRpm, obdLoad, obdBoost, obdThrottle, obdSpeed);
    }

    private static String fmtTemp(float c) {
        return Float.isNaN(c) ? "—" : (Math.round(c) + "°C");
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Mondeo SYNC Telemetria", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private void startForegroundSafe(String text) {
        try {
            Notification n = buildNotification(text);
            startForeground(NOTIF_ID, n);
        } catch (RuntimeException ignored) {
        }
    }

    private void maybeUpdateNotification() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastNotifUpdateMs < 5000L) return;
        lastNotifUpdateMs = now;
        try {
            String summary;
            if (Prefs.VEH_SOURCE_DEMO.equals(Prefs.getVehicleSource(this))) {
                summary = "Demó mód aktív • CarPlay figyelés";
            } else if (elmConnected && ecuAwake) {
                float v = !Float.isNaN(obdVolts) ? obdVolts : mcuVolts;
                summary = String.format(Locale.US, "2.0 TDCi élő • Olaj: %s • %s",
                        fmtTemp(obdOil),
                        Float.isNaN(v) ? "—" : String.format(Locale.US, "%.1fV", v));
            } else if (elmConnected) {
                summary = (adapterName.isEmpty() ? "OBD2" : adapterName) + " • Gyújtásra vár";
            } else {
                summary = elmStatusLabel.isEmpty() ? "OBD2 készenlét" : elmStatusLabel;
            }
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification(summary));
        } catch (RuntimeException ignored) {
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_gauge)
                .setContentTitle("Mondeo SYNC")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void registerReceivers() {
        if (receiversRegistered) return;
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_DATA_SHARE);
        f.addAction(ACTION_HEADLIGHT);
        f.addAction(ACTION_ZLINK);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(systemReceiver, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(systemReceiver, f);
        }
        receiversRegistered = true;
    }

    private void unregisterReceivers() {
        if (!receiversRegistered) return;
        try {
            unregisterReceiver(systemReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        receiversRegistered = false;
    }

    private static Integer uBE(byte[] b, int off, int len) {
        if (off + len > b.length) return null;
        int v = 0;
        for (int i = 0; i < len; i++) v = (v << 8) | (b[off + i] & 0xFF);
        int max = (1 << (8 * len)) - 1;
        return (v == max) ? null : v;
    }

    private static Float tenths(byte[] b, int off, int len) {
        Integer v = uBE(b, off, len);
        return v == null ? null : v / 10.0f;
    }
}
